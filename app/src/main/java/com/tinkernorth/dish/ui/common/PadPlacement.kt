// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.core.model.ControlPlacement
import com.tinkernorth.dish.core.model.DEFAULT_SIZE_PERCENT
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadPoint

private const val PERCENT = 100f

// Where a control of [bounds]' size goes when a finger asks for its centre at (wantedX, wantedY):
// as near there as it can sit while staying whole in [safe], as shares of [safe].
internal fun padPointNear(
    bounds: Box,
    wantedX: Float,
    wantedY: Float,
    safe: Box,
): PadPoint {
    val cx = centreWithin(wantedX, bounds.width / 2f, safe.left, safe.right)
    val cy = centreWithin(wantedY, bounds.height / 2f, safe.top, safe.bottom)
    val x = (cx - safe.left) / safe.width
    val y = (cy - safe.top) / safe.height
    return PadPoint(x, y)
}

// The skin's own layout moved, sized and hidden as [arrangement] says, every control kept whole
// inside [safe].
internal fun GamepadLayout.arrangedBy(
    arrangement: PadArrangement,
    safe: Box,
): GamepadLayout {
    val faces = abxyRect.placedBy(arrangement.placementOf(PadControl.FACE_BUTTONS), safe)
    val hasFaces = abxyRect.width > 0f
    val facesGrowth = if (hasFaces) faces.width / abxyRect.width else 1f
    return copy(
        dpadRect = dpadRect.placedBy(arrangement.placementOf(PadControl.DPAD), safe),
        abxyRect = faces,
        btnRadius = btnRadius * facesGrowth,
        lbRect = lbRect.placedBy(arrangement.placementOf(PadControl.LB), safe),
        rbRect = rbRect.placedBy(arrangement.placementOf(PadControl.RB), safe),
        ltRect = ltRect.placedBy(arrangement.placementOf(PadControl.LT), safe),
        rtRect = rtRect.placedBy(arrangement.placementOf(PadControl.RT), safe),
        leftStick = leftStick.placedBy(arrangement.placementOf(PadControl.LEFT_STICK), safe),
        rightStick = rightStick.placedBy(arrangement.placementOf(PadControl.RIGHT_STICK), safe),
        l3Stick = l3Stick.placedBy(arrangement.placementOf(PadControl.L3), safe),
        r3Stick = r3Stick.placedBy(arrangement.placementOf(PadControl.R3), safe),
        select = select.placedBy(arrangement.placementOf(PadControl.SELECT), safe),
        start = start.placedBy(arrangement.placementOf(PadControl.START), safe),
        home = home.placedBy(arrangement.placementOf(PadControl.HOME), safe),
        trackpadRect = trackpadRect?.placedBy(arrangement.placementOf(PadControl.TRACKPAD), safe),
        micMuteRect = micMuteRect?.placedBy(arrangement.placementOf(PadControl.MIC_MUTE), safe),
        hidden = arrangement.hidden,
    )
}

private fun Circle.placedBy(
    placement: ControlPlacement,
    safe: Box,
): Circle {
    val placed = bounds.placedBy(placement, safe)
    return Circle(placed.centerX, placed.centerY, placed.width / 2f)
}

private fun Box.placedBy(
    placement: ControlPlacement,
    safe: Box,
): Box {
    val isWhereTheSkinPutIt = placement.centre == null && placement.sizePercent == DEFAULT_SIZE_PERCENT
    if (isWhereTheSkinPutIt) return this
    val growth = growthThatFits(placement.sizePercent, safe)
    val halfWidth = width * growth / 2f
    val halfHeight = height * growth / 2f
    val wantedX = placement.centre?.let { safe.left + it.x * safe.width } ?: centerX
    val wantedY = placement.centre?.let { safe.top + it.y * safe.height } ?: centerY
    val cx = centreWithin(wantedX, halfWidth, safe.left, safe.right)
    val cy = centreWithin(wantedY, halfHeight, safe.top, safe.bottom)
    return Box(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
}

// The asked-for growth, or less if that would not fit in [safe] either way.
private fun Box.growthThatFits(
    sizePercent: Int,
    safe: Box,
): Float {
    val wanted = sizePercent / PERCENT
    val widest = if (width > 0f) safe.width / width else wanted
    val tallest = if (height > 0f) safe.height / height else wanted
    return minOf(wanted, widest, tallest).coerceAtLeast(0f)
}

// The centre nearest [wanted] that keeps 2 * [half] of span between [low] and [high]; a span
// with no room to move is centred between them.
private fun centreWithin(
    wanted: Float,
    half: Float,
    low: Float,
    high: Float,
): Float {
    val lowest = low + half
    val highest = high - half
    val hasRoom = lowest <= highest
    return if (hasRoom) wanted.coerceIn(lowest, highest) else (low + high) / 2f
}
