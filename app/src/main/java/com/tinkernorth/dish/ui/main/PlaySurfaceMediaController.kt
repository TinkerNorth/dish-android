// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.graphics.Rect
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.STILL_PICTURE_SLEEP_MS
import com.tinkernorth.dish.composer.isTerminalPictureEnding
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import kotlinx.coroutines.launch

internal class PlayMediaHostCallbacks(
    val setPictureStill: (Boolean) -> Unit,
    val setPictureTargetMode: (Int, Int, Int, Boolean) -> Unit,
    val clearPictureTargetMode: () -> Unit,
    val onVideoDimensionsUpdated: (Int, Int) -> Unit,
    val onCloseSurface: (Boolean) -> Unit,
)

/**
 * Owns live video surface geometry, HDR color mode, refresh-rate negotiation, viewer status
 * polling, sound toggle actions, and close-app lifecycle for [PlaySurfaceActivity].
 */
internal class PlaySurfaceMediaController(
    private val activity: PlaySurfaceActivity,
    private val binding: ActivityPlaySurfaceBinding,
    private val connectionId: String,
    private val isMoonlightSession: Boolean,
    private val overlay: PlaySurfacePillController,
    private val viewportMapper: ViewportCoordinateMapper,
    private val host: PlayMediaHostCallbacks,
) : SurfaceHolder.Callback {
    private val formatTransitionGuard = LiveFormatTransitionGuard()
    private val surfaceClipRect = Rect()
    private val surfaceClipInts = IntArray(4)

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
    private var lastFrameChangeMs: Long = SystemClock.uptimeMillis()
    var surfaceClosed: Boolean = false

    fun onLiveFormatReconfigureStarted(resolved: ResolvedStreamSettings) {
        formatTransitionGuard.beginTransition(
            expectedWidth = resolved.targetWidth,
            expectedHeight = resolved.targetHeight,
            expectedHdr10 = resolved.hdr10Enabled,
            nowMs = SystemClock.uptimeMillis(),
        )
    }

    fun handleMoonlightConnectionUpdate(conn: MoonlightConnection?) {
        if (surfaceClosed) return
        activity.hub
            .summary(connectionId)
            ?.label
            ?.let(overlay::updatePcName)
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
        activity.hub
            .summary(connectionId)
            ?.label
            ?.let(overlay::updatePcName)
        val picture = screen?.viewing?.picture
        if (picture != null) {
            hadPicture = true
            applyNegotiatedVideoIfChanged(picture)
            trackSoundNotices(screen)
        }
        val ended = screen?.ended
        val vanishedAfterOpen = hadPicture && picture == null && ended?.reason != EndReason.RESTARTED
        if (isTerminalPictureEnding(ended) || vanishedAfterOpen) {
            host.onCloseSurface(false)
            return
        }
        val status = activity.screenController.viewerStatus(connectionId)
        val rosterCount = screen?.state?.roster?.size ?: 0
        overlay.updateMultiStreamUi(
            canMove = canMoveScreenFromSurface(isMoonlightSession, screen),
            showViewers = !isMoonlightSession && rosterCount > 1,
            policyBadgeLabel = resolvePlayPolicyBadge(activity, screen),
        )
        updateOverlayFrom(screen, status)
    }

    fun pollViewerStatus() {
        if (surfaceClosed) return
        val nowMs = SystemClock.uptimeMillis()
        if (isMoonlightSession) {
            val conn = activity.moonlight.get(connectionId)
            val activeVideo = conn?.activeVideo
            if (activeVideo != null) {
                hadPicture = true
                applyNegotiatedVideoIfChanged(activeVideo)
            }
            val status = conn?.viewerStatus()
            recordFrameProgress(status, nowMs)
            updateOverlayFrom(
                screen = null,
                status = status,
                nowMs = nowMs,
                mediaSnapshot = buildMoonlightOverlaySnapshot(conn, activeVideo),
            )
            return
        }
        val screen = activity.screenController.screens.screenOf(connectionId)
        val status = activity.screenController.viewerStatus(connectionId)
        recordFrameProgress(status, nowMs)
        updateOverlayFrom(screen, status, nowMs)
    }

    fun fitSurfaceToContainer() {
        val video = currentVideo ?: return
        host.onVideoDimensionsUpdated(video.width, video.height)
        fitPlayPictureSurface(binding, video, viewportMapper, surfaceClipRect, surfaceClipInts)
    }

    fun applyCurrentViewportZoom() {
        applyPlayViewportZoom(
            binding = binding,
            mapper = viewportMapper,
            surfaceW = binding.pictureSurfaceView.width,
            surfaceH = binding.pictureSurfaceView.height,
            clipScratch = surfaceClipRect,
            clipIntScratch = surfaceClipInts,
        )
    }

    fun applyWindowColorMode(hdr10: Boolean) {
        if (hdr10 == activeHdrColorMode) return
        activeHdrColorMode = hdr10
        applyPlayWindowHdrColorMode(activity.window, hdr10)
    }

    fun muteSoundHere() {
        if (isMoonlightSession) {
            activity.moonlight.get(connectionId)?.setSound(false)
            return
        }
        activity.lifecycleScope.launch {
            activity.screenController.silenceTheSound(connectionId)
        }
    }

    fun requestSoundHere() {
        if (isMoonlightSession) {
            activity.moonlight.get(connectionId)?.setSound(true)
            return
        }
        activity.lifecycleScope.launch {
            val result = activity.screenController.giveTheSoundBack(connectionId)
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                overlay.showSoundFailed()
            }
        }
    }

    fun closeAppOnPc(
        app: ScreenApp,
        force: Boolean,
    ) {
        if (isMoonlightSession) {
            val hostPeer =
                activity.moonlight
                    .get(connectionId)
                    ?.host
                    ?.value
            if (hostPeer != null) activity.moonlight.quitHostApp(hostPeer)
            return
        }
        activity.lifecycleScope.launch {
            activity.screenController.closeApp(connectionId, app.id, force = force)
        }
    }

    fun stopActiveStreamViewer() {
        if (connectionId.isEmpty()) return
        if (isMoonlightSession) {
            activity.moonlight.get(connectionId)?.stopMediaViewer()
        } else {
            activity.screenController.stopThePictureAsync(connectionId)
        }
    }

    fun detachSurface() {
        attachedSurface = null
        if (connectionId.isNotEmpty()) {
            attachViewerSurface(null)
        }
    }

    fun restoreAfterTransientStop() {
        val holderSurface = binding.pictureSurfaceView.holder.surface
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
            attachViewerSurface(holderSurface)
        }
        val video = plan.videoToRestore ?: return
        fitSurfaceToContainer()
        host.setPictureTargetMode(video.width, video.height, video.fps, video.isHdr10)
        applyPlaySurfaceFrameRate(attachedSurface, video.fps)
        applyWindowColorMode(video.isHdr10)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (surfaceClosed || connectionId.isEmpty()) return
        attachedSurface = holder.surface
        attachViewerSurface(holder.surface)
        applyPlaySurfaceFrameRate(holder.surface, currentVideo?.fps)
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
            attachViewerSurface(holder.surface)
        }
        applyPlaySurfaceFrameRate(holder.surface, currentVideo?.fps)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        detachSurface()
    }

    private fun attachViewerSurface(surface: Surface?) {
        if (isMoonlightSession) {
            activity.moonlight.get(connectionId)?.setSurface(surface)
        } else {
            activity.screenController.setSurface(connectionId, surface)
        }
    }

    private fun trackSoundNotices(screen: PcScreen) {
        val viewing = screen.viewing ?: return
        val state = screen.state
        val features = activity.hostFeaturesStore.featuresFor(connectionId)
        if (!checkedInitialSound) {
            checkedInitialSound = true
            hadSoundWithPicture = viewing.sound
            when {
                !viewing.sound && state?.audio?.route == SoundRoute.OFF -> overlay.showSoundOff()
                !viewing.sound && features?.sound != false && state?.audio?.route == SoundRoute.WITH_THE_PICTURE ->
                    overlay.showSoundFailed()
            }
            return
        }
        if (hadSoundWithPicture && !viewing.sound && state?.audio?.route == SoundRoute.OFF) {
            overlay.showSoundOff()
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

    private fun updateOverlayFrom(
        screen: PcScreen?,
        status: ViewerStatus?,
        nowMs: Long = SystemClock.uptimeMillis(),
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
        overlay.updateState(
            screen = screen,
            features = activity.hostFeaturesStore.featuresFor(connectionId),
            status = status,
            phase = phase,
            hasFirstPicture = hasShownFirstPicture || hasMeasuredFrames,
            hostHidesScreen = hostHides,
            nowMs = nowMs,
            mediaSnapshot = mediaSnapshot,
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
                nowMs = SystemClock.uptimeMillis(),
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
        applyPlaySurfaceFrameRate(attachedSurface, video.fps)
        applyWindowColorMode(video.isHdr10)
    }
}
