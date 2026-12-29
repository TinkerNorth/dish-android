// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.ViewGroup
import androidx.core.view.updatePadding
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.ui.common.Posture

internal fun createPlayQuickSettingsController(
    activity: PlaySurfaceActivity,
    connectionId: String,
    isMoonlight: Boolean,
    overlay: PlaySurfacePillController,
    onLiveFormatReconfigure: (ResolvedStreamSettings) -> Unit = {},
    onDismissOverlay: () -> Unit = {},
): PlayQuickSettingsController =
    PlayQuickSettingsController(
        activity = activity,
        connectionId = connectionId,
        isMoonlight = isMoonlight,
        isTelevision = activity.tvFormFactor.isTelevision,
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
        onLiveFormatReconfigure = onLiveFormatReconfigure,
        onDismissOverlay = onDismissOverlay,
    )

internal fun createPlayInputStack(
    activity: PlaySurfaceActivity,
    binding: ActivityPlaySurfaceBinding,
    connectionId: String,
    isMoonlightSession: Boolean,
    viewportMapper: ViewportCoordinateMapper,
    bridgeCallbacks: PlayInputBridgeCallbacks,
    chromeCallbacks: PlayChromeCallbacks,
    mouseCanvasCallback: PlayMouseCanvasCallback,
): PlayInputStack {
    val satSink = if (isMoonlightSession) null else SatellitePlayInputSink(connectionId, activity.satellite)
    val mlSink = if (isMoonlightSession) MoonlightPlayInputSink(connectionId, activity.moonlight) else null
    val router = PlayInputRouter(isMoonlight = isMoonlightSession, satellite = satSink, moonlight = mlSink)
    val mouseEngine = ScreenMouseTouchEngine(viewportMapper, router)
    val inputBridge =
        PlaySurfaceInputBridge(
            connectionId = connectionId,
            isTelevision = activity.tvFormFactor.isTelevision,
            rootView = binding.root,
            cursorOverlay = binding.playCursorOverlay,
            mapper = viewportMapper,
            router = router,
            satellite = activity.satellite,
            screenController = activity.screenController,
            callbacks = bridgeCallbacks,
        )
    binding.playImeProxy.imeListener = inputBridge
    val stores =
        PlaySurfacePadStores(
            controlModeStore = activity.controlModeStore,
            inputRateStore = activity.inputRateStore,
            virtualFeedback = activity.virtualFeedback,
            micMute = activity.micMute,
            padArrangements = activity.padArrangements,
            lastPadSkin = activity.lastPadSkin,
            mouseSurfaceStore = activity.mouseSurfaceStore,
            pointerRefusedStore = activity.pointerRefusedStore,
        )
    val deps = PlaySurfaceLayerDeps(activity.hub, activity.satellite, router, mlSink, mouseEngine, stores)
    val layers = PlaySurfaceInputLayers(activity, binding, connectionId, deps, mouseCanvasCallback)
    val chromeController =
        if (!activity.tvFormFactor.isTelevision) {
            PlaySurfaceChromeController(
                activity = activity,
                binding = binding,
                controlModeStore = activity.controlModeStore,
                mapper = viewportMapper,
                mouseEngine = mouseEngine,
                inputBridge = inputBridge,
                chromeCallbacks = chromeCallbacks,
            )
        } else {
            null
        }
    return PlayInputStack(inputBridge = inputBridge, layers = layers, chromeController = chromeController)
}

internal fun applyPlayFoldablePosture(
    binding: ActivityPlaySurfaceBinding,
    posture: Posture,
) {
    val lp = binding.pictureFrame.layoutParams
    if (posture is Posture.Tabletop) {
        val hingeTop = posture.hingeBounds.top.coerceAtLeast(1)
        val hingeBottom = posture.hingeBounds.bottom.coerceAtLeast(hingeTop)
        if (lp.height != hingeTop) {
            lp.height = hingeTop
            binding.pictureFrame.layoutParams = lp
        }
        binding.layerContainer.updatePadding(top = hingeBottom)
    } else {
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            binding.pictureFrame.layoutParams = lp
        }
        if (binding.layerContainer.paddingTop != 0) {
            binding.layerContainer.updatePadding(top = 0)
        }
    }
}

internal fun buildMoonlightOverlaySnapshot(
    conn: MoonlightConnection?,
    activeVideo: StreamVideo?,
): PlayOverlayMediaSnapshot {
    val mlApp =
        conn?.sessionAppName?.takeIf(String::isNotBlank)?.let { name ->
            ScreenApp(id = conn.sessionAppId.orEmpty(), kind = ScreenAppKind.OTHER, name = name, running = true)
        }
    return PlayOverlayMediaSnapshot(
        video = activeVideo,
        runningApp = mlApp,
        soundActive = conn?.isSoundEnabled == true,
        audioChannels = conn?.sessionAudioChannels ?: SOUND_CHANNELS,
    )
}

internal fun hasVideoFormatChanged(
    previous: StreamVideo?,
    next: StreamVideo,
): Boolean {
    if (previous == null) return false
    val sizeChanged = previous.width != next.width || previous.height != next.height
    return sizeChanged || previous.isHdr10 != next.isHdr10
}
