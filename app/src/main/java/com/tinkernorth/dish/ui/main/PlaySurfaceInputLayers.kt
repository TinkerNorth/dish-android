// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.HybridMouseStyle
import com.tinkernorth.dish.core.model.HybridPreset
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.padOrientationFor
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.MOUSE_ENGINE_MODE_DIRECT
import com.tinkernorth.dish.hotpath.overlay.MOUSE_ENGINE_MODE_NATIVE_TOUCH
import com.tinkernorth.dish.hotpath.overlay.MOUSE_ENGINE_MODE_TRACKPAD
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.ResendPacer
import com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.VirtualPadFeedback
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.common.PadFrame
import com.tinkernorth.dish.ui.common.observeWhileStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal class PlaySurfacePadStores(
    val controlModeStore: PlayControlModeStore,
    val inputRateStore: InputRateStore,
    val virtualFeedback: VirtualPadFeedbackStore,
    val micMute: MicMuteStore,
    val padArrangements: PadArrangementStore,
    val lastPadSkin: LastPadSkinStore,
    val mouseSurfaceStore: MouseSurfaceStore,
    val pointerRefusedStore: PointerRefusedStore,
)

internal class PlaySurfaceLayerDeps(
    val hub: ConnectionCoordinator,
    val satellite: SatelliteConnectionManager,
    val capabilityComposer: CapabilityComposer,
    val router: PlayInputRouter,
    val moonlightSink: MoonlightPlayInputSink?,
    val mouseEngine: ScreenMouseTouchEngine,
    val stores: PlaySurfacePadStores,
)

/**
 * Owns all 5 translucent superimposed Play control modes (`NONE | TRACKPAD | DIRECT_TOUCH |
 * GAMEPAD | HYBRID`) over the live `SurfaceView` without recreating or flickering video (D-106).
 * Routes BOTH Satellite AND Moonlight overlay input through [PlayInputRouter].
 */
