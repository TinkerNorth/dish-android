// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.audio

import android.os.Process
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractController
import com.tinkernorth.dish.composer.MicCaptureComposer
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** What the microphone is doing, for the surfaces that report it and for the tests that pin it. */
enum class MicCaptureState {
    /** Nothing eligible, or everything eligible is muted. No recorder is open. */
    Idle,

    /** A recorder is open and its windows are going out to at least one slot. */
    Capturing,

    /**
     * The device would not hand over a microphone (refused, or the recorder died mid-stream). The
     * next time a slot arms one from scratch is the next attempt; a busy microphone is usually
     * another app's, and retrying in a tight loop would neither free it nor tell anyone.
     */
    Unavailable,
}

/** Runs the capture body off the caller's thread. Swapped in tests; the real one owns a thread. */
interface MicCaptureLoop {
    fun start(body: () -> Unit)

    /** Wait for a previously started body to return. Never called from lifecycle stop. */
    fun join()
}

/** One loop per route, so the engine can hold several recorders at once. */
fun interface MicCaptureLoopFactory {
    fun create(preferredDeviceId: Int): MicCaptureLoop
}

/**
 * A dedicated thread at URGENT_AUDIO, matching the resend loop in
 * [com.tinkernorth.dish.ui.main.BaseInputOverlayActivity] and the native input threads
 * (`thread_priority.h`): a 20 ms window that misses its slot is a gap in somebody's voice, and the
 * default pool is shared with rendering and GC.
 */
internal class ThreadMicCaptureLoop(
    private val name: String,
) : MicCaptureLoop {
    private var thread: Thread? = null

    override fun start(body: () -> Unit) {
        thread = Thread({ runAtAudioPriority(body) }, name).also { it.start() }
    }

    override fun join() {
        thread?.join()
        thread = null
    }

    private fun runAtAudioPriority(body: () -> Unit) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        body()
    }
}

/** Named for the endpoint it captures from, so a stuck route is obvious in a thread dump. */
internal fun micCaptureThreadName(preferredDeviceId: Int): String =
    if (preferredDeviceId == NO_AUDIO_DEVICE) "dish-mic" else "dish-mic-$preferredDeviceId"

/**
 * The microphone capture pipeline: AudioRecord in, one 20 ms window at a time, out as
 * MSG_MIC_AUDIO to every slot whose emulated pad currently owns a microphone endpoint.
 *
 * THE PRIVACY INVARIANT. Muted (or the toggle off, or the permission gone, or nothing streaming)
 * means ZERO MSG_MIC_AUDIO packets leave the device. It is enforced by not capturing and not
 * sending, never by sending silence, and it is enforced twice on purpose:
 *
 *  - [apply] publishes the eligible target set BEFORE it starts anything and clears it BEFORE it
 *    stops anything, so the ineligible state is always the one in effect during the transition.
 *  - [Recorder.deliver] re-reads that set for every window, after the window was recorded rather
 *    than before. A mute that lands mid-window drops that window instead of shipping it, which is
 *    what bounds mute latency to one 20 ms frame and makes "muted" mean silence on the wire and
 *    not just silence in the audio.
 *
 * Lifecycle is process-STARTED, like every other streaming source here: leaving the app tears down
 * the foreground service and with it the session, so a capture that outlived the foreground would
 * have nowhere to send.
 *
 * ONE RECORDER PER ROUTE, not per slot. The phone has one microphone, so two emulated pads asking
 * for it are asking for the same sound and share a recorder. A Direct-claimed pad with its own
 * microphone endpoint is a different source, and an AudioRecord's preferred device is fixed when it
 * is built, so that slot gets its own recorder pointed at the pad's own headset. The route table
 * rides the upstream for the same reason: a pad's endpoint appearing or vanishing moves a slot
 * between recorders without changing the plan at all.
 */
