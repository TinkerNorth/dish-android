// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.SessionMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Desktop Mode touch pointer style on phones and tablets (D-99). */
enum class DesktopTouchStyle {
    /** Relative trackpad: 1-finger move/tap, 2-finger right-click/scroll, 3-finger OSK, pinch zoom. */
    TRACKPAD,

    /** Direct touch: finger lands directly at normalized screen coordinates (default on tablets). */
    DIRECT_TOUCH,
}

fun defaultDesktopTouchStyle(isTablet: Boolean): DesktopTouchStyle =
    if (isTablet) DesktopTouchStyle.DIRECT_TOUCH else DesktopTouchStyle.TRACKPAD

/** Outbound virtual-mouse frame reused across samples by [PlayVirtualMouseController] (0-alloc). */
class VirtualMouseFrame(
    var normX: Int = 0,
    var normY: Int = 0,
    var deltaX: Int = 0,
    var deltaY: Int = 0,
    var buttonsMask: Int = 0,
    var scrollV: Int = 0,
    var scrollH: Int = 0,
    var toggleOsk: Boolean = false,
) {
    internal fun set(
        normX: Int,
        normY: Int,
        deltaX: Int,
        deltaY: Int,
        buttonsMask: Int,
        scrollV: Int,
        scrollH: Int,
        toggleOsk: Boolean = false,
    ): VirtualMouseFrame {
        this.normX = normX
        this.normY = normY
        this.deltaX = deltaX
        this.deltaY = deltaY
        this.buttonsMask = buttonsMask
        this.scrollV = scrollV
        this.scrollH = scrollH
        this.toggleOsk = toggleOsk
        return this
    }
}

const val VMOUSE_BTN_LEFT = 0x01
const val VMOUSE_BTN_RIGHT = 0x02
const val VMOUSE_BTN_MIDDLE = 0x04
const val VMOUSE_BTN_X1 = 0x08
const val VMOUSE_BTN_X2 = 0x10

// Key codes mirror android.view.KeyEvent constants as plain Ints so `composer` stays Android-View-free.
const val VMOUSE_KEY_A = 96
const val VMOUSE_KEY_B = 97
const val VMOUSE_KEY_X = 99
const val VMOUSE_KEY_Y = 100
const val VMOUSE_KEY_L1 = 102
const val VMOUSE_KEY_R1 = 103
const val VMOUSE_KEY_L2 = 104
const val VMOUSE_KEY_R2 = 105

/**
 * Pure Desktop Mode Controller Virtual Mouse (D-99) for Android TV / NVIDIA Shield and Android
 * gaming handhelds:
 * - Right stick moves cursor with deadzone + quadratic acceleration.
 * - Left stick scrolls vertically and horizontally (120 units per wheel notch).
 * - `A` / `R2` = Left click, `B` / `L2` = Right click, `X` = Middle click / drag, `Y` = OSK,
 *   `LB` / `RB` = Back / Forward (`X1` / `X2`).
 */
class PlayVirtualMouseController {
    private var cursorX = MAX_NORM / 2f
    private var cursorY = MAX_NORM / 2f
    private var buttonsMask = 0
    private var lastYDown = false
    private var mode: SessionMode = SessionMode.GAME
    private val frameScratch = VirtualMouseFrame()

    val sessionMode: SessionMode get() = mode
    val normX: Int get() = cursorX.roundToInt().coerceIn(0, MAX_NORM)
    val normY: Int get() = cursorY.roundToInt().coerceIn(0, MAX_NORM)
    val activeButtons: Int get() = buttonsMask

    fun setSessionMode(next: SessionMode) {
        mode = next
        if (next == SessionMode.GAME) {
            buttonsMask = 0
            lastYDown = false
        }
    }

    /**
     * Feeds a lock-free C++ `SlotTable` `DesktopPadSnapshot` (covering BOTH USB-Direct AND
     * Framework controllers uniformly!) into the virtual mouse with zero heap allocations.
     */
    fun onNativeDesktopSnapshot(
        wButtons: Int,
        bLT: Int,
        bRT: Int,
        sLX: Int,
        sLY: Int,
        sRX: Int,
        sRY: Int,
        dtMs: Long = 16L,
    ): VirtualMouseFrame? {
        if (mode != SessionMode.DESKTOP) return null
        val yDown = (wButtons and XUSB_Y) != 0
        val toggleOsk = yDown && !lastYDown
        lastYDown = yDown
        val nextButtons = desktopButtonMask(wButtons, bLT, bRT)
        val buttonsChanged = nextButtons != buttonsMask
        buttonsMask = nextButtons

        val scale = (dtMs.coerceIn(1L, 50L) / 16.0f)
        val dx = curveAxis(sRX / AXIS_DIVISOR) * CURSOR_SPEED_PER_FRAME * scale
        val dy = curveAxis(-sRY / AXIS_DIVISOR) * CURSOR_SPEED_PER_FRAME * scale
        val scrollV = (curveAxis(sLY / AXIS_DIVISOR) * SCROLL_NOTCH_UNITS * scale).roundToInt()
        val scrollH = (curveAxis(sLX / AXIS_DIVISOR) * SCROLL_NOTCH_UNITS * scale).roundToInt()
        val relDx = (dx * REL_DELTA_SCALE).roundToInt()
        val relDy = (dy * REL_DELTA_SCALE).roundToInt()
        val hasMotion = relDx != 0 || relDy != 0 || scrollV != 0 || scrollH != 0
        if (!buttonsChanged && !hasMotion && !toggleOsk) return null
        cursorX = (cursorX + dx).coerceIn(0f, MAX_NORM.toFloat())
        cursorY = (cursorY + dy).coerceIn(0f, MAX_NORM.toFloat())
        return frameScratch.set(normX, normY, relDx, relDy, buttonsMask, scrollV, scrollH, toggleOsk)
    }

