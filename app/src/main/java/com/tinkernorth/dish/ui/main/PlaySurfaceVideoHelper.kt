// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.pm.ActivityInfo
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
) {
    binding.playCursorOverlay.setVideoSize(video.width, video.height)
    val fitted = fitPictureSize(binding.pictureFrame.width, binding.pictureFrame.height, video.width, video.height)
    if (fitted.width <= 0 || fitted.height <= 0) return
    syncFrameChildSize(binding.pictureSurfaceView, fitted.width, fitted.height)
    syncFrameChildSize(binding.playCursorOverlay, fitted.width, fitted.height)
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

internal fun applyPlayCutoutInsets(
    view: View,
    insets: WindowInsetsCompat,
    overlay: PlaySurfacePillController,
): WindowInsetsCompat {
    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
    val startPx = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) cutout.right else cutout.left
    overlay.applyCutoutInsets(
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

internal fun createPlayQuickSettingsController(
    activity: PlaySurfaceActivity,
    connectionId: String,
    isMoonlight: Boolean,
    overlay: PlaySurfacePillController,
): PlayQuickSettingsController =
    PlayQuickSettingsController(
        activity = activity,
        connectionId = connectionId,
        isMoonlight = isMoonlight,
        isTelevision = activity.tvFormFactor.isTelevision,
        isHandheld = activity.handheldFormFactor.isHandheldActive(hasAttachedPhysicalController = true),
        deps =
            PlayQuickSettingsDeps(
                screenController = activity.screenController,
                moonlight = activity.moonlight,
                streamSettings = activity.streamSettingsRepository,
                deviceSource = activity.viewerDeviceSource,
                hostFeaturesStore = activity.hostFeaturesStore,
                moonlightHostFacts = activity.moonlightHostFacts,
                themePreferenceStore = activity.themePreferenceStore,
            ),
        onTransientBanner = overlay::setLiveQualityBanner,
    )

internal fun createPlaySurfaceLayers(
    activity: PlaySurfaceActivity,
    binding: ActivityPlaySurfaceBinding,
    connectionId: String,
    overlay: PlaySurfacePillController,
): PlaySurfaceInputLayers {
    val deps =
        PlaySurfaceLayerDeps(
            hub = activity.hub,
            satellite = activity.satellite,
            inputRateStore = activity.inputRateStore,
            virtualFeedback = activity.virtualFeedback,
            micMute = activity.micMute,
            padArrangements = activity.padArrangements,
            lastPadSkin = activity.lastPadSkin,
            mouseSurfaceStore = activity.mouseSurfaceStore,
            pointerRefusedStore = activity.pointerRefusedStore,
        )
    return PlaySurfaceInputLayers(activity, binding, connectionId, deps, onBackgroundTouch = overlay::toggleOverlay)
}
