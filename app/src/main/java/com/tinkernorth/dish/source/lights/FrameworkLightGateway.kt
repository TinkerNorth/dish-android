// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.lights

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.lights.LightState
import android.hardware.lights.LightsManager
import android.hardware.lights.LightsRequest
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

private class LightbarWorkerThreadFactory : ThreadFactory {
    override fun newThread(runnable: Runnable): Thread =
        Thread(runnable, "dish-lightbar").apply {
            isDaemon = true
        }
}

internal class DirectLightbarExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/**
 * Drives the light bar of a framework (Standard / Bluetooth) DualShock 4 or DualSense through
 * `android.hardware.lights` (API 31+). A boundary to the input service behind a narrow surface: it
 * holds no capability opinion (the composer decides where a light bar is advertised) and turns a
 * color into an open session plus a `requestLights` call.
 *
 * All callers update coalesced per-pad desired state under a tiny state lock and schedule a single
 * dedicated worker thread that owns every [Lightbar] session exclusively. Neither the feedback
 * dispatch thread nor any lock is ever held across Binder IPC (`openSession`, `requestLights`,
 * `close`). Identical colors short-circuit before waking the worker, so steady-state repeated
 * frames allocate nothing and cost zero IPC.
 */
@Singleton
class FrameworkLightGateway
    internal constructor(
        private val lightbars: Lightbars,
        private val worker: Executor = DirectLightbarExecutor(),
    ) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(AndroidLightbars(context), Executors.newSingleThreadExecutor(LightbarWorkerThreadFactory()))

        // The input-service boundary, faked in tests. `open` returns null when the device has no
        // light bar the app can drive (or below API 31); `write` returns false when the request did
        // not land (the device left, the light vanished, or the session went dead), so the caller
        // drops the session.
        internal interface Lightbars {
            fun open(deviceId: Int): Lightbar?
        }

        internal interface Lightbar {
            fun write(argb: Int): Boolean

            fun close()
        }

        // What the gateway keeps per pad, in lists scanned by id because a map lookup would box it.
        private interface PadRecord {
            val deviceId: Int
        }

        // Worker-thread-only: one pad's live light bar session and the ARGB it last landed.
        private class Bar(
            override val deviceId: Int,
            val session: Lightbar,
            var shownArgb: Int,
        ) : PadRecord {
            val isLit: Boolean
                get() = shownArgb != OFF_ARGB
        }

        // State-lock-only: per-pad desired light state coalesced between worker turns.
        private class PadIntent(
            override val deviceId: Int,
        ) : PadRecord {
            var hasHostColor: Boolean = false
            var hostArgb: Int = OFF_ARGB
            var hostSource: LightSource? = null
            var hostShowing: Boolean = false

            var benchHeld: Boolean = false
            var benchArgb: Int = OFF_ARGB

            // Pending worker action for this pad, coalesced across rapid calls.
            var action: Int = ACTION_NONE
            var targetArgb: Int = OFF_ARGB
        }

        // Guarded by [stateLock]: tiny in-memory desired state only (never held across Binder IPC).
        private val stateLock = Any()
        private val intents = ArrayList<PadIntent>(INITIAL_PADS)
        private var pendingReleaseAll: Boolean = false
        private val drainScheduled = AtomicBoolean(false)
        private val drainRunnable = Runnable(::drainWorker)

        // Owned exclusively by [worker] (single-threaded serialized execution): never touched under
        // [stateLock], so open/write/close execute completely off-lock.
        private val bars = ArrayList<Bar>(INITIAL_PADS)

        /**
         * Paint [deviceId]'s light bar the color its host [source] sent, and keep it for [boundTo]. A
         * no-op for a device with no drivable light bar; redundant colors are dropped so an unchanged
         * frame never reaches the input service.
         */
        fun setColor(
            deviceId: Int,
            source: LightSource,
            r: Int,
            g: Int,
            b: Int,
        ) {
            val argb = opaqueArgb(r, g, b)
            val needsWake =
                synchronized(stateLock) {
                    val intent = intentOfLocked(deviceId)
                    val unchanged =
                        intent.hasHostColor &&
                            intent.hostArgb == argb &&
                            intent.hostSource == source &&
                            intent.hostShowing &&
                            intent.action == ACTION_NONE
                    if (unchanged) return@synchronized false
                    intent.hasHostColor = true
                    intent.hostArgb = argb
                    intent.hostSource = source
                    intent.hostShowing = true
                    if (!intent.benchHeld) {
                        intent.action = ACTION_SHOW
                        intent.targetArgb = argb
                        true
                    } else {
                        false
                    }
                }
            if (needsWake) scheduleDrain()
        }

        /** The bench holds [deviceId]'s light bar and shows a color on it, never taken for the host's. */
        fun paint(
            deviceId: Int,
            r: Int,
            g: Int,
            b: Int,
        ) {
            val argb = opaqueArgb(r, g, b)
            synchronized(stateLock) {
                val intent = intentOfLocked(deviceId)
                intent.benchHeld = true
                intent.benchArgb = argb
                intent.action = ACTION_SHOW
                intent.targetArgb = argb
            }
            scheduleDrain()
        }

        /** After the bench: show [deviceId]'s host color again, or turn the bar off when no host has it. */
        fun showHostColor(deviceId: Int) {
            synchronized(stateLock) {
                val intent = intents.recordOf(deviceId) ?: return
                intent.benchHeld = false
                if (intent.hasHostColor && intent.hostShowing) {
                    intent.action = ACTION_SHOW
                    intent.targetArgb = intent.hostArgb
                } else {
                    intent.action = ACTION_RELEASE
                }
            }
            scheduleDrain()
        }

        /**
         * [deviceId]'s slot is bound to [source]: the color that binding last sent shows again. A
         * color another binding sent is forgotten and the bar turned off, since the host bound now
         * never asked for it.
         */
        fun boundTo(
            deviceId: Int,
            source: LightSource,
        ) {
            val needsWake =
                synchronized(stateLock) {
                    val intent = intents.recordOf(deviceId) ?: return
                    if (!intent.hasHostColor) return
                    val sameBinding = intent.hostSource == source
                    if (sameBinding) {
                        intent.hostShowing = true
                        if (!intent.benchHeld) {
                            intent.action = ACTION_SHOW
                            intent.targetArgb = intent.hostArgb
                            true
                        } else {
                            false
                        }
                    } else {
                        intent.hasHostColor = false
                        intent.hostSource = null
                        intent.hostShowing = false
                        if (!intent.benchHeld) {
                            intent.action = ACTION_RELEASE
                            true
                        } else {
                            false
                        }
                    }
                }
            if (needsWake) scheduleDrain()
        }

        /** [deviceId] has gone: forget its host's color and give its bar back, so nothing shows it again. */
        fun forget(deviceId: Int) {
            synchronized(stateLock) {
                val intent = intents.recordOf(deviceId)
                if (intent == null) return
                intent.hasHostColor = false
                intent.hostSource = null
                intent.hostShowing = false
                intent.benchHeld = false
                intent.action = ACTION_DROP
            }
            scheduleDrain()
        }

        /**
         * Turn [deviceId]'s light bar off. It is given back now when no other bar is lit, and
         * otherwise kept for its next color until [releaseAll] or [forget]; a bar the bench holds is
         * left to the bench, whose end turns it off. Idempotent.
         */
        fun release(deviceId: Int) {
            val needsWake =
                synchronized(stateLock) {
                    val intent = intents.recordOf(deviceId) ?: return
                    intent.hostShowing = false
                    if (intent.benchHeld) return@synchronized false
                    intent.action = ACTION_RELEASE
                    true
                }
            if (needsWake) scheduleDrain()
        }

        /**
         * Release every light bar, e.g. when physical-slot streaming stops process-wide. Each pad's
         * host color is kept for [boundTo].
         */
        fun releaseAll() {
            synchronized(stateLock) {
                for (i in intents.indices) {
                    val intent = intents[i]
                    intent.hostShowing = false
                    intent.action = ACTION_NONE
                }
                pendingReleaseAll = true
            }
            scheduleDrain()
        }

        private fun scheduleDrain() {
            if (drainScheduled.compareAndSet(false, true)) {
                worker.execute(drainRunnable)
            }
        }

        // Single-threaded worker loop: pops one pending action at a time under stateLock and runs
        // all Lightbar I/O completely outside stateLock.
        private fun drainWorker() {
            while (true) {
                var doReleaseAll = false
                var deviceId = 0
                var action = ACTION_NONE
                var targetArgb = OFF_ARGB
                synchronized(stateLock) {
                    if (pendingReleaseAll) {
                        pendingReleaseAll = false
                        doReleaseAll = true
                    } else {
                        for (i in intents.indices) {
                            val intent = intents[i]
                            if (intent.action != ACTION_NONE) {
                                deviceId = intent.deviceId
                                action = intent.action
                                targetArgb = intent.targetArgb
                                intent.action = ACTION_NONE
                                if (action == ACTION_DROP && !intent.hasHostColor && !intent.benchHeld) {
                                    intents.removeAt(i)
                                }
                                break
                            }
                        }
                    }
                    if (!doReleaseAll && action == ACTION_NONE) {
                        drainScheduled.set(false)
                        return
                    }
                }
                if (doReleaseAll) {
                    performReleaseAll()
                } else {
                    when (action) {
                        ACTION_SHOW -> showColor(deviceId, targetArgb)
                        ACTION_RELEASE -> bars.recordOf(deviceId)?.let(::releaseBar)
                        ACTION_DROP -> bars.recordOf(deviceId)?.let(::drop)
                    }
                }
            }
        }

        private fun intentOfLocked(deviceId: Int): PadIntent {
            val existing = intents.recordOf(deviceId)
            if (existing != null) return existing
            val created = PadIntent(deviceId)
            intents.add(created)
            return created
        }

        private fun <T : PadRecord> List<T>.recordOf(deviceId: Int): T? {
            for (index in indices) {
                val record = this[index]
                if (record.deviceId == deviceId) return record
            }
            return null
        }

        private fun performReleaseAll() {
            // Every bar goes dark before any is closed, so no close finds a lit one to repaint.
            var index = bars.size - 1
            while (index >= 0) {
                if (index < bars.size) turnOff(bars[index])
                index--
            }
            for (i in bars.indices) bars[i].session.close()
            bars.clear()
        }

        private fun showColor(
            deviceId: Int,
            argb: Int,
        ) {
            val bar = bars.recordOf(deviceId)
            if (bar == null) openShowing(deviceId, argb) else show(bar, argb)
        }

        // A first color that did not land leaves its session unrequested, and closing one of those
        // throws in the service, so it is never held.
        private fun openShowing(
            deviceId: Int,
            argb: Int,
        ) {
            val session = lightbars.open(deviceId) ?: return
            if (session.write(argb)) bars += Bar(deviceId, session, argb)
        }

        // A write that fails means the bar is gone: the session has landed a color, so it is closed.
        private fun show(
            bar: Bar,
            argb: Int,
        ) {
            val isShownAlready = bar.shownArgb == argb
            if (isShownAlready) return
            if (bar.session.write(argb)) bar.shownArgb = argb else drop(bar)
        }

        // Closing repaints another open session's request onto this pad (see the class comment), so
        // a bar is closed only when no other bar is lit, and turned off and kept for its next color
        // until then.
        private fun releaseBar(bar: Bar) {
            var anotherBarIsLit = false
            for (i in bars.indices) {
                val other = bars[i]
                if (other !== bar && other.isLit) {
                    anotherBarIsLit = true
                    break
                }
            }
            if (anotherBarIsLit) turnOff(bar) else drop(bar)
        }

        private fun turnOff(bar: Bar) = show(bar, OFF_ARGB)

        private fun drop(bar: Bar) {
            bars.remove(bar)
            bar.session.close()
        }

        private companion object {
            const val INITIAL_PADS = 4
            const val ACTION_NONE = 0
            const val ACTION_SHOW = 1
            const val ACTION_RELEASE = 2
            const val ACTION_DROP = 3
        }
    }