internal class PlaySurfaceInputLayers(
    private val owner: LifecycleOwner,
    private val binding: ActivityPlaySurfaceBinding,
    private val connectionId: String,
    private val deps: PlaySurfaceLayerDeps,
    private val mouseCanvasCallback: PlayMouseCanvasCallback,
) : GamepadTouchView.Listener {
    @Volatile var activeMode: PlayControlMode = PlayControlMode.NONE
        private set

    val activeLayer: PlayLayer get() = legacyLayerForMode(activeMode)

    private val isMoonlight: Boolean = connectionId.startsWith(MoonlightConnection.ID_PREFIX)
    private val padOrientation = MutableStateFlow(PadOrientation.LANDSCAPE)
    private var currentSkin: GamepadSkin = deps.stores.lastPadSkin.state.value

    @Volatile private var micMuted: Boolean = false
    private var micMuteDown: Boolean = false
    private val uiReport = TouchpadReportBuffer()
    private val resendReport = TouchpadReportBuffer()
    private val gamepadLatch = GamepadReportLatch()
    private val gamepadTrackpadLatch = TouchpadReportLatch()
    private val trackpadResendPacer = ResendPacer()

    fun install(initialMode: PlayControlMode) {
        wireGamepadLayer()
        binding.playMouseTouchCanvas.attach(deps.mouseEngine, mouseCanvasCallback)
        binding.layerContainer.bindHybridChildren(binding.playGamepadLayer, binding.playMouseTouchCanvas)
        // Legacy opaque split layers stay permanently hidden on PlaySurface (standalone activities untouched).
        binding.playTouchpadLayer.isVisible = false
        binding.playMouseLayer.isVisible = false
        observeGamepadStores()
        observeControlPreferences()
        setMode(initialMode)
    }

    fun setMode(mode: PlayControlMode) {
        val wasPointer = isPointerMode(activeMode)
        activeMode = mode
        binding.layerContainer.hybridSplitEnabled = mode == PlayControlMode.HYBRID
        val showGamepad = mode == PlayControlMode.GAMEPAD || mode == PlayControlMode.HYBRID
        val showMouseCanvas =
            mode == PlayControlMode.TRACKPAD ||
                mode == PlayControlMode.DIRECT_TOUCH ||
                mode == PlayControlMode.HYBRID
        binding.playGamepadLayer.isVisible = showGamepad
        binding.playMouseTouchCanvas.isVisible = showMouseCanvas
        if (showGamepad && isMoonlight) {
            deps.moonlightSink?.ensureVirtualPadAcquired()
        }
        applyMouseEngineSubMode(mode, deps.stores.controlModeStore.state.value)
        val isPointer = isPointerMode(mode)
        if (wasPointer != isPointer) {
            deps.stores.mouseSurfaceStore.setOpen(connectionId, isPointer)
        }
    }

    fun setLayer(layer: PlayLayer) {
        setMode(modeForLegacyLayer(layer))
    }

    fun setArranging(enabled: Boolean) {
        binding.playGamepadLayer.arranging = enabled
        if (enabled && activeMode != PlayControlMode.GAMEPAD && activeMode != PlayControlMode.HYBRID) {
            setMode(PlayControlMode.GAMEPAD)
        }
    }

    fun onStart() {
        if (isPointerMode(activeMode)) {
            deps.stores.mouseSurfaceStore.setOpen(connectionId, true)
        }
    }

    fun onStop() {
        deps.mouseEngine.onCancel(SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        if (isPointerMode(activeMode)) {
            deps.stores.mouseSurfaceStore.setOpen(connectionId, false)
        }
    }

    fun resendIfReady(resendDue: (Boolean) -> Boolean) {
        if (!isMoonlight) {
            val summary = deps.hub.summary(connectionId) ?: return
            if (!summary.live.isLiveLink()) return
        }
        if (activeMode == PlayControlMode.GAMEPAD || activeMode == PlayControlMode.HYBRID) {
            resendGamepad(resendDue)
        }
    }

    override fun onGamepadStateChanged(state: GamepadTouchView.GamepadState) {
        deps.stores.inputRateStore.recordScreenSample()
        applyMicMuteEdge(state)
        gamepadLatch.record(state)
        if (!isMoonlight &&
            deps.hub
                .summary(connectionId)
                ?.live
                ?.isLiveLink() != true
        ) {
            return
        }
        sendRoutedGamepad(state)
    }

    override fun onTrackpadStateChanged(state: TouchpadState) {
        deps.stores.inputRateStore.recordScreenSample()
        gamepadTrackpadLatch.record(state)
        if (isMoonlight ||
            deps.hub
                .summary(connectionId)
                ?.live
                ?.isLiveLink() != true
        ) {
            return
        }
        sendSatelliteTouchpad(VIRTUAL_SLOT_ID, state, uiReport)
    }

    private fun wireGamepadLayer() {
        val pad = binding.playGamepadLayer
        pad.overPicture = true
        pad.skin = currentSkin
        pad.listener = this
        // Never summon Command Overlay on stray open-canvas taps over live video (D-106).
        pad.onBackgroundTouch = null
        pad.onPadFrame = ::onPadFrameChanged
        pad.trackpadMode = GamepadTouchView.TrackpadMode.NONE
    }

    private fun observeGamepadStores() {
        val arrangements =
            combine(deps.stores.padArrangements.state, deps.stores.lastPadSkin.state, padOrientation, ::resolveArrangement)
                .distinctUntilChanged()
        owner.observeWhileStarted(arrangements) { binding.playGamepadLayer.arrangement = it }
        owner.observeWhileStarted(deps.stores.virtualFeedback.state, ::applyVirtualFeedback)
        owner.observeWhileStarted(deps.stores.micMute.state, ::applyMicMuteState)
        owner.observeWhileStarted(deps.capabilityComposer.state, ::applySlotCapabilities)
    }

    private fun resolveArrangement(
        all: Map<PadArrangementKey, PadArrangement>,
        skin: GamepadSkin,
        orientation: PadOrientation,
    ): PadArrangement {
        currentSkin = skin
        binding.playGamepadLayer.skin = skin
        return all[PadArrangementKey(skin, orientation)] ?: PadArrangement()
    }

    private fun observeControlPreferences() {
        owner.observeWhileStarted(deps.stores.controlModeStore.state, ::applyControlPreferences)
    }

    private fun applyControlPreferences(prefs: PlayControlPreferences) {
        binding.playGamepadLayer.overlayOpacity = prefs.padOverlayOpacity
        binding.playGamepadLayer.overlayScale = prefs.padOverlayScale
        binding.playGamepadLayer.stickBehavior = prefs.stickBehavior
        binding.playGamepadLayer.hapticsEnabled = prefs.padHapticsEnabled
        binding.playGamepadLayer.hybridLeftOnly =
            activeMode == PlayControlMode.HYBRID &&
            prefs.hybridPreset == HybridPreset.LEFT_STICK_PLUS_MOUSE
        applyMouseEngineSubMode(activeMode, prefs)
    }

    private fun applyMouseEngineSubMode(
        mode: PlayControlMode,
        prefs: PlayControlPreferences,
    ) {
        binding.playGamepadLayer.hybridLeftOnly =
            mode == PlayControlMode.HYBRID &&
            prefs.hybridPreset == HybridPreset.LEFT_STICK_PLUS_MOUSE
        val engineMode =
            when (mode) {
                PlayControlMode.DIRECT_TOUCH ->
                    if (prefs.nativeMultiTouchEnabled) MOUSE_ENGINE_MODE_NATIVE_TOUCH else MOUSE_ENGINE_MODE_DIRECT
                PlayControlMode.HYBRID ->
                    if (prefs.hybridMouseStyle == HybridMouseStyle.DIRECT_TOUCH) {
                        MOUSE_ENGINE_MODE_DIRECT
                    } else {
                        MOUSE_ENGINE_MODE_TRACKPAD
                    }
                else -> MOUSE_ENGINE_MODE_TRACKPAD
            }
        deps.mouseEngine.setMode(engineMode)
    }

    private fun applyMicMuteState(muted: Map<String, Boolean>) {
        val value = muted[VIRTUAL_SLOT_ID] ?: MicMuteStore.DEFAULT_MUTED
        micMuted = value
        binding.playGamepadLayer.micMuted = value
    }

    private fun applySlotCapabilities(caps: Map<String, SlotCapabilities>) {
        val cap = caps[VIRTUAL_SLOT_ID] ?: SlotCapabilities.NONE
        binding.playGamepadLayer.analogTriggers = cap.typeOk(Feature.ANALOG_TRIGGERS)
        binding.playGamepadLayer.trackpadMode =
            if (!isMoonlight && cap.typeOk(Feature.TOUCHPAD)) {
                GamepadTouchView.TrackpadMode.TOUCH
            } else {
                GamepadTouchView.TrackpadMode.NONE
            }
    }

    private fun applyVirtualFeedback(fb: VirtualPadFeedback) {
        binding.playGamepadLayer.lightbarColor = fb.lightbarColor
        binding.playGamepadLayer.playerLedMask = fb.playerLedMask
        binding.playGamepadLayer.leftTriggerEffect = fb.leftTriggerEffect
        binding.playGamepadLayer.rightTriggerEffect = fb.rightTriggerEffect
        binding.playGamepadLayer.micMuteLedState = fb.micLedState
    }

    private fun onPadFrameChanged(frame: PadFrame) {
        padOrientation.value = padOrientationFor(frame.width, frame.height, frame.density)
    }

    private fun resendGamepad(resendDue: (Boolean) -> Boolean) {
        if (gamepadLatch.hasReported) {
            val changed = gamepadLatch.refreshResendSnapshot()
            if (resendDue(changed)) sendRoutedGamepad(gamepadLatch.resent)
        }
        if (!isMoonlight && gamepadTrackpadLatch.hasReported) {
            val changed = gamepadTrackpadLatch.refreshResendSnapshot()
            if (trackpadResendPacer.resendDue(changed)) {
                sendSatelliteTouchpad(VIRTUAL_SLOT_ID, gamepadTrackpadLatch.resent, resendReport)
            }
        }
    }

    private fun applyMicMuteEdge(state: GamepadTouchView.GamepadState) {
        val down = state.buttons and GamepadTouchView.BTN_MIC_MUTE != 0
        val edge = pressEdge(wasDown = micMuteDown, isDown = down)
        micMuteDown = down
        if (edge == PressEdge.DOWN) {
            micMuted = deps.stores.micMute.toggle(VIRTUAL_SLOT_ID)
        }
    }

    private fun sendRoutedGamepad(state: GamepadTouchView.GamepadState) {
        deps.router.sendGamepadHid(
            hidButtons = state.buttons,
            hatSwitch = state.hatSwitch,
            lt = state.leftTrigger,
            rt = state.rightTrigger,
            lx = state.leftX.toInt(),
            ly = state.leftY.toInt(),
            rx = state.rightX.toInt(),
            ry = state.rightY.toInt(),
            micMuted = micMuted,
        )
    }

    private fun sendSatelliteTouchpad(
        slotId: String,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        deps.satellite.get(connectionId)?.sendTouchpad(slotId, buffer.reportOf(state, buttonPressed = state.buttonPressed))
    }

    private fun isPointerMode(mode: PlayControlMode): Boolean =
        mode == PlayControlMode.TRACKPAD || mode == PlayControlMode.DIRECT_TOUCH || mode == PlayControlMode.HYBRID

    private companion object {
        const val NS_PER_US = 1_000L
    }
}

internal fun modeForLegacyLayer(layer: PlayLayer): PlayControlMode =
    when (layer) {
        PlayLayer.NONE -> PlayControlMode.NONE
        PlayLayer.GAMEPAD -> PlayControlMode.GAMEPAD
        PlayLayer.TOUCHPAD, PlayLayer.MOUSE -> PlayControlMode.TRACKPAD
    }

internal fun legacyLayerForMode(mode: PlayControlMode): PlayLayer =
    when (mode) {
        PlayControlMode.NONE -> PlayLayer.NONE
        PlayControlMode.GAMEPAD, PlayControlMode.HYBRID -> PlayLayer.GAMEPAD
        PlayControlMode.TRACKPAD, PlayControlMode.DIRECT_TOUCH -> PlayLayer.MOUSE
    }
