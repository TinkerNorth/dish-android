// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenEndLedger
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.source.store.ScreenAccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One PC's screen for as long as its session holds the grant: serializes reads, writes, and
 * viewer lifecycle transitions under [turn] while delegating grant polling, protocol mutations,
 * viewer supervision, and end-reason tracking to focused collaborators.
 */
internal class PcScreenSession(
    private val id: String,
    private val links: PcScreenLinks,
    stage: ViewerStage,
) {
    private val turn = Mutex()
    private val endLedger = ScreenEndLedger()

    private val poller: ScreenGrantPoller =
        ScreenGrantPoller(
            id = id,
            screens = links.screens,
            notices = links.notices,
            host = PollerHostImpl(),
        )

    private val supervisor: ScreenViewerSupervisor =
        ScreenViewerSupervisor(
            id = id,
            links = links,
            stage = stage,
            turn = turn,
            endLedger = endLedger,
            host = SupervisorHostImpl(),
        )

    private val protocol: ScreenProtocolClient =
        ScreenProtocolClient(
            id = id,
            links = links,
            poller = poller,
            supervisor = supervisor,
        )

    suspend fun follow(now: ScreenAccess?) = poller.follow(now)

    suspend fun read(): ScreenResult = turn.withLock { protocol.read() }

    suspend fun refreshRoster(): ScreenResult = turn.withLock { protocol.refreshRoster() }

    suspend fun closeApp(
        app: String,
        force: Boolean = false,
    ): ScreenResult = turn.withLock { protocol.closeApp(app, force) }

    suspend fun perform(ask: ScreenAsk): ScreenResult = turn.withLock { protocol.perform(ask) }

    fun setLocalPicturePacing(pacing: StreamFramePacing) = supervisor.setLocalPicturePacing(pacing)

    suspend fun applyLiveQuickSettings(
        resolved: ResolvedStreamSettings,
        liveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    ): ScreenResult = turn.withLock { protocol.applyLiveQuickSettings(resolved, liveOverride) }

    suspend fun switchStreamDisplay(displayId: String): ScreenResult = turn.withLock { protocol.switchStreamDisplay(displayId) }

    suspend fun setStreamAudioRoute(route: StreamAudioRouteV8): ScreenResult = turn.withLock { protocol.setStreamAudioRoute(route) }

    suspend fun createMultiStream(
        app: String?,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode?,
        takeOver: Boolean,
        audioRoute: StreamAudioRouteV8,
    ): MultiStreamCreateOutcome =
        turn.withLock {
            protocol.createMultiStream(app, displayTarget, requestedInputMode, takeOver, audioRoute)
        }

    suspend fun leaveStream(stopApp: Boolean = false): ScreenResult = turn.withLock { protocol.leaveStream(stopApp) }

    suspend fun setStreamInputPolicy(
        streamId: Long,
        mode: InputControlMode,
    ): ScreenResult = turn.withLock { protocol.setStreamInputPolicy(streamId, mode) }

    suspend fun removeViewerStream(streamId: Long): ScreenResult = turn.withLock { protocol.removeViewerStream(streamId) }

    suspend fun setRosterPanicMute(muted: Boolean): ScreenResult = turn.withLock { protocol.setRosterPanicMute(muted) }

    fun acknowledgeTheEnd() = supervisor.acknowledgeTheEnd()

    suspend fun watchTheViewer(streamId: Long) = supervisor.watchTheViewer(streamId)

    fun status(): ViewerStatus? = supervisor.status()

    fun readCursorInto(
        into: HardwareCursorState,
        rgbaScratch: ByteArray? = null,
    ): Boolean = supervisor.readCursorInto(into, rgbaScratch)

    fun readCursor(rgbaScratch: ByteArray? = null): HardwareCursorState? = supervisor.readCursor(rgbaScratch)

    fun setLocalSoundMuted(muted: Boolean) = supervisor.setLocalSoundMuted(muted)

    fun setUserLocalSoundMuted(muted: Boolean) = supervisor.setUserLocalSoundMuted(muted)

    fun isUserLocalSoundMuted(): Boolean = supervisor.isUserLocalSoundMuted()

    fun detachViewerImmediately(): ScreenViewer? = supervisor.detachViewerImmediately()

    suspend fun finishDetachedClose(viewer: ScreenViewer) = supervisor.finishDetachedClose(viewer)

    private inner class PollerHostImpl : ScreenGrantPollerHost {
        override suspend fun releaseViewer() {
            turn.withLock { supervisor.letGo() }
        }

        override suspend fun readSettlingTerminal(): Boolean = turn.withLock { protocol.readSettlingTerminal() }
    }

    private inner class SupervisorHostImpl : ScreenViewerSupervisorHost {
        override fun screen(): PcScreen? = links.screens.screenOf(id)

        override fun currentGrant(): ScreenGrant = poller.currentGrant

        override fun lastEpoch(): Long? = poller.lastEpoch

        override fun startWatch(streamId: Long) {
            links.watch(this@PcScreenSession, streamId)
        }

        override suspend fun readState(): ScreenResult = read()

        override suspend fun retryWithoutSpentCodec(streamId: Long) {
            turn.withLock { protocol.retryWithoutSpentCodec(streamId) }
        }
    }

    companion object {
        // Longer than a rekey or a reconnect takes, shorter than the 10 s a PC keeps a stream unheard.
        const val ACCESS_GRACE_MS = 8_000L
        const val FIRST_READ_PAUSE_MS = 250L

        // As often as a PC says an epoch again.
        const val LONGEST_READ_PAUSE_MS = 2_000L
        const val WATCH_EVERY_MS = 250L
        const val SILENT_READ_EVERY_MS = 5_000L
        const val UNOPENED_STREAM_LIVES_MS = 10_000L
    }
}
