// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.STILL_PICTURE_SLEEP_MS
import com.tinkernorth.dish.composer.isTerminalPictureEnding
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore

/** Narrow window/surface host seam decoupling [PlaySurfaceMediaAdapter] from `PlaySurfaceActivity`. */
internal interface PlaySurfaceMediaHost {
    fun setPictureStill(still: Boolean)

    fun setPictureTargetMode(
        width: Int,
        height: Int,
        fps: Int,
        hdr10: Boolean,
    )

    fun clearPictureTargetMode()

    fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    )

    fun onFitSurface(video: StreamVideo)

    fun applySurfaceFrameRate(
        surface: Surface?,
        fps: Int?,
    )

    fun applyWindowColorMode(hdr10: Boolean)

    fun onCloseSurface(stopViewer: Boolean)
}

internal data class PlayMediaPollSnapshot(
    val pcName: String? = null,
    val screen: PcScreen? = null,
    val features: HostFeatureSet? = null,
    val status: ViewerStatus? = null,
    val activeVideo: StreamVideo? = null,
    val mediaSnapshot: PlayOverlayMediaSnapshot? = null,
)

/** Protocol-agnostic stream backend implemented cleanly for Satellite and Moonlight. */
internal interface PlayStreamBackend {
    val isMoonlight: Boolean

    fun pollSnapshot(connectionId: String): PlayMediaPollSnapshot

    fun setSurface(
        connectionId: String,
        surface: Surface?,
    )

    fun stopActiveViewer(connectionId: String)

    fun setMoonlightSound(
        connectionId: String,
        enabled: Boolean,
    ) = Unit

    fun quitMoonlightApp(connectionId: String) = Unit
}

internal class SatellitePlayStreamBackend(
    private val hub: ConnectionCoordinator,
    private val screenController: ScreenController,
    private val hostFeaturesStore: SatelliteHostFeaturesStore,
) : PlayStreamBackend {
    override val isMoonlight: Boolean = false

    override fun pollSnapshot(connectionId: String): PlayMediaPollSnapshot {
        val screen = screenController.screens.screenOf(connectionId)
        return PlayMediaPollSnapshot(
            pcName = hub.summary(connectionId)?.label,
            screen = screen,
            features = hostFeaturesStore.featuresFor(connectionId),
            status = screenController.viewerStatus(connectionId),
            activeVideo = screen?.viewing?.picture,
            mediaSnapshot = null,
        )
    }

    override fun setSurface(
        connectionId: String,
        surface: Surface?,
    ) = screenController.setSurface(connectionId, surface)

    override fun stopActiveViewer(connectionId: String) = screenController.stopThePictureAsync(connectionId)
}

internal class MoonlightPlayStreamBackend(
    private val hub: ConnectionCoordinator,
    private val moonlight: MoonlightConnectionManager,
) : PlayStreamBackend {
    override val isMoonlight: Boolean = true

    override fun pollSnapshot(connectionId: String): PlayMediaPollSnapshot {
        val conn = moonlight.get(connectionId)
        val activeVideo = conn?.activeVideo
        return PlayMediaPollSnapshot(
            pcName = hub.summary(connectionId)?.label,
            screen = null,
            features = null,
            status = conn?.viewerStatus(),
            activeVideo = activeVideo,
            mediaSnapshot = buildMoonlightOverlaySnapshot(conn, activeVideo),
        )
    }

    override fun setSurface(
        connectionId: String,
        surface: Surface?,
    ) {
        moonlight.get(connectionId)?.setSurface(surface)
    }

    override fun stopActiveViewer(connectionId: String) {
        moonlight.get(connectionId)?.stopMediaViewer()
    }

    override fun setMoonlightSound(
        connectionId: String,
        enabled: Boolean,
    ) {
        moonlight.get(connectionId)?.setSound(enabled)
    }

    override fun quitMoonlightApp(connectionId: String) {
        val hostPeer =
            moonlight
                .get(connectionId)
                ?.host
                ?.value
        if (hostPeer != null) moonlight.quitHostApp(hostPeer)
    }
}

internal data class PlayMediaStateUpdate(
    val screen: PcScreen?,
    val features: HostFeatureSet?,
    val status: ViewerStatus?,
    val phase: ViewerPhase,
    val hasFirstPicture: Boolean,
    val hostHidesScreen: Boolean,
    val nowMs: Long,
    val mediaSnapshot: PlayOverlayMediaSnapshot?,
)

internal class PlayMediaOverlaySink(
    val onPcName: (String) -> Unit,
    val onStateUpdate: (PlayMediaStateUpdate) -> Unit,
    val onSoundOff: () -> Unit,
    val onSoundFailed: () -> Unit,
)

/**
 * Pure JVM-testable media adapter owning video geometry transitions, HDR color mode, refresh-rate
 * negotiation, viewer polling, and transient surface restore without referencing `PlaySurfaceActivity`.
 */