@Singleton
class MicEngine
    internal constructor(
        private val plans: MicCaptureComposer,
        private val satellite: SatelliteConnectionManager,
        private val source: MicCaptureSource,
        private val loops: MicCaptureLoopFactory,
        private val routing: SlotAudioRoutes,
        scope: CoroutineScope,
    ) : AbstractController<AudioPlanEmission<MicCapturePlan>>(scope) {
        @Inject
        constructor(
            plans: MicCaptureComposer,
            satellite: SatelliteConnectionManager,
            source: AudioRecordMicSource,
            routing: PadAudioRouting,
            scope: CoroutineScope,
        ) : this(
            plans,
            satellite,
            source,
            MicCaptureLoopFactory { ThreadMicCaptureLoop(micCaptureThreadName(it)) },
            routing,
            scope,
        )

        private val _state = MutableStateFlow(MicCaptureState.Idle)
        val state: StateFlow<MicCaptureState> = _state.asStateFlow()

        // Preparation may wait for hardware; stop takes only lifecycleLock, never applyLock.
        private val lifecycleLock = Any()
        private val applyLock = Any()
        private var generation = 0L
        private var stopped = false

        // Pre-resolved target held directly by each Recorder in an array so deliver() iterates by
        // index with zero Int boxing and zero Set.iterator() allocations at 50 Hz.
        private class ResolvedMicTarget(
            val connectionId: String,
            val slotId: String,
            @Volatile var cachedConnection: SatelliteConnection? = null,
        )

        /**
         * One recorder per route, kept for the life of the process rather than dropped when its
         * route disarms: a re-arm has to JOIN the previous capture on that route before opening
         * another, and one microphone at a time is a property of the start. Bounded by the number
         * of distinct capture endpoints ever armed, which is the phone's own plus one per pad.
         * Immutable snapshots, since a capture thread reads it to report its own failure.
         */
        @Volatile private var recorders: Map<Int, Recorder> = emptyMap()

        /** Which routes are meant to be capturing, so a retired recorder is not counted as one. */
        @Volatile private var armedRoutes: Set<Int> = emptySet()

        /**
         * True when no capture body is executing: every recorder has closed its microphone and no
         * window is left between one and the sender.
         *
         * Deliberately a different question from [state] being [MicCaptureState.Idle]. Idle says
         * the engine was TOLD to stop, which the plan decides and which happens synchronously in
         * [apply]; this says it HAS, which is what the privacy claim is about and what a caller
         * must be able to wait for rather than sleep through. The two differ for at most one
         * blocking read, and a window recorded during that gap is dropped rather than sent, so the
         * difference is never packets.
         */
        val quiescent: Boolean get() = recorders.values.none { it.executing }

        override fun upstream(): Flow<AudioPlanEmission<MicCapturePlan>> {
            val collectingGeneration = synchronized(lifecycleLock) { generation }
            // Deliberately no distinctUntilChanged: an unchanged plan over a changed route table is
            // a real change of which recorder a slot belongs to, and [apply] is a reconcile that
            // costs nothing when nothing moved.
            return combine(plans.state, routing.changes) { plan, _ -> plan }
                .map { AudioPlanEmission(collectingGeneration, it) }
        }

        override fun onStarting() {
            synchronized(lifecycleLock) {
                generation++
                stopped = false
            }
        }

        // Public because it IS the engine: the eligibility decision arrives here and nothing else
        // starts or stops a microphone.
        fun apply(value: MicCapturePlan) {
            val currentGeneration = synchronized(lifecycleLock) { generation }
            apply(AudioPlanEmission(currentGeneration, value))
        }

        override fun apply(value: AudioPlanEmission<MicCapturePlan>) {
            synchronized(applyLock) {
                if (!isCurrent(value.generation)) return
                applyPlan(value)
            }
        }

        private fun applyPlan(value: AudioPlanEmission<MicCapturePlan>) {
            // Order matters both ways round, and one assignment gets both. Widening before starting
            // means the first window already has somewhere to go; narrowing before stopping means a
            // window recorded a moment ago is dropped rather than sent to a slot that just muted.
            val byRoute =
                value.plan.delivering
                    .groupBy { routing.forSlot(it.slotId).captureDeviceId }
                    .mapValues { (_, targets) ->
                        val unique = targets.toSet()
                        Array(unique.size) { index ->
                            val target = unique.elementAt(index)
                            ResolvedMicTarget(target.connectionId, target.slotId)
                        }
                    }
            synchronized(lifecycleLock) {
                if (!isCurrent(value.generation)) return
                reconcile(byRoute.keys)
                publishRouteTargets(byRoute)
            }
            for (route in byRoute.keys) recorders[route]?.ensureStarted(value.generation)
            synchronized(lifecycleLock) { refreshState() }
        }

        private fun publishRouteTargets(byRoute: Map<Int, Array<ResolvedMicTarget>>) {
            for ((route, recorder) in recorders) {
                recorder.targets = byRoute[route] ?: EMPTY_MIC_TARGETS
            }
        }

        override fun onStop(owner: LifecycleOwner) {
            synchronized(lifecycleLock) {
                generation++
                stopped = true
                publishRouteTargets(emptyMap())
                reconcile(emptySet())
                refreshState()
            }
            cancelCollection()
        }

        private fun isCurrent(expectedGeneration: Long): Boolean =
            synchronized(lifecycleLock) { !stopped && generation == expectedGeneration }

        /** Capture on exactly the wanted routes, starting and stopping only what moved. */
        private fun reconcile(wanted: Set<Int>) {
            armedRoutes = wanted
            val current = recorders
            for ((route, recorder) in current) if (route !in wanted) recorder.stop()
            val missing = wanted.filter { it !in current }
            if (missing.isNotEmpty()) {
                recorders = current + missing.associateWith { Recorder(it) }
            }
        }

        /**
         * The aggregate of what the armed recorders are doing. Read from the volatile snapshots
         * rather than accumulated, so a capture thread reporting its own failure and the collector
         * reconciling cannot leave a state behind that no recorder is in. A recorder whose route
         * disarmed is not counted: it is retained only to be joined if that route comes back.
         */
        private fun refreshState() {
            val armed = armedRoutes
            val live = recorders.filterKeys { it in armed }.values
            _state.value =
                when {
                    live.any { it.capturing } -> MicCaptureState.Capturing
                    live.any { it.failed } -> MicCaptureState.Unavailable
                    else -> MicCaptureState.Idle
                }
        }

        /** One microphone, feeding the slots that share its endpoint. */
        private inner class Recorder(
            private val preferredDeviceId: Int,
        ) {
            private val loop = loops.create(preferredDeviceId)

            /** Pre-resolved targets for this endpoint; written by collector, read on capture thread. */
            @Volatile var targets: Array<ResolvedMicTarget> = EMPTY_MIC_TARGETS

            /** The capture thread's continue condition, and the second half of the delivery gate. */
            @Volatile private var running = false

            // Whether this device already refused, or died, for the current arming. Written by the
            // capture thread and read by the collector, hence volatile.
            @Volatile private var broken = false

            // Guarded by lifecycleLock. A failed body leaves its arming intact until stop.
            private var started = false

            // Whether a body is executing right now, as opposed to being told to keep going. Set
            // before the body is handed to the loop and cleared only when it returns, so this is
            // never falsely quiet: it errs towards "still busy", which is the safe direction for
            // anything waiting on it.
            @Volatile private var bodyRunning = false

            val capturing: Boolean get() = running

            val failed: Boolean get() = broken

            val executing: Boolean get() = bodyRunning

            /**
             * Start, unless one is already meant to exist. A refusal leaves [started] set, which is
             * what stops a re-applied plan from hammering a device that already said no.
             */
            fun ensureStarted(expectedGeneration: Long) {
                synchronized(lifecycleLock) {
                    if (!isCurrent(expectedGeneration) || started) return
                }
                // A previous capture may still be unwinding its last blocking read. Wait for it
                // HERE, not in stop: stopping happens on the main thread at background time, and one
                // recorder at a time is a property of the start, not of the stop.
                loop.join()
                // A refusal was for one arming only, and this is where it is forgotten: a busy
                // microphone is usually another app's, and that app may well have finished. Cleared
                // here rather than in stop because the join above means the body that recorded it
                // has returned, so this cannot race the thread that sets it.
                synchronized(lifecycleLock) {
                    if (!isCurrent(expectedGeneration)) return
                    broken = false
                    started = true
                    running = true
                    bodyRunning = true
                    loop.start(::captureLoop)
                }
            }

            fun stop() {
                started = false
                running = false
            }

            private fun captureLoop() {
                // The outer finally is what [executing] promises: whichever way the body leaves,
                // the recorder is closed and nothing more will be handed to the sender.
                try {
                    runCapture()
                } finally {
                    bodyRunning = false
                }
            }

            private fun runCapture() {
                if (!running) return
                val session = source.open(FRAME_SAMPLES, preferredDeviceId)
                if (session == null) {
                    Log.w(TAG, "no microphone at endpoint $preferredDeviceId, capture stays off until a slot re-arms it")
                    markBroken()
                    return
                }
                if (!session.voiceProcessed) {
                    Log.i(TAG, "capturing without platform echo cancellation (fallback source)")
                }
                if (!captureUntilStopped(session)) markBroken()
            }

            // Answers whether the loop ended because capture was stopped, rather than because the
            // recorder died under it.
            private fun captureUntilStopped(session: MicCaptureSession): Boolean {
                try {
                    val window = ShortArray(FRAME_SAMPLES)
                    while (running) {
                        // A short read is a dead recorder, not a short packet: never send a
                        // partial window, the far end cannot place one in its timeline.
                        if (session.read(window) != window.size) break
                        deliver(window)
                    }
                    return !running
                } finally {
                    session.close()
                }
            }

            private fun deliver(window: ShortArray) {
                // Re-read, do not cache: this is the check that makes mute mean zero packets rather
                // than "zero packets soon".
                if (!running) return
                val snapshot = targets
                for (i in snapshot.indices) {
                    val target = snapshot[i]
                    val conn =
                        target.cachedConnection
                            ?: satellite.get(target.connectionId)?.also { target.cachedConnection = it }
                            ?: continue
                    conn.sendMicFrame(target.slotId, window)
                }
            }

            private fun markBroken() {
                synchronized(lifecycleLock) {
                    running = false
                    broken = true
                    refreshState()
                }
            }
        }

        companion object {
            private const val TAG = "MicEngine"
            private val EMPTY_MIC_TARGETS: Array<ResolvedMicTarget> = emptyArray()

            /** Fixed by the wire (contract §Controller audio), not by the device. */
            const val SAMPLE_RATE = 48_000

            /** 20 ms at 48 kHz. SlotReportNative.sendMicFrame refuses any other window. */
            const val FRAME_SAMPLES = 960
        }
    }
