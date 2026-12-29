// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.ScreenEndLedger
import com.tinkernorth.dish.composer.ViewerStep
import com.tinkernorth.dish.composer.isTerminalStayDownEndReason
import com.tinkernorth.dish.composer.viewerStepFor
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.model.Viewing
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Atomic control snapshot shared between non-suspending UI/audio-focus toggles and serialized
 * protocol turns; hardware viewer mutations apply under short `viewerControlLock`.
 */
internal data class ViewerControlState(
    val activeLiveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    val activePacing: StreamFramePacing = StreamFramePacing.BALANCED,
    val transientLocalMuted: Boolean = false,
    val userLocalMuted: Boolean = false,
    val activeV8Stream: ScreenStream? = null,
) {
    val effectiveSoundMuted: Boolean get() = transientLocalMuted || userLocalMuted
}

/** Narrow callbacks connecting [ScreenViewerSupervisor] back to [PcScreenSession] without circular refs. */
internal interface ScreenViewerSupervisorHost {
    fun screen(): PcScreen?

    fun currentGrant(): ScreenGrant

    fun lastEpoch(): Long?

    fun startWatch(streamId: Long)

    suspend fun readState(): ScreenResult

    suspend fun retryWithoutSpentCodec(streamId: Long)
}

/**
 * Owns the native [ScreenViewer] lifecycle, local audio mute/pacing state, decoder fallback, and
 * periodic viewer health polling for one PC screen session.
 */