internal class PlaySurfaceMediaAdapter(
    private val connectionId: String,
    private val backend: PlayStreamBackend,
    private val host: PlaySurfaceMediaHost,
    private val sink: PlayMediaOverlaySink,
    private val clockUptimeMs: () -> Long = SystemClock::uptimeMillis,
) : SurfaceHolder.Callback {
    private val formatTransitionGuard = LiveFormatTransitionGuard()

    var currentVideo: StreamVideo? = null
        private set
    private var lastNegotiatedVideo: StreamVideo? = null
    private var activeHdrColorMode: Boolean = false
    private var attachedSurface: Surface? = null
    private var hadPicture: Boolean = false
    private var hasShownFirstPicture: Boolean = false
    private var hadSoundWithPicture: Boolean = false
    private var checkedInitialSound: Boolean = false
    private var lastFramesShown: Long = 0L
    private var lastFrameChangeMs: Long = clockUptimeMs()
    var surfaceClosed: Boolean = false

    fun onLiveFormatReconfigureStarted(resolved: ResolvedStreamSettings) {
        formatTransitionGuard.beginTransition(
            expectedWidth = resolved.targetWidth,
            expectedHeight = resolved.targetHeight,
            expectedHdr10 = resolved.hdr10Enabled,
            nowMs = clockUptimeMs(),
        )
    }

    fun handleMoonlightConnectionUpdate(conn: MoonlightConnection?) {
        if (surfaceClosed) return
        backend.pollSnapshot(connectionId).pcName?.let(sink.onPcName)
        val video = conn?.activeVideo
        if (video != null) {
            hadPicture = true
            applyNegotiatedVideoIfChanged(video)
        }
        val state = conn?.state?.value
        val ended = state == MoonlightSessionState.Ended || state == MoonlightSessionState.Dropped
        val vanished = hadPicture && (conn == null || state == MoonlightSessionState.Idle)
        if (ended || vanished) host.onCloseSurface(false)
    }

    fun handleScreenSnapshot(screen: PcScreen?) {
        if (surfaceClosed) return
        val polled = backend.pollSnapshot(connectionId)
        polled.pcName?.let(sink.onPcName)
        val picture = screen?.viewing?.picture
        if (picture != null) {
            hadPicture = true
            applyNegotiatedVideoIfChanged(picture)
            trackSoundNotices(screen, polled.features)
        }
        val ended = screen?.ended
        val vanishedAfterOpen = hadPicture && picture == null && ended?.reason != EndReason.RESTARTED
        if (isTerminalPictureEnding(ended) || vanishedAfterOpen) {
            host.onCloseSurface(false)
            return
        }
        emitOverlayUpdate(screen = screen, features = polled.features, status = polled.status, nowMs = clockUptimeMs())
    }

    fun pollViewerStatus() {
        if (surfaceClosed) return
        val nowMs = clockUptimeMs()
        val polled = backend.pollSnapshot(connectionId)
        if (backend.isMoonlight && polled.activeVideo != null) {
            hadPicture = true
            applyNegotiatedVideoIfChanged(polled.activeVideo)
        }
        recordFrameProgress(polled.status, nowMs)
        emitOverlayUpdate(
            screen = polled.screen,
            features = polled.features,
            status = polled.status,
            nowMs = nowMs,
            mediaSnapshot = polled.mediaSnapshot,
        )
    }

    fun fitSurfaceToContainer() {
        val video = currentVideo ?: return
        host.onVideoDimensionsUpdated(video.width, video.height)
        host.onFitSurface(video)
    }

    fun applyWindowColorMode(hdr10: Boolean) {
        if (hdr10 == activeHdrColorMode) return
        activeHdrColorMode = hdr10
        host.applyWindowColorMode(hdr10)
    }

    fun stopActiveStreamViewer() {
        if (connectionId.isEmpty()) return
        backend.stopActiveViewer(connectionId)
    }

    fun detachSurface() {
        attachedSurface = null
        if (connectionId.isNotEmpty()) {
            backend.setSurface(connectionId, null)
        }
    }

    fun restoreAfterTransientStop(holderSurface: Surface?) {
        val plan =
            planMediaRestoreAfterTransientStop(
                surfaceClosed = surfaceClosed,
                hasConnection = connectionId.isNotEmpty(),
                currentlyAttached = attachedSurface != null,
                holderSurfaceValid = holderSurface != null && holderSurface.isValid,
                currentVideo = currentVideo,
            )
        if (plan.attachHolderSurface && holderSurface != null) {
            attachedSurface = holderSurface
            backend.setSurface(connectionId, holderSurface)
        }
        val video = plan.videoToRestore ?: return
        fitSurfaceToContainer()
        host.setPictureTargetMode(video.width, video.height, video.fps, video.isHdr10)
        host.applySurfaceFrameRate(attachedSurface, video.fps)
        applyWindowColorMode(video.isHdr10)
    }

    fun closeMoonlightAppIfNeeded(app: ScreenApp): Boolean {
        if (app.id.isNotEmpty()) Unit
        if (!backend.isMoonlight) return false
        backend.quitMoonlightApp(connectionId)
        return true
    }

    fun setMoonlightSoundIfNeeded(enabled: Boolean): Boolean {
        if (!backend.isMoonlight) return false
        backend.setMoonlightSound(connectionId, enabled)
        return true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (surfaceClosed || connectionId.isEmpty()) return
        attachedSurface = holder.surface
        backend.setSurface(connectionId, holder.surface)
        host.applySurfaceFrameRate(holder.surface, currentVideo?.fps)
    }

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        if (surfaceClosed || connectionId.isEmpty()) return
        if (attachedSurface !== holder.surface) {
            attachedSurface = holder.surface
            backend.setSurface(connectionId, holder.surface)
        }
        host.applySurfaceFrameRate(holder.surface, currentVideo?.fps)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        detachSurface()
    }

    private fun trackSoundNotices(
        screen: PcScreen,
        features: HostFeatureSet?,
    ) {
        val viewing = screen.viewing ?: return
        val state = screen.state
        if (!checkedInitialSound) {
            checkedInitialSound = true
            hadSoundWithPicture = viewing.sound
            when {
                !viewing.sound && state?.audio?.route == SoundRoute.OFF -> sink.onSoundOff()
                !viewing.sound && features?.sound != false && state?.audio?.route == SoundRoute.WITH_THE_PICTURE ->
                    sink.onSoundFailed()
            }
            return
        }
        if (hadSoundWithPicture && !viewing.sound && state?.audio?.route == SoundRoute.OFF) {
            sink.onSoundOff()
        }
        hadSoundWithPicture = viewing.sound
    }

    private fun recordFrameProgress(
        status: ViewerStatus?,
        nowMs: Long,
    ) {
        if (status != null && status.numbers.framesShown > lastFramesShown) {
            lastFramesShown = status.numbers.framesShown
            lastFrameChangeMs = nowMs
            hasShownFirstPicture = true
        }
        host.setPictureStill(hasShownFirstPicture && (nowMs - lastFrameChangeMs) >= STILL_PICTURE_SLEEP_MS)
    }

    private fun emitOverlayUpdate(
        screen: PcScreen?,
        features: HostFeatureSet?,
        status: ViewerStatus?,
        nowMs: Long,
        mediaSnapshot: PlayOverlayMediaSnapshot? = null,
    ) {
        val viewing = screen?.viewing
        val phase = status?.phase ?: viewing?.phase ?: ViewerPhase.OPENING
        val hostHides = status?.hostHidesItsScreen ?: viewing?.hostHidesItsScreen ?: false
        val hasMeasuredFrames = (status?.numbers?.framesShown ?: 0L) > 0L
        val suppressStaleFormat = formatTransitionGuard.shouldSuppressStaleDecoderFormat(status, nowMs)
        val hdr10 =
            if (hasMeasuredFrames && status != null && !suppressStaleFormat) {
                status.hdr10Active
            } else {
                viewing?.picture?.isHdr10 ?: currentVideo?.isHdr10 == true
            }
        if (!suppressStaleFormat) syncLiveDecodedFormat(status, hdr10)
        applyWindowColorMode(hdr10)
        sink.onStateUpdate(
            PlayMediaStateUpdate(
                screen = screen,
                features = features,
                status = status,
                phase = phase,
                hasFirstPicture = hasShownFirstPicture || hasMeasuredFrames,
                hostHidesScreen = hostHides,
                nowMs = nowMs,
                mediaSnapshot = mediaSnapshot,
            ),
        )
    }

    private fun syncLiveDecodedFormat(
        status: ViewerStatus?,
        hdr10: Boolean,
    ) {
        val base = currentVideo ?: return
        val next = resolveLiveDecodedVideo(base, status, hdr10)
        if (next != base) updateVideoGeometryAndRate(next)
    }

    private fun applyNegotiatedVideoIfChanged(video: StreamVideo) {
        if (lastNegotiatedVideo == video) return
        if (hasVideoFormatChanged(lastNegotiatedVideo, video)) {
            formatTransitionGuard.beginTransition(
                expectedWidth = video.width,
                expectedHeight = video.height,
                expectedHdr10 = video.isHdr10,
                nowMs = clockUptimeMs(),
            )
        }
        lastNegotiatedVideo = video
        updateVideoGeometryAndRate(video)
    }

    private fun updateVideoGeometryAndRate(video: StreamVideo) {
        val changed = currentVideo != video
        currentVideo = video
        if (!changed) return
        fitSurfaceToContainer()
        host.setPictureTargetMode(video.width, video.height, video.fps, video.isHdr10)
        host.applySurfaceFrameRate(attachedSurface, video.fps)
        applyWindowColorMode(video.isHdr10)
    }
}