private class AndroidLightbars(
    context: Context,
) : FrameworkLightGateway.Lightbars {
    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager

    override fun open(deviceId: Int): FrameworkLightGateway.Lightbar? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return openSession(deviceId)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun openSession(deviceId: Int): FrameworkLightGateway.Lightbar? {
        val device = inputManager.getInputDevice(deviceId) ?: return null
        // Confirm a bar exists before opening, so a pad with none never holds an idle session.
        if (lightbarOf(device, Build.VERSION.SDK_INT) == null) return null
        val session = lightCall("openSession", deviceId) { device.lightsManager.openSession() } ?: return null
        return AndroidLightbar(inputManager, deviceId, session)
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private class AndroidLightbar(
    private val inputManager: InputManager,
    private val deviceId: Int,
    private val session: LightsManager.LightsSession,
) : FrameworkLightGateway.Lightbar {
    override fun write(argb: Int): Boolean {
        // Re-resolve every write: the service reassigns light ids when the merged device gains a
        // sub-device, and a stale id is silently ignored, so a cached light could go dead-quiet.
        val device = inputManager.getInputDevice(deviceId) ?: return false
        val light = lightbarOf(device, Build.VERSION.SDK_INT) ?: return false
        val request = LightsRequest.Builder().addLight(light, LightState.Builder().setColor(argb).build()).build()
        return lightCall("requestLights", deviceId) { session.requestLights(request) } != null
    }

    override fun close() {
        lightCall("close", deviceId) { session.close() }
    }
}

// The lights API throws IllegalArgumentException (a request after close) and IllegalStateException
// (a session that is no longer registered) across the binder; either means the bar is unreachable
// now, so the caller drops the session instead of taking the stream down. Both are caught by name
// rather than as RuntimeException, which the detekt rules forbid.
@RequiresApi(Build.VERSION_CODES.S)
private inline fun <T> lightCall(
    op: String,
    deviceId: Int,
    block: () -> T,
): T? =
    try {
        block()
    } catch (e: IllegalStateException) {
        Log.w(LIGHT_TAG, "$op failed for device $deviceId: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(LIGHT_TAG, "$op failed for device $deviceId: ${e.message}")
        null
    }

private const val LIGHT_TAG = "FrameworkLightGateway"

// What a closed session leaves on a light (the service's LightState(0)); every color a host sends
// is opaque, so it never equals one.
private const val OFF_ARGB = 0
