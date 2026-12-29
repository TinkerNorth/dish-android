// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.input.hidToXusb
import com.tinkernorth.dish.core.input.withMicMute
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.BTN_TOUCHPAD
import com.tinkernorth.dish.hotpath.overlay.ResendPacer
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.TelemetrySink
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.ui.common.GamepadTouchView
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns [GamepadOverlayActivity]'s report routing, edge-burst resend tracking, mic-mute toggle
 * edge detection, and virtual battery/motion telemetry forwarding.
 */
internal class GamepadOverlayReportSender(
    private val connectionIdProvider: () -> String,
    private val hub: ConnectionCoordinator,
    private val btRegistry: BluetoothGamepadRegistry,
    private val satellite: SatelliteConnectionManager,
    private val moonlight: MoonlightConnectionManager,
    private val micMute: MicMuteStore,
    private val inputRateStore: InputRateStore,
    private val virtualMotionCounter: AtomicLong,
    private val resendDueFn: (Boolean) -> Boolean,
) {
    @Volatile private var lastReportedState: GamepadTouchView.GamepadState? = null

    @Volatile private var lastReportedTrackpad: TouchpadState? = null

    @Volatile private var micMuted = false

    private var micMuteDown = false
    private val uiTrackpadReport = TouchpadReportBuffer()
    private val resendTrackpadReport = TouchpadReportBuffer()
    private var lastResentSnapshot: GamepadTouchView.GamepadState? = null
    private var lastResentTrackpadSnapshot: TouchpadState? = null
    private val trackpadResendPacer = ResendPacer()

    fun syncMicMuted(muted: Boolean?): Boolean {
        val isMuted = muted ?: MicMuteStore.DEFAULT_MUTED
        micMuted = isMuted
        return isMuted
    }

    fun resendOneIfReady() {
        val connectionId = connectionIdProvider()
        val summary = hub.summary(connectionId) ?: return
        if (summary.kind != ConnectionKind.SATELLITE || !summary.live.isLiveLink()) return
        lastReportedState?.let { state ->
            val changed = state != lastResentSnapshot
            if (changed) lastResentSnapshot = state.copy()
            if (resendDueFn(changed)) sendSatelliteReport(connectionId, state)
        }
        lastReportedTrackpad?.let { touch ->
            val changed = touch != lastResentTrackpadSnapshot
            if (changed) lastResentTrackpadSnapshot = touch.copy()
            if (trackpadResendPacer.resendDue(changed)) sendSatelliteTrackpadReport(connectionId, touch, resendTrackpadReport)
        }
    }

    fun onGamepadStateChanged(state: GamepadTouchView.GamepadState) {
        inputRateStore.recordScreenSample()
        applyMicMuteEdge(state)
        lastReportedState = state
        val connectionId = connectionIdProvider()
        val summary = hub.summary(connectionId) ?: return
        if (!summary.live.isLiveLink()) return
        when (summary.kind) {
            ConnectionKind.BLUETOOTH -> sendBluetoothReport(connectionId, state)
            ConnectionKind.SATELLITE -> sendSatelliteReport(connectionId, state)
            ConnectionKind.MOONLIGHT -> sendMoonlightReport(connectionId, state)
        }
    }

    fun onTrackpadStateChanged(state: TouchpadState) {
        inputRateStore.recordScreenSample()
        lastReportedTrackpad = state
        val connectionId = connectionIdProvider()
        when (pointerRouteFor(hub.summary(connectionId))) {
            PointerRoute.SATELLITE -> sendSatelliteTrackpadReport(connectionId, state, uiTrackpadReport)
            PointerRoute.MOONLIGHT -> moonlight.get(connectionId)?.let { sendTrackpadReport(it, state, uiTrackpadReport) }
            PointerRoute.NONE -> Unit
        }
    }

    fun sendBattery(
        level: Int,
        status: Int,
    ) {
        telemetrySink()?.sendBattery(VIRTUAL_SLOT_ID, level, status)
    }

    fun forwardVirtualMotion(
        gyroX: Short,
        gyroY: Short,
        gyroZ: Short,
        accelX: Short,
        accelY: Short,
        accelZ: Short,
        deltaUs: Int,
    ) {
        virtualMotionCounter.incrementAndGet()
        telemetrySink()?.sendMotion(VIRTUAL_SLOT_ID, gyroX, gyroY, gyroZ, accelX, accelY, accelZ, deltaUs)
    }

    private fun sendBluetoothReport(
        connectionId: String,
        state: GamepadTouchView.GamepadState,
    ) {
        btRegistry.dispatchHidReport(
            connectionId,
            state.buttons,
            state.hatSwitch,
            state.leftX,
            state.leftY,
            state.rightX,
            state.rightY,
            state.leftTrigger,
            state.rightTrigger,
        )
    }

    private fun sendMoonlightReport(
        connectionId: String,
        state: GamepadTouchView.GamepadState,
    ) {
        var buttons = hidToXusb(state.buttons, state.hatSwitch)
        if (state.buttons and GamepadTouchView.BTN_TOUCHPAD_CLICK != 0) {
            buttons = buttons or BTN_TOUCHPAD
        }
        val conn = moonlight.get(connectionId) ?: return
        val pad = conn.padFor(VIRTUAL_SLOT_ID) ?: return
        conn.sendControllerState(
            controllerNumber = pad.number,
            buttons = buttons,
            leftTrigger = state.leftTrigger,
            rightTrigger = state.rightTrigger,
            leftX = state.leftX.toInt(),
            leftY = state.leftY.toInt(),
            rightX = state.rightX.toInt(),
            rightY = state.rightY.toInt(),
        )
    }

    private fun sendSatelliteTrackpadReport(
        connectionId: String,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        satellite.get(connectionId)?.let { sendTrackpadReport(it, state, buffer) }
    }

    private fun telemetrySink(): TelemetrySink? {
        val connectionId = connectionIdProvider()
        return satellite.get(connectionId) ?: moonlight.get(connectionId)
    }

    private fun sendTrackpadReport(
        sink: TelemetrySink,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        sink.sendTouchpad(VIRTUAL_SLOT_ID, buffer.reportOf(state, buttonPressed = state.buttonPressed))
    }

    private fun applyMicMuteEdge(state: GamepadTouchView.GamepadState) {
        val down = state.buttons and GamepadTouchView.BTN_MIC_MUTE != 0
        val edge = pressEdge(wasDown = micMuteDown, isDown = down)
        micMuteDown = down
        if (edge != PressEdge.DOWN) return
        micMuted = micMute.toggle(VIRTUAL_SLOT_ID)
    }

    private fun sendSatelliteReport(
        connectionId: String,
        state: GamepadTouchView.GamepadState,
    ) {
        val wButtons = withMicMute(hidToXusb(state.buttons, state.hatSwitch), micMuted)
        satellite.get(connectionId)?.sendReport(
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
}
