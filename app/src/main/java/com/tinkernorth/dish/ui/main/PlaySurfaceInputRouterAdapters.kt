// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.core.jni.PlayPointerKeyboardNativeGateway
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.overlay.PlayMoonlightSink
import com.tinkernorth.dish.hotpath.overlay.PlaySatelliteSink
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_MIDDLE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_RIGHT
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.HardwareCursorState
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.readCursorInto

/** Production [PlaySessionHandleSource] backed by [SatelliteConnectionManager] and [ScreenController]. */
internal class LivePlaySessionHandleSource(
    private val satellite: SatelliteConnectionManager,
    private val screenController: ScreenController,
) : PlaySessionHandleSource {
    override fun sessionHandle(connectionId: String): Int = satellite.get(connectionId)?.handle ?: -1

    override fun screenEpoch(connectionId: String): Long =
        screenController.screens
            .screenOf(connectionId)
            ?.state
            ?.epoch ?: 0L

    override fun readCursorInto(
        connectionId: String,
        into: HardwareCursorState,
        rgbaScratch: ByteArray,
    ): Boolean = screenController.readCursorInto(connectionId, into, rgbaScratch)
}

/**
 * Production Satellite sink forwarding zero-allocation primitive frames from `PlayInputRouter`
 * into [PlayPointerKeyboardNativeGateway] / `SatelliteConnectionManager`, with clean v5/v6 fallback.
 */
internal class SatellitePlayInputSink(
    private val connectionId: String,
    private val satellite: SatelliteConnectionManager,
    private val nativeGateway: PlayPointerKeyboardNativeGateway,
) : PlaySatelliteSink {
    private var legacyCursorX: Int = 0
    private var legacyCursorY: Int = 0

    override fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        satellite.get(connectionId)?.sendReport(VIRTUAL_SLOT_ID, wButtons, lt, rt, lx, ly, rx, ry)
    }

    override fun sendPointerRelV7(
        dx: Int,
        dy: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendPointerRel(handle, dx, dy, buttons, flags, wheelV, wheelH, eventTimeUs)
    }

    override fun sendPointerLegacyFallback(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        eventTimeMs: Long,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        legacyCursorX = (legacyCursorX + dx * LEGACY_DELTA_SCALE).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        legacyCursorY = (legacyCursorY + dy * LEGACY_DELTA_SCALE).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        var flagsAndButtons = LEGACY_F0_ACTIVE
        if ((buttons and ROUTER_MOUSE_BTN_LEFT) != 0) flagsAndButtons = flagsAndButtons or LEGACY_BTN_LEFT
        if ((buttons and ROUTER_MOUSE_BTN_RIGHT) != 0) flagsAndButtons = flagsAndButtons or LEGACY_BTN_RIGHT
        if ((buttons and ROUTER_MOUSE_BTN_MIDDLE) != 0) flagsAndButtons = flagsAndButtons or LEGACY_BTN_MIDDLE
        return nativeGateway.sendPointerLegacy(
            handle = handle,
            flagsAndButtons = flagsAndButtons,
            trackingIds = 1,
            finger0X = legacyCursorX.toShort(),
            finger0Y = legacyCursorY.toShort(),
            finger1X = 0,
            finger1Y = 0,
            eventTimeMs = eventTimeMs,
            scrollDelta = wheelV.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort(),
        )
    }

    override fun sendPointerAbsV7(
        normX: Int,
        normY: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendPointerAbs(handle, normX, normY, buttons, flags, wheelV, wheelH, seq, eventTimeUs)
    }

    override fun sendTouchV7(
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendTouch(handle, flags, count, packedContacts)
    }

    override fun sendPenV7(
        eventTypeAndTool: Int,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendPen(
            handle = handle,
            eventTypeAndTool = eventTypeAndTool,
            normX = normX,
            normY = normY,
            pressure = pressure,
            tiltXDeg = tiltXDeg,
            tiltYDeg = tiltYDeg,
            rotationDeg = rotationDeg,
            eventTimeUs = eventTimeUs,
        )
    }

    override fun sendKeyboardV7(
        hidUsage: Int,
        flags: Int,
        modifiers: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendKeyboard(handle, hidUsage, flags, modifiers, seq, eventTimeUs)
    }

    override fun sendTextV7(
        seq: Int,
        utf8: ByteArray,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
        return nativeGateway.sendText(handle, seq, utf8)
    }

    private companion object {
        const val LEGACY_DELTA_SCALE = 32
        const val LEGACY_F0_ACTIVE = 0x01
        const val LEGACY_BTN_LEFT = 0x04
        const val LEGACY_BTN_RIGHT = 0x08
        const val LEGACY_BTN_MIDDLE = 0x10
    }
}