internal class ScreenViewerSupervisor(
    private val id: String,
    private val links: PcScreenLinks,
    private val stage: ViewerStage,
    private val turn: Mutex,
    private val endLedger: ScreenEndLedger,
    private val host: ScreenViewerSupervisorHost,
) {
    private val controlState = AtomicReference(ViewerControlState())
    private val viewerControlLock = Any()

    val openStream: ScreenStream? get() = stage.held?.open
    val activeLiveOverride: StreamSettingsOverride get() = controlState.get().activeLiveOverride
    val activeV8Stream: ScreenStream? get() = controlState.get().activeV8Stream

    fun setActivePacing(pacing: StreamFramePacing) {
        controlState.updateAndGet { it.copy(activePacing = pacing) }
    }

    fun setActiveV8Stream(stream: ScreenStream?) {
        controlState.updateAndGet { it.copy(activeV8Stream = stream) }
    }

    fun applyLivePacingAndOverride(
        liveOverride: StreamSettingsOverride,
        pacing: StreamFramePacing,
    ) {
        synchronized(viewerControlLock) {
            controlState.updateAndGet { it.copy(activeLiveOverride = liveOverride, activePacing = pacing) }
            stage.held?.viewer?.setPicturePacing(pacing.nativeCode)
        }
    }

    fun setLocalPicturePacing(pacing: StreamFramePacing) {
        synchronized(viewerControlLock) {
            controlState.updateAndGet { it.copy(activePacing = pacing) }
            stage.held?.viewer?.setPicturePacing(pacing.nativeCode)
        }
    }

    // The PC answers a write with the port already bound, so the socket comes before the ask.
    fun describeThisViewer(): ViewerDto? {
        val held = stage.held ?: links.viewers.bind()?.let(stage::hold) ?: return null
        return links.describe(held)
    }

    fun followTheStream(stream: ScreenStream?) {
        val held = stage.held
        when (val step = viewerStepFor(held?.viewer?.tag, held?.open?.id, held?.opened.orEmpty(), stream)) {
            ViewerStep.Nothing -> Unit
            // A socket bound for a write still in hand is not a stream that ended.
            ViewerStep.Close -> if (openStream != null) letGo()
            is ViewerStep.Keep -> keep(step.stream)
            is ViewerStep.Open -> open(step.stream)
        }
    }

    fun keep(stream: ScreenStream) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.get()
            if (stream.audioChannels != openStream?.audioChannels && stream.hasSound) {
                stage.held?.viewer?.setAudioChannels(stream.audioChannels)
            }
            if (stream.hasSound != openStream?.hasSound) {
                stage.held?.viewer?.setSound(stream.hasSound && !ctrl.effectiveSoundMuted)
            }
            if (openStream?.video != null && stream.video == null) stage.held?.viewer?.dropPicture()
            val nextFps = stream.video?.fps ?: 0
            if (nextFps > 0 && nextFps != openStream?.video?.fps) {
                stage.held?.viewer?.setPictureFrameRate(nextFps)
            }
            stage.note { it.copy(open = stream) }
        }
        publish { it?.copy(picture = stream.video, sound = stream.hasSound) }
    }

    private fun open(stream: ScreenStream) {
        stage.note { it.copy(opened = it.opened + stream.id) }
        val offer = links.offerFor(id, stream)
        val opened =
            synchronized(viewerControlLock) {
                val viewer = stage.held?.viewer
                if (offer == null || viewer == null) {
                    false
                } else {
                    val ctrl = controlState.get()
                    viewer.setSound(stream.hasSound && !ctrl.effectiveSoundMuted)
                    viewer.setPicturePacing(ctrl.activePacing.nativeCode)
                    val ok = viewer.open(offer)
                    if (ok) {
                        endLedger.clearOwnEnd()
                        stage.note { it.copy(open = stream) }
                    }
                    ok
                }
            }
        if (!opened) return failTheViewing(stream)
        publish { Viewing(stream.id, stream.video, stream.hasSound) }
        links.onStreamOpened(id)
        host.startWatch(stream.id)
    }

    fun failTheViewing(stream: ScreenStream) {
        letGo()
        val visible =
            endLedger.recordViewerFailure(
                stream,
                host
                    .screen()
                    ?.state
                    ?.app
                    ?.id,
                host.lastEpoch() ?: 0L,
            )
        publishEnded(visible)
    }

    fun showHostEnd(hostReported: EndedViewing?) {
        publishEnded(endLedger.visibleEndFor(hostReported))
    }

    fun acknowledgeTheEnd() {
        val ended = host.screen()?.ended ?: return
        endLedger.acknowledge(ended)
        publishEnded(null)
    }

    fun markCodecSpent(codec: com.tinkernorth.dish.core.model.VideoCodec) {
        stage.note { it.copy(spent = it.spent + codec) }
    }

    // Polls the viewer for as long as it runs: its phase for the interface, a decoder that shows
    // nothing, and the two moments only the PC's own state can explain, its END and a long silence.
    suspend fun watchTheViewer(streamId: Long) {
        var silentForMs = 0L
        var watching = isStillOpen(streamId)
        while (watching) {
            val status = status() ?: return
            publish { it?.copy(phase = status.phase, hostHidesItsScreen = status.hostHidesItsScreen) }
            if (status.phase == ViewerPhase.ENDED) return afterTheEnd(streamId, status)
            if (status.decoderSpent) return host.retryWithoutSpentCodec(streamId)
            val isSilent = status.phase == ViewerPhase.SILENT
            if (isSilent && silentForMs % PcScreenSession.SILENT_READ_EVERY_MS == 0L) host.readState()
            silentForMs = if (isSilent) silentForMs + PcScreenSession.WATCH_EVERY_MS else 0L
            delay(PcScreenSession.WATCH_EVERY_MS)
            watching = isStillOpen(streamId)
        }
    }

    private suspend fun afterTheEnd(
        endedId: Long,
        status: ViewerStatus,
    ) {
        val reason = status.endReason
        if (isTerminalStayDownEndReason(reason) && reason != null) {
            turn.withLock {
                val ended = openStream
                if (ended?.id != endedId) return@withLock
                letGo()
                val visible =
                    endLedger.recordTerminalStayDown(
                        reason,
                        ended,
                        host
                            .screen()
                            ?.state
                            ?.app
                            ?.id,
                        host.lastEpoch() ?: 0L,
                    )
                publishEnded(visible)
            }
            return
        }
        val result = if (reason == EndReason.RESTARTED) readUntilReplaced(endedId) else host.readState()
        turn.withLock {
            val ended = openStream
            if (ended?.id != endedId) return@withLock
            letGo()
            if (result != ScreenResult.DONE && reason != null) {
                val what = if (ended.video != null) EndedPart.PICTURE else EndedPart.SOUND
                val fallback =
                    EndedViewing(
                        reason,
                        what,
                        app =
                            host
                                .screen()
                                ?.state
                                ?.app
                                ?.id,
                        epoch = host.lastEpoch() ?: 0L,
                    )
                publishEnded(endLedger.visibleFallbackEnd(fallback))
            }
        }
    }

    private suspend fun readUntilReplaced(endedId: Long): ScreenResult {
        var last = ScreenResult.UNREACHABLE
        withTimeoutOrNull(PcScreenSession.UNOPENED_STREAM_LIVES_MS) {
            var pause = PcScreenSession.FIRST_READ_PAUSE_MS
            var waiting = isStillOpen(endedId)
            while (waiting) {
                last = host.readState()
                waiting = isStillOpen(endedId)
                if (waiting) {
                    delay(pause)
                    pause = minOf(pause * 2, PcScreenSession.LONGEST_READ_PAUSE_MS)
                    waiting = isStillOpen(endedId)
                }
            }
        }
        return last
    }

    fun status(): ViewerStatus? = stage.held?.viewer?.status()

    fun readCursorInto(
        into: HardwareCursorState,
        rgbaScratch: ByteArray? = null,
    ): Boolean = stage.held?.viewer?.readCursorInto(into, rgbaScratch) == true

    fun readCursor(rgbaScratch: ByteArray? = null): HardwareCursorState? = stage.held?.viewer?.readCursor(rgbaScratch)

    fun setLocalSoundMuted(muted: Boolean) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.updateAndGet { it.copy(transientLocalMuted = muted) }
            applyEffectiveLocalSoundLocked(ctrl)
        }
    }

    fun setUserLocalSoundMuted(muted: Boolean) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.updateAndGet { it.copy(userLocalMuted = muted) }
            applyEffectiveLocalSoundLocked(ctrl)
        }
    }

    fun isUserLocalSoundMuted(): Boolean = controlState.get().userLocalMuted

    fun detachViewerImmediately(): ScreenViewer? {
        val gone =
            synchronized(viewerControlLock) {
                controlState.resetSessionState()
                stage.detachForClose()?.also { it.setSound(false) }
            }
        publish { null }
        return gone
    }

    suspend fun finishDetachedClose(viewer: ScreenViewer) {
        turn.withLock {
            stage.finishClose(viewer)
            if (stage.held == null) publish { null }
        }
    }

    fun letGo() {
        val gone =
            synchronized(viewerControlLock) {
                controlState.resetSessionState()
                stage.detachForClose()
            }
        if (gone != null) stage.finishClose(gone)
        publish { null }
    }

    private fun isStillOpen(streamId: Long): Boolean = openStream?.id == streamId

    private fun applyEffectiveLocalSoundLocked(ctrl: ViewerControlState) {
        val open = openStream ?: return
        if (!open.hasSound) return
        stage.held?.viewer?.setSound(!ctrl.effectiveSoundMuted)
    }

    private fun publish(change: (Viewing?) -> Viewing?) {
        if (host.screen() == null) return
        links.screens.update(id, host.currentGrant()) { it.copy(viewing = change(it.viewing)) }
    }

    private fun publishEnded(ended: EndedViewing?) {
        links.screens.update(id, host.currentGrant()) { it.copy(ended = ended) }
    }
}

private fun AtomicReference<ViewerControlState>.resetSessionState() {
    updateAndGet {
        it.copy(
            activeV8Stream = null,
            activeLiveOverride = StreamSettingsOverride.EMPTY,
            transientLocalMuted = false,
            userLocalMuted = false,
        )
    }
}
