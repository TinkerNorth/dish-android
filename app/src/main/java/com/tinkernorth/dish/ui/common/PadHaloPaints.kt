// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.graphics.Canvas
import android.graphics.Paint
import com.tinkernorth.dish.core.model.PadControl
import kotlin.math.min

internal class PadHaloPaints(
    val fill: Paint,
    val halo: Paint,
    val stroke: Paint,
    val activeFill: Paint,
)

internal fun drawPadOverPictureHalos(
    c: Canvas,
    view: GamepadTouchView,
    l: GamepadLayout,
    s: GamepadTouchView.GamepadState,
    density: Float,
    paints: PadHaloPaints,
) {
    val activeAlpha =
        ((view.overlayOpacity + OVERLAY_ACTIVE_BOOST).coerceAtMost(OVERLAY_ACTIVE_MAX) * FULL_ALPHA_BYTE).toInt()
    paints.halo.strokeWidth = OVERLAY_HALO_STROKE_DP * density
    paints.stroke.strokeWidth = OVERLAY_RING_STROKE_DP * density
    paints.activeFill.alpha = activeAlpha
    paints.fill.alpha = (view.overlayOpacity * FULL_ALPHA_BYTE).toInt()
    drawStickHalos(c, view, l, paints)
    drawFaceAndDpadHalos(c, view, l, s, paints)
    drawShoulderAndSystemHalos(c, view, l, s, paints)
}

private fun drawStickHalos(
    c: Canvas,
    view: GamepadTouchView,
    l: GamepadLayout,
    paints: PadHaloPaints,
) {
    if (l.shows(PadControl.LEFT_STICK)) {
        val lx = if (view.leftStickTracker.active) view.leftStickTracker.originX else l.leftStick.cx
        val ly = if (view.leftStickTracker.active) view.leftStickTracker.originY else l.leftStick.cy
        drawCircleHalo(c, lx, ly, l.leftStick.radius, view.leftStickTracker.active, paints)
    }
    if (!view.hybridLeftOnly && l.shows(PadControl.RIGHT_STICK)) {
        val rx = if (view.rightStickTracker.active) view.rightStickTracker.originX else l.rightStick.cx
        val ry = if (view.rightStickTracker.active) view.rightStickTracker.originY else l.rightStick.cy
        drawCircleHalo(c, rx, ry, l.rightStick.radius, view.rightStickTracker.active, paints)
    }
}

private fun drawFaceAndDpadHalos(
    c: Canvas,
    view: GamepadTouchView,
    l: GamepadLayout,
    s: GamepadTouchView.GamepadState,
    paints: PadHaloPaints,
) {
    if (l.shows(PadControl.DPAD)) {
        val dpadR = l.dpadRect.width * 0.5f
        drawCircleHalo(
            c = c,
            cx = l.dpadRect.centerX,
            cy = l.dpadRect.centerY,
            radius = dpadR,
            pressed = s.hatSwitch != GamepadTouchView.HAT_NONE,
            paints = paints,
        )
    }
    if (!view.hybridLeftOnly && l.shows(PadControl.FACE_BUTTONS)) {
        val cx = l.abxyRect.centerX
        val cy = l.abxyRect.centerY
        val sp = l.btnRadius * ABXY_BTN_SPACING_FACTOR
        val r = l.btnRadius * ABXY_BTN_DRAW_SIZE_FACTOR * 0.5f
        drawCircleHalo(c, cx, cy - sp, r, s.buttons and GamepadTouchView.BTN_Y != 0, paints)
        drawCircleHalo(c, cx, cy + sp, r, s.buttons and GamepadTouchView.BTN_A != 0, paints)
        drawCircleHalo(c, cx - sp, cy, r, s.buttons and GamepadTouchView.BTN_X != 0, paints)
        drawCircleHalo(c, cx + sp, cy, r, s.buttons and GamepadTouchView.BTN_B != 0, paints)
    }
}

private fun drawShoulderAndSystemHalos(
    c: Canvas,
    view: GamepadTouchView,
    l: GamepadLayout,
    s: GamepadTouchView.GamepadState,
    paints: PadHaloPaints,
) {
    if (l.shows(PadControl.LB)) drawPillHalo(c, l.lbRect, s.buttons and GamepadTouchView.BTN_LB != 0, paints)
    if (!view.hybridLeftOnly && l.shows(PadControl.RB)) {
        drawPillHalo(c, l.rbRect, s.buttons and GamepadTouchView.BTN_RB != 0, paints)
    }
    if (l.shows(PadControl.LT)) drawPillHalo(c, l.ltRect, s.leftTrigger > 0, paints)
    if (!view.hybridLeftOnly && l.shows(PadControl.RT)) drawPillHalo(c, l.rtRect, s.rightTrigger > 0, paints)
    if (l.shows(PadControl.SELECT)) {
        drawCircleHalo(c, l.select.cx, l.select.cy, l.select.radius, s.buttons and GamepadTouchView.BTN_SELECT != 0, paints)
    }
    if (!view.hybridLeftOnly && l.shows(PadControl.START)) {
        drawCircleHalo(c, l.start.cx, l.start.cy, l.start.radius, s.buttons and GamepadTouchView.BTN_START != 0, paints)
    }
    if (l.shows(PadControl.HOME)) {
        drawCircleHalo(c, l.home.cx, l.home.cy, l.home.radius, s.buttons and GamepadTouchView.BTN_HOME != 0, paints)
    }
}

private fun drawCircleHalo(
    c: Canvas,
    cx: Float,
    cy: Float,
    radius: Float,
    pressed: Boolean,
    paints: PadHaloPaints,
) {
    c.drawCircle(cx, cy, radius, paints.halo)
    c.drawCircle(cx, cy, radius, paints.stroke)
    if (pressed) c.drawCircle(cx, cy, radius, paints.activeFill)
}

private fun drawPillHalo(
    c: Canvas,
    rect: Box,
    pressed: Boolean,
    paints: PadHaloPaints,
) {
    val corner = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
    c.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, corner, corner, paints.halo)
    c.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, corner, corner, paints.stroke)
    if (pressed) c.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, corner, corner, paints.activeFill)
}

private const val FULL_ALPHA_BYTE = 255
private const val OVERLAY_ACTIVE_BOOST = 0.30f
private const val OVERLAY_ACTIVE_MAX = 0.92f
private const val OVERLAY_HALO_STROKE_DP = 1.5f
private const val OVERLAY_RING_STROKE_DP = 1.0f
