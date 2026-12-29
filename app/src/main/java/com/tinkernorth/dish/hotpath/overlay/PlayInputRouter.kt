// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.core.input.hidToXusb
import com.tinkernorth.dish.core.input.withMicMute
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_LEFT
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_MIDDLE
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_RIGHT
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_X1
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_X2
import com.tinkernorth.dish.core.net.moonlight.TOUCH_EVENT_DOWN
import com.tinkernorth.dish.core.net.moonlight.TOUCH_EVENT_MOVE
import com.tinkernorth.dish.core.net.moonlight.TOUCH_EVENT_UP
import com.tinkernorth.dish.core.net.moonlight.hidUsageToWin32Vk

// Protocol v7 MSG_POINTER_ABS (0x001B) mandatory non-zero flags (Errata §1.5.A).
const val POINTER_ABS_FLAG_HAS_MOVE = 0x01
const val POINTER_ABS_FLAG_HAS_BUTTONS = 0x02
const val POINTER_ABS_FLAG_HAS_SCROLL = 0x04
const val POINTER_ABS_FLAGS_ALL = POINTER_ABS_FLAG_HAS_MOVE or POINTER_ABS_FLAG_HAS_BUTTONS or POINTER_ABS_FLAG_HAS_SCROLL

// Protocol v7 MSG_POINTER_REL (0x001C) mandatory non-zero flags (Errata §1.5.A).
const val POINTER_REL_FLAG_RAW_GAME = 0x01
const val POINTER_REL_FLAG_HAS_BUTTONS = 0x02

// Shared mouse button bitmask used across Trackpad, Direct Touch, Virtual Mouse, and Action Dock.
const val ROUTER_MOUSE_BTN_LEFT = 0x01
const val ROUTER_MOUSE_BTN_RIGHT = 0x02
const val ROUTER_MOUSE_BTN_MIDDLE = 0x04
const val ROUTER_MOUSE_BTN_X1 = 0x08
const val ROUTER_MOUSE_BTN_X2 = 0x10

const val KEYBOARD_FLAG_DOWN = 0x01
const val KEYBOARD_FLAG_AUTO_REPEAT = 0x02

// Canonical internal touch event codes (aligned with Satellite Protocol v7 types.h:339;
// PlayInputRouter translates to Moonlight LI_TOUCH_EVENT_* when routing to Moonlight).
const val ROUTER_TOUCH_DOWN = 1
const val ROUTER_TOUCH_MOVE = 2
const val ROUTER_TOUCH_UP = 3
const val ROUTER_TOUCH_CANCEL = 4
const val ROUTER_TOUCH_HOVER = 5

// Canonical internal stylus pen event codes & tool/button bits (aligned with Satellite types.h:350;
// PlayInputRouter translates to Moonlight LI_TOUCH_EVENT_* and LI_PEN_BUTTON_* on Moonlight hosts).
const val ROUTER_PEN_DOWN = 1
const val ROUTER_PEN_MOVE = 2
const val ROUTER_PEN_UP = 3
const val ROUTER_PEN_HOVER = 4
const val ROUTER_PEN_LEAVE = 5
const val ROUTER_PEN_CANCEL = 6

const val ROUTER_PEN_TOOL_PEN = 0x01
const val ROUTER_PEN_TOOL_ERASER = 0x02
const val ROUTER_PEN_BTN_TIP = 0x10
const val ROUTER_PEN_BTN_BARREL1 = 0x20
const val ROUTER_PEN_BTN_BARREL2 = 0x40
const val ROUTER_PEN_BTN_INVERTED = 0x80

/**
 * Primitive zero-allocation Satellite transport sink decoupled from JNI (`SlotReportNative`) so
 * [PlayInputRouter] can be verified with `allocatedBytesDuring == 0` on the host JVM (`A-3`).
 */