/**
 * Production Moonlight sink forwarding zero-allocation primitive frames from `PlayInputRouter`
 * into `MoonlightConnection`, including on-demand virtual controller acquisition (`acquirePad`).
 */
internal class MoonlightPlayInputSink(
    private val connectionId: String,
    private val moonlight: MoonlightConnectionManager,
) : PlayMoonlightSink {
    fun ensureVirtualPadAcquired() {
        val conn = moonlight.get(connectionId) ?: return
        if (conn.padFor(VIRTUAL_SLOT_ID) == null) {
            val acquired =
                conn.acquirePad(
                    VIRTUAL_SLOT_ID,
                    emulatedType = 0,
                    capabilities = 0,
                    supportedButtons = DEFAULT_SUPPORTED_BUTTONS,
                )
            if (acquired != null) Unit
        }
    }

    override fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        val conn = moonlight.get(connectionId) ?: return
        val pad =
            conn.padFor(VIRTUAL_SLOT_ID)
                ?: conn.acquirePad(VIRTUAL_SLOT_ID, emulatedType = 0, capabilities = 0, supportedButtons = DEFAULT_SUPPORTED_BUTTONS)
                ?: return
        conn.sendControllerState(
            controllerNumber = pad.number,
            buttons = wButtons,
            leftTrigger = lt,
            rightTrigger = rt,
            leftX = lx,
            leftY = ly,
            rightX = rx,
            rightY = ry,
        )
    }

    override fun sendMouseMoveRel(
        dx: Int,
        dy: Int,
    ) {
        moonlight.get(connectionId)?.sendMouseMoveRel(dx, dy)
    }

    override fun sendMouseMoveAbs(
        x: Int,
        y: Int,
        refWidth: Int,
        refHeight: Int,
    ) {
        moonlight.get(connectionId)?.sendMouseMoveAbs(x, y, refWidth, refHeight)
    }

    override fun sendMouseButton(
        down: Boolean,
        moonlightButton: Int,
    ) {
        moonlight.get(connectionId)?.sendMouseButton(down, moonlightButton)
    }

    override fun sendMouseScroll(notches120: Int) {
        moonlight.get(connectionId)?.sendMouseScroll(notches120)
    }

    override fun sendMouseHScroll(notches120: Int) {
        moonlight.get(connectionId)?.sendMouseHScroll(notches120)
    }

    override fun sendTouchContact(
        eventType: Int,
        pointerId: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        radius: Float,
    ) {
        moonlight.get(connectionId)?.sendTouchEvent(
            eventType = eventType,
            pointerId = pointerId,
            x = normX,
            y = normY,
            pressureOrDistance = pressure,
        )
    }

    override fun sendPen(
        eventType: Int,
        toolAndBtns: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
    ) {
        moonlight.get(connectionId)?.sendPenEvent(
            eventType = eventType,
            toolType = toolAndBtns and 0x0F,
            penButtons = (toolAndBtns ushr 4) and 0x0F,
            x = normX,
            y = normY,
            pressureOrDistance = pressure,
        )
    }

    override fun sendKey(
        down: Boolean,
        win32Vk: Int,
        moonlightModifiers: Int,
    ) {
        moonlight.get(connectionId)?.sendKeyEvent(down, win32Vk, moonlightModifiers)
    }

    override fun sendText(utf8: ByteArray) {
        moonlight.get(connectionId)?.sendUtf8Text(utf8.decodeToString())
    }

    private companion object {
        const val DEFAULT_SUPPORTED_BUTTONS = 0xFFFF
    }
}
