// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Zero-allocation virtual thumbstick tracker supporting both dynamic tethered floating origin
 * (default over live video) and classic fixed-anchor origin (D-106).
 *
 * Writes normalized signed 16-bit `(axisX, axisY)` directly into a caller-owned `ShortArray(2)`.
 */
class TetheredStickTracker {
    var homeX: Float = 0f
        private set
    var homeY: Float = 0f
        private set
    var originX: Float = 0f
        private set
    var originY: Float = 0f
        private set
    var radius: Float = 1f
        private set
    var zoneLeft: Float = 0f
        private set
    var zoneTop: Float = 0f
        private set
    var zoneRight: Float = 0f
        private set
    var zoneBottom: Float = 0f
        private set
    var active: Boolean = false
        private set
    var normDx: Float = 0f
        private set
    var normDy: Float = 0f
        private set
    var atRim: Boolean = false
        private set
    var exitedDeadzone: Boolean = false
        private set

    fun configure(
        homeX: Float,
        homeY: Float,
        radius: Float,
        zoneLeft: Float,
        zoneTop: Float,
        zoneRight: Float,
        zoneBottom: Float,
    ) {
        this.homeX = homeX
        this.homeY = homeY
        this.radius = radius.coerceAtLeast(1f)
        this.zoneLeft = zoneLeft
        this.zoneTop = zoneTop
        this.zoneRight = zoneRight
        this.zoneBottom = zoneBottom
        if (!active) {
            originX = homeX
            originY = homeY
        }
    }

    fun onDown(
        touchX: Float,
        touchY: Float,
        floating: Boolean,
        outAxes2: ShortArray,
    ) {
        active = true
        atRim = false
        exitedDeadzone = false
        if (floating) {
            originX = clampOrigin(touchX, zoneLeft + radius, zoneRight - radius, homeX)
            originY = clampOrigin(touchY, zoneTop + radius, zoneBottom - radius, homeY)
            normDx = 0f
            normDy = 0f
            outAxes2[0] = 0
            outAxes2[1] = 0
        } else {
            originX = homeX
            originY = homeY
            onMove(touchX, touchY, floating = false, outAxes2 = outAxes2)
        }
    }

    /** Returns haptic trigger bits (`STICK_HAPTIC_DEADZONE_EXIT` / `STICK_HAPTIC_RIM_HIT`). */
    fun onMove(
        touchX: Float,
        touchY: Float,
        floating: Boolean,
        outAxes2: ShortArray,
    ): Int {
        if (!active) {
            outAxes2[0] = 0
            outAxes2[1] = 0
            return 0
        }
        var dx = touchX - originX
        var dy = touchY - originY
        var dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (floating && dist > radius) {
            val scale = (dist - radius) / dist
            originX = clampOrigin(originX + dx * scale, zoneLeft + radius, zoneRight - radius, homeX)
            originY = clampOrigin(originY + dy * scale, zoneTop + radius, zoneBottom - radius, homeY)
            dx = touchX - originX
            dy = touchY - originY
            dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        }
        val clampedDist = dist.coerceAtMost(radius)
        val frac = clampedDist / radius
        val nx = if (dist > 0f) (dx / dist) * frac else 0f
        val ny = if (dist > 0f) (dy / dist) * frac else 0f
        normDx = nx
        normDy = ny
        outAxes2[0] = (nx * MAX_AXIS).roundToInt().coerceIn(-MAX_AXIS_INT, MAX_AXIS_INT).toShort()
        outAxes2[1] = (ny * MAX_AXIS).roundToInt().coerceIn(-MAX_AXIS_INT, MAX_AXIS_INT).toShort()
        return updateHapticFlags(frac)
    }

    fun onUpOrCancel(outAxes2: ShortArray) {
        active = false
        atRim = false
        exitedDeadzone = false
        originX = homeX
        originY = homeY
        normDx = 0f
        normDy = 0f
        outAxes2[0] = 0
        outAxes2[1] = 0
    }

    private fun updateHapticFlags(frac: Float): Int {
        var flags = 0
        if (!exitedDeadzone && frac >= DEADZONE_EXIT_FRAC) {
            exitedDeadzone = true
            flags = flags or STICK_HAPTIC_DEADZONE_EXIT
        } else if (exitedDeadzone && frac <= DEADZONE_REARM_FRAC) {
            exitedDeadzone = false
        }
        if (!atRim && frac >= RIM_HIT_FRAC) {
            atRim = true
            flags = flags or STICK_HAPTIC_RIM_HIT
        } else if (atRim && frac <= RIM_REARM_FRAC) {
            atRim = false
        }
        return flags
    }

    private fun clampOrigin(
        value: Float,
        minBound: Float,
        maxBound: Float,
        fallback: Float,
    ): Float = if (minBound <= maxBound) value.coerceIn(minBound, maxBound) else fallback

    private companion object {
        const val MAX_AXIS = 32_767f
        const val MAX_AXIS_INT = 32_767
        const val DEADZONE_EXIT_FRAC = 0.18f
        const val DEADZONE_REARM_FRAC = 0.10f
        const val RIM_HIT_FRAC = 0.98f
        const val RIM_REARM_FRAC = 0.85f
    }
}

const val STICK_HAPTIC_DEADZONE_EXIT = 1 shl 0
const val STICK_HAPTIC_RIM_HIT = 1 shl 1
