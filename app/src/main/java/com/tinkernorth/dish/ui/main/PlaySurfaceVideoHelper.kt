// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.view.Surface
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import androidx.core.view.WindowInsetsCompat
import com.tinkernorth.dish.composer.fitPictureSize
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.screen.ViewerStatus

internal fun applyPlayDisplayLowLatency(
    window: Window,
    enabled: Boolean,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        window.setPreferMinimalPostProcessing(enabled)
    }
}

internal fun applyPlayWindowHdrColorMode(
    window: Window,
    hdr10: Boolean,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    window.colorMode = if (hdr10) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
}

internal fun applyPlaySurfaceFrameRate(
    surface: Surface?,
    fps: Int?,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || surface == null || !surface.isValid) return
    if (fps == null || fps <= 0) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        surface.setFrameRate(
            fps.toFloat(),
            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
            Surface.CHANGE_FRAME_RATE_ALWAYS,
        )
    } else {
        surface.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
    }
}

internal fun fitPlayPictureSurface(
    binding: ActivityPlaySurfaceBinding,
    video: StreamVideo,
    mapper: ViewportCoordinateMapper? = null,
    clipScratch: Rect? = null,
    clipIntScratch: IntArray? = null,
) {
    binding.playCursorOverlay.setVideoSize(video.width, video.height)
    val frameW = binding.pictureFrame.width
    val frameH = binding.pictureFrame.height
    mapper?.setViewport(frameW.toFloat(), frameH.toFloat())
    mapper?.setVideoSize(video.width, video.height)
    val fitted = fitPictureSize(frameW, frameH, video.width, video.height)
    if (fitted.width <= 0 || fitted.height <= 0) return
    syncFrameChildSize(binding.pictureSurfaceView, fitted.width, fitted.height)
    syncFrameChildSize(binding.playCursorOverlay, fitted.width, fitted.height)
    if (mapper != null && clipScratch != null && clipIntScratch != null) {
        applyPlayViewportZoom(binding, mapper, fitted.width, fitted.height, clipScratch, clipIntScratch)
    }
}

/**
 * Applies pinch-zoom `(scale, panX, panY)` identically to `SurfaceView` and `PlayCursorOverlayView`
 * AND sets explicit inverse-transformed `SurfaceView.clipBounds` (pre-allocated [clipScratch], `A-8`)
 * so zoomed video never bleeds past its container on API 24–32 / Foldable Tabletop mode.
 */
internal fun applyPlayViewportZoom(
    binding: ActivityPlaySurfaceBinding,
    mapper: ViewportCoordinateMapper,
    surfaceW: Int,
    surfaceH: Int,
    clipScratch: Rect,
    clipIntScratch: IntArray,
) {
    val surface = binding.pictureSurfaceView
    val cursor = binding.playCursorOverlay
    surface.scaleX = mapper.scale
    surface.scaleY = mapper.scale
    surface.translationX = mapper.panX
    surface.translationY = mapper.panY
    cursor.scaleX = mapper.scale
    cursor.scaleY = mapper.scale
    cursor.translationX = mapper.panX
    cursor.translationY = mapper.panY
    if (mapper.isZoomed && surfaceW > 0 && surfaceH > 0) {
        mapper.computeSurfaceClipBounds(surfaceW, surfaceH, clipIntScratch)
        clipScratch.set(clipIntScratch[0], clipIntScratch[1], clipIntScratch[2], clipIntScratch[3])
        surface.clipBounds = clipScratch
    } else if (surface.clipBounds != null) {
        surface.clipBounds = null
    }
}

internal fun resolveLiveDecodedVideo(
    base: StreamVideo,
    status: ViewerStatus?,
    hdr10: Boolean,
): StreamVideo {
    val outW = status?.outputWidth ?: 0
    val outH = status?.outputHeight ?: 0
    val nextW = if (outW > 0) outW else base.width
    val nextH = if (outH > 0) outH else base.height
    val nextHdr = if (hdr10) StreamHdrProfile.HDR10 else StreamHdrProfile.SDR
    return if (nextW != base.width || nextH != base.height || base.hdr != nextHdr) {
        base.copy(width = nextW, height = nextH, hdr = nextHdr)
    } else {
        base
    }
}

/**
 * Prevents the 500 ms viewer poll from transiently reverting [PlaySurfaceActivity]'s active video
 * geometry, `preferredDisplayModeId`, and `window.colorMode` back to the pre-reconfigure mode
 * while a Fast Path 2/3 live reconfigure is in flight and the decoder has not yet emitted its new
 * `onFormat` callback.
 */
internal class LiveFormatTransitionGuard(
    private val graceWindowMs: Long = DEFAULT_GRACE_WINDOW_MS,
) {
    private var expectedWidth: Int = 0
    private var expectedHeight: Int = 0
    private var expectedHdr10: Boolean = false
    private var startedAtMs: Long = 0L
    private var active: Boolean = false

    val isPending: Boolean get() = active

    fun beginTransition(
        expectedWidth: Int,
        expectedHeight: Int,
        expectedHdr10: Boolean,
        nowMs: Long,
    ) {
        this.expectedWidth = expectedWidth
        this.expectedHeight = expectedHeight
        this.expectedHdr10 = expectedHdr10
        this.startedAtMs = nowMs
        this.active = true
    }

    fun clear() {
        active = false
    }

    /**
     * Returns true while stale pre-transition decoder status should be suppressed. Automatically
     * clears once the decoder reports the expected format or once [graceWindowMs] elapses.
     */
    fun shouldSuppressStaleDecoderFormat(
        status: ViewerStatus?,
        nowMs: Long,
    ): Boolean {
        if (!active) return false
        if (nowMs - startedAtMs >= graceWindowMs) {
            active = false
            return false
        }
        val outW = status?.outputWidth ?: 0
        val outH = status?.outputHeight ?: 0
        val dimsMatched = expectedWidth <= 0 || expectedHeight <= 0 || (outW == expectedWidth && outH == expectedHeight)
        val hdrMatched = status != null && status.hdr10Active == expectedHdr10
        if (dimsMatched && hdrMatched) {
            active = false
            return false
        }
        return true
    }

    companion object {
        const val DEFAULT_GRACE_WINDOW_MS = 2_500L
    }
}

internal fun applyPlayCutoutInsets(
    view: View,
    insets: WindowInsetsCompat,
    commandBar: PlaySurfaceCommandBarBinder,
): WindowInsetsCompat {
    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
    val startPx = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) cutout.right else cutout.left
    commandBar.applyCutoutInsets(
        topPx = cutout.top,
        startPx = startPx,
        bottomPx = maxOf(cutout.bottom, nav.bottom),
    )
    return insets
}

internal fun hidePlayChromeForPipTile(binding: ActivityPlaySurfaceBinding) {
    binding.pictureSurfaceView.visibility = View.INVISIBLE
    binding.playCursorOverlay.clearCursor()
    binding.layerContainer.visibility = View.GONE
    binding.playSurfaceOverlayHost.visibility = View.GONE
    binding.playStatusBanner.visibility = View.GONE
    binding.playTelemetryHud.visibility = View.GONE
    binding.playSummonHandle.visibility = View.GONE
    binding.playCommandOverlay.visibility = View.GONE
}

private fun syncFrameChildSize(
    view: View,
    width: Int,
    height: Int,
) {
    val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
    if (lp.width == width && lp.height == height) return
    lp.width = width
    lp.height = height
    view.layoutParams = lp
}

internal class PlayInputStack(
    val inputBridge: PlaySurfaceInputBridge,
    val layers: PlaySurfaceInputLayers,
    val mouseEngine: com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine,
)
