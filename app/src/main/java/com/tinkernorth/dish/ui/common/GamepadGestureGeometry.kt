// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal data class StickAxes(
    val dx: Float,
    val dy: Float,
    val axisX: Short,
    val axisY: Short,
)

// Mutable scratch populated on every ACTION_MOVE so stick tracking allocates nothing per event.
internal class StickAxesScratch {
    var dx: Float = 0f
    var dy: Float = 0f
    var axisX: Short = 0
    var axisY: Short = 0
}

internal fun writeStickAxes(
    rawDx: Float,
    rawDy: Float,
    out: StickAxesScratch,
) {
    val d = hypot(rawDx, rawDy).coerceAtMost(1f)
    val angle = atan2(rawDy, rawDx)
    val dx = d * cos(angle)
    val dy = d * sin(angle)
    val max = Short.MAX_VALUE.toFloat()
    out.dx = dx
    out.dy = dy
    out.axisX = (dx * max).toInt().toShort()
    out.axisY = (-dy * max).toInt().toShort()
}

internal fun writeStickAxesAt(
    x: Float,
    y: Float,
    stick: Circle,
    out: StickAxesScratch,
) {
    val fromCentreX = (x - stick.cx) / stick.radius
    val fromCentreY = (y - stick.cy) / stick.radius
    writeStickAxes(fromCentreX, fromCentreY, out)
}

internal fun computeStickAxes(
    rawDx: Float,
    rawDy: Float,
): StickAxes {
    val scratch = StickAxesScratch()
    writeStickAxes(rawDx, rawDy, scratch)
    return StickAxes(
        dx = scratch.dx,
        dy = scratch.dy,
        axisX = scratch.axisX,
        axisY = scratch.axisY,
    )
}

// A finger at (x, y) on [stick], as the stick's own deflection.
internal fun stickAxesAt(
    x: Float,
    y: Float,
    stick: Circle,
): StickAxes {
    val fromCentreX = (x - stick.cx) / stick.radius
    val fromCentreY = (y - stick.cy) / stick.radius
    return computeStickAxes(fromCentreX, fromCentreY)
}

// Analog trigger rail value for a finger at [y]: the top TRIGGER_FULL_ZONE_FRACTION
// of the rail is full pull (and a plain tap target); below it the value ramps from
// 0 at the rail's bottom edge to TRIGGER_MAX at the zone boundary, so the fill
// under the finger reads as "this far in". Clamped, so a drag past either edge
// pins to that edge's value.
internal fun triggerRailValue(
    y: Float,
    top: Float,
    bottom: Float,
    analog: Boolean,
): Int {
    if (!analog) return TRIGGER_MAX
    if (bottom <= top) return TRIGGER_MAX
    val clamped = y.coerceIn(top, bottom)
    val boundary = top + (bottom - top) * TRIGGER_FULL_ZONE_FRACTION
    if (clamped <= boundary) return TRIGGER_MAX
    val ramp = (bottom - clamped) / (bottom - boundary)
    return (ramp * TRIGGER_MAX).toInt().coerceIn(0, TRIGGER_MAX)
}

internal fun dpadHatSwitchFor(
    x: Float,
    y: Float,
    l: GamepadLayout,
): Int {
    val dx = x - l.dpadRect.centerX
    val dy = y - l.dpadRect.centerY
    if (dx == 0f && dy == 0f) return GamepadTouchView.HAT_NONE
    val absDx = abs(dx)
    val absDy = abs(dy)
    val major = max(absDx, absDy)
    val minor = min(absDx, absDy)
    val isDiagonal = (minor / major) >= DPAD_DIAGONAL_THRESHOLD
    val east = dx > 0
    val south = dy > 0
    return when {
        isDiagonal && east && south -> GamepadTouchView.HAT_SE
        isDiagonal && east && !south -> GamepadTouchView.HAT_NE
        isDiagonal && !east && south -> GamepadTouchView.HAT_SW
        isDiagonal && !east && !south -> GamepadTouchView.HAT_NW
        absDx >= absDy -> if (east) GamepadTouchView.HAT_E else GamepadTouchView.HAT_W
        else -> if (south) GamepadTouchView.HAT_S else GamepadTouchView.HAT_N
    }
}

internal fun abxyZoneBitsFor(
    x: Float,
    y: Float,
    l: GamepadLayout,
    abxyMask: Int,
): Int {
    val dx = x - l.abxyRect.centerX
    val dy = y - l.abxyRect.centerY
    val sp = l.btnRadius * ABXY_BTN_SPACING_FACTOR
    val centerR = sp * ABXY_CENTER_ZONE_FRACTION
    if ((dx * dx + dy * dy) < centerR * centerR) {
        return abxyMask
    }
    val absDx = abs(dx)
    val absDy = abs(dy)
    val major = max(absDx, absDy)
    val minor = min(absDx, absDy)
    val isDiagonal = (minor / major) >= DPAD_DIAGONAL_THRESHOLD
    val east = dx > 0
    val south = dy > 0
    return when {
        isDiagonal && east && south -> GamepadTouchView.BTN_A or GamepadTouchView.BTN_B
        isDiagonal && east && !south -> GamepadTouchView.BTN_Y or GamepadTouchView.BTN_B
        isDiagonal && !east && south -> GamepadTouchView.BTN_A or GamepadTouchView.BTN_X
        isDiagonal && !east && !south -> GamepadTouchView.BTN_Y or GamepadTouchView.BTN_X
        absDx >= absDy -> if (east) GamepadTouchView.BTN_B else GamepadTouchView.BTN_X
        else -> if (south) GamepadTouchView.BTN_A else GamepadTouchView.BTN_Y
    }
}

/** The mute pill's ground, from most transient to most durable: a finger, then the mute. */
internal enum class MicPillFace {
    IDLE,
    MUTED,
    PRESSED,
}

/**
 * Which ground the mute pill paints, kept out of the view so it can be pinned without one.
 */
internal fun micMutePillFace(
    pressed: Boolean,
    muted: Boolean,
): MicPillFace =
    when {
        pressed -> MicPillFace.PRESSED
        muted -> MicPillFace.MUTED
        else -> MicPillFace.IDLE
    }

/**
 * The mute lamp's accent alpha for one lamp state and one clock reading, kept out of the view so it
 * can be pinned without one.
 */
internal fun micMuteLampAlpha(
    state: Int,
    uptimeMs: Long,
): Int =
    when (state) {
        GamepadTouchView.MIC_LED_STATE_OFF -> 0
        GamepadTouchView.MIC_LED_STATE_PULSE -> {
            val phase = (uptimeMs.mod(MIC_MUTE_PULSE_PERIOD_MS)) / MIC_MUTE_PULSE_PERIOD_MS.toFloat()
            val wave = (1f - cos(2f * Math.PI.toFloat() * phase)) / 2f
            (MIC_MUTE_PULSE_MIN_ALPHA + wave * (MIC_MUTE_LAMP_ALPHA - MIC_MUTE_PULSE_MIN_ALPHA)).toInt()
        }
        else -> MIC_MUTE_LAMP_ALPHA
    }
