// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.input.hidToXusb
import com.tinkernorth.dish.core.input.withMicMute
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.padOrientationFor
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.ResendPacer
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.VirtualPadFeedback
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.common.PadFrame
import com.tinkernorth.dish.ui.common.TouchpadSurfaceView
import com.tinkernorth.dish.ui.common.installAdaptiveOverlaySplit
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.updateExtendedMouseButtonsLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal class PlaySurfaceLayerDeps(
    val hub: ConnectionCoordinator,
    val satellite: SatelliteConnectionManager,
    val inputRateStore: InputRateStore,
    val virtualFeedback: VirtualPadFeedbackStore,
    val micMute: MicMuteStore,
    val padArrangements: PadArrangementStore,
    val lastPadSkin: LastPadSkinStore,
    val mouseSurfaceStore: MouseSurfaceStore,
    val pointerRefusedStore: PointerRefusedStore,
)

/**
 * Owns the three zero-latency View touch layers (Gamepad, Touchpad, Mouse) hosted above the
 * [PlaySurfaceActivity] picture ground. Switching layers toggles visibility without touching or
 * recreating the underlying SurfaceView (D-91).
 */
internal class PlaySurfaceInputLayers(
    private val activity: PlaySurfaceActivity,
    private val binding: ActivityPlaySurfaceBinding,
    private val connectionId: String,
    private val deps: PlaySurfaceLayerDeps,
    private val onBackgroundTouch: () -> Unit,
) : GamepadTouchView.Listener {
    var activeLayer: PlayLayer = PlayLayer.NONE
        private set

    private val padOrientation = MutableStateFlow(PadOrientation.LANDSCAPE)
    private val skin: GamepadSkin = deps.lastPadSkin.state.value

    @Volatile private var lastGamepadState: GamepadTouchView.GamepadState? = null

    @Volatile private var lastGamepadTrackpad: TouchpadState? = null

    @Volatile private var lastTouchpadState: TouchpadState? = null

    @Volatile private var micMuted: Boolean = false

    @Volatile private var cachedTouchpadSlotId: String = VIRTUAL_SLOT_ID
    private var micMuteDown: Boolean = false
    private var touchpadClickHeld: Boolean = false
    private var mouseLeftHeld: Boolean = false
    private var mouseRightHeld: Boolean = false
    private var mouseMiddleHeld: Boolean = false
    private val releaseMiddleClickRunnable = Runnable(::releaseMiddleClick)
    private val clickTouchpadFrame = TouchpadState()

    private val uiReport = TouchpadReportBuffer()
    private val resendReport = TouchpadReportBuffer()
    private val mouseLatch = MouseReportLatch()

    // Resend-thread-only snapshots and pacers.
    private var lastResentGamepad: GamepadTouchView.GamepadState? = null
    private var lastResentGamepadTrackpad: TouchpadState? = null
    private var lastResentTouchpad: TouchpadState? = null
    private val trackpadResendPacer = ResendPacer()

    fun install(initialLayer: PlayLayer) {
        wireGamepadLayer()
        wireTouchpadLayer()
        wireMouseLayer()
        observeGamepadStores()
        observePointerRefused()
        setLayer(initialLayer)
    }

    fun setLayer(layer: PlayLayer) {
        val wasMouse = activeLayer == PlayLayer.MOUSE
        activeLayer = layer
        binding.playGamepadLayer.isVisible = layer == PlayLayer.GAMEPAD
        binding.playTouchpadLayer.isVisible = layer == PlayLayer.TOUCHPAD
        binding.playMouseLayer.isVisible = layer == PlayLayer.MOUSE
        val isMouse = layer == PlayLayer.MOUSE
        if (wasMouse != isMouse) {
            deps.mouseSurfaceStore.setOpen(connectionId, isMouse)
        }
    }

    fun onStart() {
        if (activeLayer == PlayLayer.MOUSE) {
            deps.mouseSurfaceStore.setOpen(connectionId, true)
        }
    }

    fun onStop() {
        binding.root.removeCallbacks(releaseMiddleClickRunnable)
        mouseMiddleHeld = false
        if (activeLayer == PlayLayer.MOUSE) {
            deps.mouseSurfaceStore.setOpen(connectionId, false)
        }
    }

    fun resendIfReady(resendDue: (Boolean) -> Boolean) {
        val summary = deps.hub.summary(connectionId) ?: return
        if (!summary.live.isLiveLink()) return
        when (activeLayer) {
            PlayLayer.GAMEPAD -> resendGamepad(resendDue)
            PlayLayer.TOUCHPAD -> resendTouchpad(resendDue)
            PlayLayer.MOUSE -> resendMouse(resendDue)
            PlayLayer.NONE -> Unit
        }
    }

    override fun onGamepadStateChanged(state: GamepadTouchView.GamepadState) {
        deps.inputRateStore.recordScreenSample()
        applyMicMuteEdge(state)
        lastGamepadState = state
        if (deps.hub
                .summary(connectionId)
                ?.live
                ?.isLiveLink() != true
        ) {
            return
        }
        sendSatelliteGamepad(state)
    }

    override fun onTrackpadStateChanged(state: TouchpadState) {
        deps.inputRateStore.recordScreenSample()
        lastGamepadTrackpad = state
        if (deps.hub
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
        pad.skin = skin
        pad.listener = this
        pad.onBackgroundTouch = onBackgroundTouch
        pad.onPadFrame = ::onPadFrameChanged
        pad.trackpadMode = GamepadTouchView.TrackpadMode.NONE
    }

    private fun wireTouchpadLayer() {
        binding.playBtnPadClick.onHeldChanged = ::onTouchpadClickHeld
        binding.playTouchpadMovePad.overPicture = true
        binding.playTouchpadMovePad.clickWhenTouched = false
        binding.playTouchpadMovePad.label = activity.getString(R.string.touchpad_pad_move_label)
        binding.playTouchpadMovePad.hint = activity.getString(R.string.touchpad_pad_move_hint)
        binding.playTouchpadMovePad.listener = TouchpadLayerListener()
        installAdaptiveOverlaySplit(
            surfaceRoot = binding.playTouchpadLayer,
            controlsId = R.id.playBtnPadClick,
            padId = R.id.playTouchpadMovePad,
        )
    }

    private fun wireMouseLayer() {
        binding.playBtnMouseLeft.onHeldChanged = ::setMouseLeftHeld
        binding.playBtnMouseRight.onHeldChanged = ::setMouseRightHeld
        binding.playScrollStrip.onScroll = ::scrollMouseBy
        binding.playScrollStrip.onMiddleTap = ::pulseMiddleClick
        binding.playMouseMovePad.overPicture = true
        binding.playMouseMovePad.clickWhenTouched = false
        binding.playMouseMovePad.label = activity.getString(R.string.touchpad_pad_move_label)
        binding.playMouseMovePad.hint = activity.getString(R.string.touchpad_pad_move_hint)
        binding.playMouseMovePad.listener = MouseLayerListener()
        installAdaptiveOverlaySplit(
            surfaceRoot = binding.playMouseSurfaceRoot,
            controlsId = R.id.playMouseButtons,
            padId = R.id.playMouseMovePad,
            onModeChanged = ::applyMouseButtonOrientation,
        )
    }

    private fun applyMouseButtonOrientation(upright: Boolean) {
        updateExtendedMouseButtonsLayout(
            binding.playMouseButtons,
            binding.playBtnMouseLeft,
            binding.playScrollStrip,
            binding.playBtnMouseRight,
            upright,
        )
    }

    private fun observeGamepadStores() {
        val arrangements =
            combine(deps.padArrangements.state, padOrientation) { all, orientation ->
                all[PadArrangementKey(skin, orientation)] ?: PadArrangement()
            }.distinctUntilChanged()
        activity.observeWhileStarted(arrangements) { binding.playGamepadLayer.arrangement = it }
        activity.observeWhileStarted(deps.virtualFeedback.state, ::applyVirtualFeedback)
        activity.observeWhileStarted(deps.micMute.state, ::applyMicMuteState)
        activity.observeWhileStarted(activity.capabilityComposer.state, ::applySlotCapabilities)
        activity.observeWhileStarted(deps.hub.bindings, ::applyBindings)
    }

    private fun applyBindings(bindings: Map<String, String>) {
        cachedTouchpadSlotId =
            bindings.entries
                .firstOrNull { it.value == connectionId && it.key != VIRTUAL_SLOT_ID }
                ?.key ?: VIRTUAL_SLOT_ID
    }

    private fun observePointerRefused() {
        activity.observeWhileStarted(deps.pointerRefusedStore.state, ::applyPointerRefused)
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
            if (cap.typeOk(Feature.TOUCHPAD)) GamepadTouchView.TrackpadMode.TOUCH else GamepadTouchView.TrackpadMode.NONE
    }

    private fun applyPointerRefused(refused: Set<Int>) {
        val handle = deps.satellite.get(connectionId)?.handle ?: -1
        binding.playMouseUipiBanner.isVisible = handle > 0 && handle in refused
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

    private fun onTouchpadClickHeld(held: Boolean) {
        touchpadClickHeld = held
        val previous = lastTouchpadState
        if (previous != null) {
            clickTouchpadFrame.finger0Active = previous.finger0Active
            clickTouchpadFrame.finger1Active = previous.finger1Active
            clickTouchpadFrame.finger0TrackingId = previous.finger0TrackingId
            clickTouchpadFrame.finger0X = previous.finger0X
            clickTouchpadFrame.finger0Y = previous.finger0Y
            clickTouchpadFrame.finger1TrackingId = previous.finger1TrackingId
            clickTouchpadFrame.finger1X = previous.finger1X
            clickTouchpadFrame.finger1Y = previous.finger1Y
        } else {
            clickTouchpadFrame.finger0Active = false
            clickTouchpadFrame.finger1Active = false
            clickTouchpadFrame.finger0TrackingId = 0
            clickTouchpadFrame.finger0X = 0
            clickTouchpadFrame.finger0Y = 0
            clickTouchpadFrame.finger1TrackingId = 0
            clickTouchpadFrame.finger1X = 0
            clickTouchpadFrame.finger1Y = 0
        }
        clickTouchpadFrame.buttonPressed = held
        clickTouchpadFrame.eventTimeMs = SystemClock.uptimeMillis()
        reportTouchpad(clickTouchpadFrame)
    }

    private fun reportTouchpad(state: TouchpadState) {
        deps.inputRateStore.recordScreenSample()
        lastTouchpadState = state
        if (deps.hub
                .summary(connectionId)
                ?.live
                ?.isLiveLink() != true
        ) {
            return
        }
        sendSatelliteTouchpad(cachedTouchpadSlotId, state, uiReport)
    }

    private fun setMouseLeftHeld(held: Boolean) {
        mouseLeftHeld = held
        reportMouse(mouseLatch.latestFingersAt(SystemClock.uptimeMillis()))
    }

    private fun setMouseRightHeld(held: Boolean) {
        mouseRightHeld = held
        reportMouse(mouseLatch.latestFingersAt(SystemClock.uptimeMillis()))
    }

    private fun scrollMouseBy(notches: Int) {
        reportMouse(mouseLatch.latestFingersAt(SystemClock.uptimeMillis()), scrollNotches = notches)
    }

    private fun pulseMiddleClick() {
        mouseMiddleHeld = true
        reportMouse(mouseLatch.latestFingersAt(SystemClock.uptimeMillis()))
        binding.root.removeCallbacks(releaseMiddleClickRunnable)
        binding.root.postDelayed(releaseMiddleClickRunnable, MIDDLE_CLICK_PULSE_MS)
    }

    private fun releaseMiddleClick() {
        mouseMiddleHeld = false
        reportMouse(mouseLatch.latestFingersAt(SystemClock.uptimeMillis()))
    }

    private fun reportMouse(
        fingers: TouchpadState,
        scrollNotches: Int = 0,
    ) {
        deps.inputRateStore.recordScreenSample()
        mouseLatch.record(fingers, mouseLeftHeld, mouseRightHeld, mouseMiddleHeld)
        if (deps.hub
                .summary(connectionId)
                ?.live
                ?.isLiveLink() != true
        ) {
            return
        }
        sendSatellitePointer(uiReport, fingers, mouseLeftHeld, mouseRightHeld, mouseMiddleHeld, scrollNotches)
    }

    private fun resendGamepad(resendDue: (Boolean) -> Boolean) {
        lastGamepadState?.let { state ->
            val changed = state != lastResentGamepad
            if (changed) lastResentGamepad = state.copy()
            if (resendDue(changed)) sendSatelliteGamepad(state)
        }
        lastGamepadTrackpad?.let { touch ->
            val changed = touch != lastResentGamepadTrackpad
            if (changed) lastResentGamepadTrackpad = touch.copy()
            if (trackpadResendPacer.resendDue(changed)) sendSatelliteTouchpad(VIRTUAL_SLOT_ID, touch, resendReport)
        }
    }

    private fun resendTouchpad(resendDue: (Boolean) -> Boolean) {
        val state = lastTouchpadState ?: return
        val changed = state != lastResentTouchpad
        if (changed) lastResentTouchpad = state.copy()
        if (resendDue(changed)) sendSatelliteTouchpad(cachedTouchpadSlotId, state, resendReport)
    }

    private fun resendMouse(resendDue: (Boolean) -> Boolean) {
        if (!mouseLatch.hasReported) return
        val changed = mouseLatch.refreshResendSnapshot()
        if (!resendDue(changed)) return
        sendSatellitePointer(
            resendReport,
            mouseLatch.resentFingers,
            mouseLatch.resentLeftHeld,
            mouseLatch.resentRightHeld,
            mouseLatch.resentMiddleHeld,
            scrollNotches = 0,
        )
    }

    private fun applyMicMuteEdge(state: GamepadTouchView.GamepadState) {
        val down = state.buttons and GamepadTouchView.BTN_MIC_MUTE != 0
        val edge = pressEdge(wasDown = micMuteDown, isDown = down)
        micMuteDown = down
        if (edge == PressEdge.DOWN) {
            micMuted = deps.micMute.toggle(VIRTUAL_SLOT_ID)
        }
    }

    private fun sendSatelliteGamepad(state: GamepadTouchView.GamepadState) {
        val wButtons = withMicMute(hidToXusb(state.buttons, state.hatSwitch), micMuted)
        deps.satellite.get(connectionId)?.sendReport(
            VIRTUAL_SLOT_ID,
            wButtons,
            state.leftTrigger,
            state.rightTrigger,
            state.leftX.toInt(),
            state.leftY.toInt(),
            state.rightX.toInt(),
            state.rightY.toInt(),
        )
    }

    private fun sendSatelliteTouchpad(
        slotId: String,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        deps.satellite.get(connectionId)?.sendTouchpad(slotId, buffer.reportOf(state, buttonPressed = state.buttonPressed))
    }

    private fun sendSatellitePointer(
        buffer: TouchpadReportBuffer,
        fingers: TouchpadState,
        left: Boolean,
        right: Boolean,
        middle: Boolean,
        scrollNotches: Int,
    ) {
        val scroll = wheelDeltaFor(scrollNotches).toShort()
        val report =
            buffer.reportOf(fingers, buttonPressed = left, rightPressed = right, middlePressed = middle, scrollDelta = scroll)
        deps.satellite.get(connectionId)?.sendPointer(report)
    }

    private inner class TouchpadLayerListener : TouchpadSurfaceView.Listener {
        override fun onTouchpadStateChanged(state: TouchpadState) {
            state.buttonPressed = touchpadClickHeld
            reportTouchpad(state)
        }
    }

    private inner class MouseLayerListener : TouchpadSurfaceView.Listener {
        override fun onTouchpadStateChanged(state: TouchpadState) = reportMouse(state)
    }

    private companion object {
        const val MIDDLE_CLICK_PULSE_MS = 70L
    }
}