    private fun desktopButtonMask(
        wButtons: Int,
        bLT: Int,
        bRT: Int,
    ): Int {
        var mask = 0
        if ((wButtons and XUSB_A) != 0 || bRT > TRIGGER_CLICK_THRESHOLD) mask = mask or VMOUSE_BTN_LEFT
        if ((wButtons and XUSB_B) != 0 || bLT > TRIGGER_CLICK_THRESHOLD) mask = mask or VMOUSE_BTN_RIGHT
        if ((wButtons and XUSB_X) != 0) mask = mask or VMOUSE_BTN_MIDDLE
        if ((wButtons and XUSB_LB) != 0) mask = mask or VMOUSE_BTN_X1
        if ((wButtons and XUSB_RB) != 0) mask = mask or VMOUSE_BTN_X2
        return mask
    }

    fun toggleSessionMode(): SessionMode {
        val next = if (mode == SessionMode.GAME) SessionMode.DESKTOP else SessionMode.GAME
        setSessionMode(next)
        return next
    }

    /** Handles a gamepad button edge while in Desktop Mode. Returns null if not consumed. */
    fun onGamepadKey(
        keyCode: Int,
        isDown: Boolean,
    ): VirtualMouseFrame? {
        if (mode != SessionMode.DESKTOP) return null
        if (keyCode == VMOUSE_KEY_Y) {
            return frameScratch.set(normX, normY, 0, 0, buttonsMask, 0, 0, toggleOsk = isDown)
        }
        val bit = buttonBitFor(keyCode) ?: return null
        buttonsMask = if (isDown) buttonsMask or bit else buttonsMask and bit.inv()
        return frameScratch.set(normX, normY, 0, 0, buttonsMask, 0, 0)
    }

    /** Advances cursor and scroll from normalized sticks `[-1f, 1f]` over `dtMs`. */
    fun onStickSample(
        rightX: Float,
        rightY: Float,
        leftX: Float,
        leftY: Float,
        dtMs: Long = 16L,
    ): VirtualMouseFrame? {
        if (mode != SessionMode.DESKTOP) return null
        val scale = (dtMs.coerceIn(1L, 50L) / 16.0f)
        val dx = curveAxis(rightX) * CURSOR_SPEED_PER_FRAME * scale
        val dy = curveAxis(rightY) * CURSOR_SPEED_PER_FRAME * scale
        val scrollV = (-curveAxis(leftY) * SCROLL_NOTCH_UNITS * scale).roundToInt()
        val scrollH = (curveAxis(leftX) * SCROLL_NOTCH_UNITS * scale).roundToInt()
        val relDx = (dx * REL_DELTA_SCALE).roundToInt()
        val relDy = (dy * REL_DELTA_SCALE).roundToInt()
        val hasMove = relDx != 0 || relDy != 0
        val hasScroll = scrollV != 0 || scrollH != 0
        if (!hasMove && !hasScroll) return null
        cursorX = (cursorX + dx).coerceIn(0f, MAX_NORM.toFloat())
        cursorY = (cursorY + dy).coerceIn(0f, MAX_NORM.toFloat())
        return frameScratch.set(normX, normY, relDx, relDy, buttonsMask, scrollV, scrollH)
    }

    private fun buttonBitFor(keyCode: Int): Int? =
        when (keyCode) {
            VMOUSE_KEY_A, VMOUSE_KEY_R2 -> VMOUSE_BTN_LEFT
            VMOUSE_KEY_B, VMOUSE_KEY_L2 -> VMOUSE_BTN_RIGHT
            VMOUSE_KEY_X -> VMOUSE_BTN_MIDDLE
            VMOUSE_KEY_L1 -> VMOUSE_BTN_X1
            VMOUSE_KEY_R1 -> VMOUSE_BTN_X2
            else -> null
        }

    private fun curveAxis(raw: Float): Float {
        val mag = abs(raw)
        if (mag < STICK_DEADZONE) return 0f
        val normalized = ((mag - STICK_DEADZONE) / (1f - STICK_DEADZONE)).coerceIn(0f, 1f)
        return sign(raw) * normalized * normalized
    }

    private companion object {
        const val MAX_NORM = 65_535
        const val STICK_DEADZONE = 0.15f
        const val CURSOR_SPEED_PER_FRAME = 1_100f
        const val REL_DELTA_SCALE = 0.025f
        const val SCROLL_NOTCH_UNITS = 120f
        const val AXIS_DIVISOR = 32_767f
        const val TRIGGER_CLICK_THRESHOLD = 96
        const val XUSB_LB = 0x0100
        const val XUSB_RB = 0x0200
        const val XUSB_A = 0x1000
        const val XUSB_B = 0x2000
        const val XUSB_X = 0x4000
        const val XUSB_Y = 0x8000
    }
}