interface PlaySatelliteSink {
    fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    )

    fun sendPointerRelV7(
        dx: Int,
        dy: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendPointerLegacyFallback(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        eventTimeMs: Long,
    ): Boolean

    fun sendPointerAbsV7(
        normX: Int,
        normY: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendTouchV7(
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean

    fun sendPenV7(
        eventTypeAndTool: Int,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendKeyboardV7(
        hidUsage: Int,
        flags: Int,
        modifiers: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendTextV7(
        seq: Int,
        utf8: ByteArray,
    ): Boolean
}

/**
 * Primitive zero-allocation Moonlight transport sink decoupled from Android / JNI so
 * [PlayInputRouter] routes BOTH Satellite AND Moonlight overlay input cleanly (fixing 100% dropped
 * Moonlight overlay input!).
 */
interface PlayMoonlightSink {
    fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    )

    fun sendMouseMoveRel(
        dx: Int,
        dy: Int,
    )

    fun sendMouseMoveAbs(
        x: Int,
        y: Int,
        refWidth: Int,
        refHeight: Int,
    )

    fun sendMouseButton(
        down: Boolean,
        moonlightButton: Int,
    )

    fun sendMouseScroll(notches120: Int)

    fun sendMouseHScroll(notches120: Int)

    fun sendTouchContact(
        eventType: Int,
        pointerId: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        radius: Float,
    )

    fun sendPen(
        eventType: Int,
        toolAndBtns: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
    )

    fun sendKey(
        down: Boolean,
        win32Vk: Int,
        moonlightModifiers: Int,
    )

    fun sendText(utf8: ByteArray)
}

/**
 * Zero-allocation dual-protocol input router for all 5 Play surface modes (D-106).
 * Strictly accepts primitive parameters (zero `ui/` imports, zero `android.util.Log`).
 */
class PlayInputRouter(
    private val isMoonlight: Boolean,
    private val satellite: PlaySatelliteSink?,
    private val moonlight: PlayMoonlightSink?,
) {
    @Volatile var streamRefWidth: Int = DEFAULT_MOONLIGHT_REF

    @Volatile var streamRefHeight: Int = DEFAULT_MOONLIGHT_REF

    private var lastMoonlightButtons: Int = 0
    private var pointerSeq: Int = 0
    private var keyboardSeq: Int = 0
    private var textSeq: Int = 0

    fun resetButtonEdges() {
        lastMoonlightButtons = 0
    }

    fun sendGamepadHid(
        hidButtons: Int,
        hatSwitch: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        micMuted: Boolean,
    ) {
        val xusb = hidToXusb(hidButtons, hatSwitch)
        if (isMoonlight) {
            moonlight?.sendGamepad(xusb, lt, rt, lx, ly, rx, ry)
            return
        }
        val withMute = withMicMute(xusb, micMuted)
        satellite?.sendGamepad(withMute, lt, rt, lx, ly, rx, ry)
    }

    fun sendPointerRel(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        wheelH: Int,
        rawGame: Boolean,
        eventTimeUs: Long,
    ): Boolean =
        if (isMoonlight) {
            sendMoonlightPointerRel(dx, dy, buttons, wheelV, wheelH)
        } else {
            val sat = satellite
            if (sat == null) {
                false
            } else {
                val flags = POINTER_REL_FLAG_HAS_BUTTONS or if (rawGame) POINTER_REL_FLAG_RAW_GAME else 0
                sat.sendPointerRelV7(dx, dy, buttons, flags, wheelV, wheelH, eventTimeUs) ||
                    sat.sendPointerLegacyFallback(dx, dy, buttons, wheelV, eventTimeUs / US_PER_MS)
            }
        }

    private fun sendMoonlightPointerRel(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        wheelH: Int,
    ): Boolean {
        val ml = moonlight ?: return false
        if (dx != 0 || dy != 0) ml.sendMouseMoveRel(dx, dy)
        syncMoonlightButtons(ml, buttons)
        if (wheelV != 0) ml.sendMouseScroll(wheelV)
        if (wheelH != 0) ml.sendMouseHScroll(wheelH)
        return true
    }

    fun sendPointerAbs(
        normX: Int,
        normY: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean {
        val clampedX = normX.coerceIn(0, MAX_NORM)
        val clampedY = normY.coerceIn(0, MAX_NORM)
        if (isMoonlight) {
            val ml = moonlight ?: return false
            val refW = streamRefWidth.coerceAtLeast(1)
            val refH = streamRefHeight.coerceAtLeast(1)
            if ((flags and POINTER_ABS_FLAG_HAS_MOVE) != 0) {
                val mx = ((clampedX.toLong() * refW) / MAX_NORM).toInt().coerceIn(0, refW)
                val my = ((clampedY.toLong() * refH) / MAX_NORM).toInt().coerceIn(0, refH)
                ml.sendMouseMoveAbs(mx, my, refW, refH)
            }
            if ((flags and POINTER_ABS_FLAG_HAS_BUTTONS) != 0) {
                syncMoonlightButtons(ml, buttons)
            }
            if ((flags and POINTER_ABS_FLAG_HAS_SCROLL) != 0) {
                if (wheelV != 0) ml.sendMouseScroll(wheelV)
                if (wheelH != 0) ml.sendMouseHScroll(wheelH)
            }
            return true
        }
        val sat = satellite ?: return false
        // Always guarantee non-zero wire flags per Errata §1.5.A (fixes W-2).
        val effectiveFlags = if (flags == 0) POINTER_ABS_FLAGS_ALL else flags
        val seq = ++pointerSeq and 0xFFFF
        return sat.sendPointerAbsV7(clampedX, clampedY, buttons, effectiveFlags, wheelV, wheelH, seq, eventTimeUs)
    }

    fun sendNativeTouch(
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean {
        if (count <= 0) return false
        if (!isMoonlight) {
            return satellite?.sendTouchV7(flags, count, packedContacts) == true
        }
        val ml = moonlight ?: return false
        val clampedCount = count.coerceAtMost(packedContacts.size / PACKED_CONTACT_INTS)
        var i = 0
        while (i < clampedCount) {
            val base = i * PACKED_CONTACT_INTS
            val pointerId = packedContacts[base]
            val canonicalEvent = packedContacts[base + 1] and 0xFF
            val mlEventType = translateTouchEventForMoonlight(canonicalEvent)
            val xy = packedContacts[base + 2]
            val pr = packedContacts[base + 3]
            val nx = (xy and 0xFFFF).toFloat() / MAX_NORM_F
            val ny = ((xy ushr 16) and 0xFFFF).toFloat() / MAX_NORM_F
            val pressure = (pr and 0xFFFF).toFloat() / MAX_NORM_F
            val radius = ((pr ushr 16) and 0xFFFF).toFloat()
            ml.sendTouchContact(mlEventType, pointerId, nx, ny, pressure, radius)
            i += 1
        }
        return true
    }

    fun sendPen(
        eventTypeAndTool: Int,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean {
        val cx = normX.coerceIn(0, MAX_NORM)
        val cy = normY.coerceIn(0, MAX_NORM)
        val cp = pressure.coerceIn(0, MAX_NORM)
        if (!isMoonlight) {
            return satellite?.sendPenV7(eventTypeAndTool, cx, cy, cp, tiltXDeg, tiltYDeg, rotationDeg, eventTimeUs) == true
        }
        val ml = moonlight ?: return false
        val canonicalEvent = eventTypeAndTool and 0xFF
        val canonicalToolAndBtns = (eventTypeAndTool ushr 8) and 0xFF
        ml.sendPen(
            eventType = translatePenEventForMoonlight(canonicalEvent),
            toolAndBtns = translatePenToolAndBtnsForMoonlight(canonicalToolAndBtns),
            normX = cx.toFloat() / MAX_NORM_F,
            normY = cy.toFloat() / MAX_NORM_F,
            pressure = cp.toFloat() / MAX_NORM_F,
            tiltXDeg = tiltXDeg,
            tiltYDeg = tiltYDeg,
            rotationDeg = rotationDeg,
        )
        return true
    }

    fun sendKey(
        down: Boolean,
        hidUsage: Int,
        satModifiers: Int,
        mlModifiers: Int,
        repeat: Boolean,
        eventTimeUs: Long,
    ): Boolean {
        if (hidUsage == 0) return false
        return if (isMoonlight) {
            val ml = moonlight
            val vk = hidUsageToWin32Vk(hidUsage)
            if (ml != null && vk != 0) {
                ml.sendKey(down, vk, mlModifiers)
                true
            } else {
                false
            }
        } else {
            val sat = satellite
            if (sat == null) {
                false
            } else {
                val flags = (if (down) KEYBOARD_FLAG_DOWN else 0) or (if (repeat) KEYBOARD_FLAG_AUTO_REPEAT else 0)
                val seq = ++keyboardSeq and 0xFFFF
                sat.sendKeyboardV7(hidUsage, flags, satModifiers, seq, eventTimeUs)
            }
        }
    }

    fun sendText(utf8: ByteArray): Boolean {
        if (utf8.isEmpty()) return false
        return if (isMoonlight) {
            val ml = moonlight
            if (ml != null) {
                ml.sendText(utf8)
                true
            } else {
                false
            }
        } else {
            val sat = satellite
            if (sat == null) {
                false
            } else {
                val seq = ++textSeq and 0xFFFF
                sat.sendTextV7(seq, utf8)
            }
        }
    }

    private fun syncMoonlightButtons(
        ml: PlayMoonlightSink,
        next: Int,
    ) {
        val prev = lastMoonlightButtons
        if (prev == next) return
        lastMoonlightButtons = next
        emitMoonlightEdge(ml, prev, next, ROUTER_MOUSE_BTN_LEFT, MOUSE_BUTTON_LEFT)
        emitMoonlightEdge(ml, prev, next, ROUTER_MOUSE_BTN_RIGHT, MOUSE_BUTTON_RIGHT)
        emitMoonlightEdge(ml, prev, next, ROUTER_MOUSE_BTN_MIDDLE, MOUSE_BUTTON_MIDDLE)
        emitMoonlightEdge(ml, prev, next, ROUTER_MOUSE_BTN_X1, MOUSE_BUTTON_X1)
        emitMoonlightEdge(ml, prev, next, ROUTER_MOUSE_BTN_X2, MOUSE_BUTTON_X2)
    }

    private fun emitMoonlightEdge(
        ml: PlayMoonlightSink,
        prev: Int,
        next: Int,
        maskBit: Int,
        mlButton: Int,
    ) {
        val wasDown = (prev and maskBit) != 0
        val isDown = (next and maskBit) != 0
        if (wasDown != isDown) ml.sendMouseButton(isDown, mlButton)
    }

    private fun translateTouchEventForMoonlight(canonicalEvent: Int): Int =
        when (canonicalEvent) {
            ROUTER_TOUCH_DOWN -> TOUCH_EVENT_DOWN
            ROUTER_TOUCH_MOVE -> TOUCH_EVENT_MOVE
            ROUTER_TOUCH_UP -> TOUCH_EVENT_UP
            ROUTER_TOUCH_CANCEL -> ML_TOUCH_EVENT_CANCEL
            ROUTER_TOUCH_HOVER -> ML_TOUCH_EVENT_HOVER
            else -> ML_TOUCH_EVENT_CANCEL
        }

    private fun translatePenEventForMoonlight(canonicalEvent: Int): Int =
        when (canonicalEvent) {
            ROUTER_PEN_DOWN -> TOUCH_EVENT_DOWN
            ROUTER_PEN_MOVE -> TOUCH_EVENT_MOVE
            ROUTER_PEN_UP -> TOUCH_EVENT_UP
            ROUTER_PEN_HOVER -> ML_TOUCH_EVENT_HOVER
            ROUTER_PEN_LEAVE -> ML_TOUCH_EVENT_HOVER_LEAVE
            else -> ML_TOUCH_EVENT_CANCEL
        }

    private fun translatePenToolAndBtnsForMoonlight(canonicalToolAndBtns: Int): Int {
        val tool = canonicalToolAndBtns and 0x0F
        var mlBtnsShifted = 0
        if ((canonicalToolAndBtns and ROUTER_PEN_BTN_BARREL1) != 0) mlBtnsShifted = mlBtnsShifted or ML_PEN_BTN_PRIMARY_SHIFTED
        if ((canonicalToolAndBtns and ROUTER_PEN_BTN_BARREL2) != 0) mlBtnsShifted = mlBtnsShifted or ML_PEN_BTN_SECONDARY_SHIFTED
        return tool or mlBtnsShifted
    }

    private companion object {
        const val DEFAULT_MOONLIGHT_REF = 32_767
        const val MAX_NORM = 65_535
        const val MAX_NORM_F = 65_535f
        const val US_PER_MS = 1_000L
        const val PACKED_CONTACT_INTS = 4
        const val ML_TOUCH_EVENT_HOVER = 0x00
        const val ML_TOUCH_EVENT_CANCEL = 0x04
        const val ML_TOUCH_EVENT_HOVER_LEAVE = 0x07
        const val ML_PEN_BTN_PRIMARY_SHIFTED = 0x10
        const val ML_PEN_BTN_SECONDARY_SHIFTED = 0x20
    }
}
