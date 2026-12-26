// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.padOrientationFor
import kotlin.math.max
import kotlin.math.min

internal data class GamepadLayout(
    val dpadRect: Box,
    val abxyRect: Box,
    val lbRect: Box,
    val rbRect: Box,
    val ltRect: Box,
    val rtRect: Box,
    val leftStick: Circle,
    val rightStick: Circle,
    val l3Stick: Circle,
    val r3Stick: Circle,
    val btnRadius: Float,
    val select: Circle,
    val start: Circle,
    val home: Circle,
    val trackpadRect: Box? = null,
    // Null for every skin but the DualSense: the mic-mute button only exists on that pad, and
    // only that identity carries WBUTTON_MIC_MUTE into the emulated pad's input report.
    val micMuteRect: Box? = null,
    // Drawn only while the pad is being arranged, and never under a finger in play.
    val hidden: Set<PadControl> = emptySet(),
) {
    fun shows(control: PadControl): Boolean = control !in hidden
}

// The order GamepadTouchView draws the controls in, so the last one is on top.
internal val PAD_DRAW_ORDER: List<PadControl> =
    listOf(
        PadControl.DPAD,
        PadControl.FACE_BUTTONS,
        PadControl.LEFT_STICK,
        PadControl.RIGHT_STICK,
        PadControl.L3,
        PadControl.R3,
        PadControl.TRACKPAD,
        PadControl.SELECT,
        PadControl.START,
        PadControl.HOME,
        PadControl.LB,
        PadControl.RB,
        PadControl.LT,
        PadControl.RT,
        PadControl.MIC_MUTE,
    )

// The view less its system bars, its cutout and a cushion: where every control is kept.
internal fun padSafeArea(
    width: Int,
    height: Int,
    density: Float,
    safeInsets: EdgeInsets,
): Box {
    val cushion = SAFE_AREA_CUSHION_DP * density
    return Box(
        left = safeInsets.left + cushion,
        top = safeInsets.top + cushion,
        right = width - safeInsets.right - cushion,
        bottom = height - safeInsets.bottom - cushion,
    )
}

internal fun GamepadLayout.shapeOf(control: PadControl): PadShape? =
    when (control) {
        PadControl.LEFT_STICK -> leftStick
        PadControl.RIGHT_STICK -> rightStick
        PadControl.L3 -> l3Stick
        PadControl.R3 -> r3Stick
        PadControl.DPAD -> dpadRect
        PadControl.FACE_BUTTONS -> abxyRect
        PadControl.LB -> lbRect
        PadControl.RB -> rbRect
        else -> auxiliaryShapeOf(control)
    }

private fun GamepadLayout.auxiliaryShapeOf(control: PadControl): PadShape? =
    when (control) {
        PadControl.LT -> ltRect
        PadControl.RT -> rtRect
        PadControl.SELECT -> select
        PadControl.START -> start
        PadControl.HOME -> home
        PadControl.TRACKPAD -> trackpadRect
        PadControl.MIC_MUTE -> micMuteRect
        else -> null
    }

internal fun GamepadLayout.boundsOf(control: PadControl): Box? = shapeOf(control)?.bounds

// Hidden controls included, so an arranger can find one to show again.
internal fun GamepadLayout.controlAt(
    x: Float,
    y: Float,
): PadControl? = PAD_DRAW_ORDER.lastOrNull { control -> shapeOf(control)?.holds(x, y) == true }

// Visible controls only: touches outside visible controls over a PC's picture bring back the pill.
internal fun GamepadLayout.visibleControlAt(
    x: Float,
    y: Float,
): PadControl? = PAD_DRAW_ORDER.lastOrNull { control -> shows(control) && shapeOf(control)?.holds(x, y) == true }

internal fun computeGamepadLayout(
    width: Int,
    height: Int,
    density: Float,
    safeInsets: EdgeInsets,
    skin: GamepadSkin,
    trackpad: Boolean = false,
    arrangement: PadArrangement = PadArrangement(),
): GamepadLayout {
    val safe = padSafeArea(width, height, density, safeInsets)
    val orientation = padOrientationFor(width, height, density)
    val skinLayout =
        if (orientation == PadOrientation.UPRIGHT) {
            computeUprightGamepadLayout(safe, density, skin, trackpad)
        } else {
            computeLandscapeGamepadLayout(safe, density, skin, trackpad)
        }
    return skinLayout.arrangedBy(arrangement, safe)
}

private fun computeLandscapeGamepadLayout(
    safe: Box,
    density: Float,
    skin: GamepadSkin,
    trackpad: Boolean,
): GamepadLayout {
    // Only the PlayStation family flips the d-pad above the left stick; Switch keeps the Xbox arrangement.
    val psLayout = skin == GamepadSkin.PlayStation || skin == GamepadSkin.DualSense
    val sbH = SHOULDER_BAND_HEIGHT_DP * density
    val sbCornerInset = safe.width * SHOULDER_CORNER_INSET_FRACTION
    val tW = TRIGGER_WIDTH_DP * density
    val gap = CONTENT_GAP_DP * density
    val centreX = safe.centerX
    val sbHalfGap = min(SHOULDER_CENTER_HALF_GAP_DP * density, safe.width * SHOULDER_MAX_HALF_GAP_FRACTION)

    val lbRect = Box(safe.left + sbCornerInset, safe.top, centreX - sbHalfGap, safe.top + sbH)
    val rbRect = Box(centreX + sbHalfGap, safe.top, safe.right - sbCornerInset, safe.top + sbH)

    val contentTop = safe.top + sbH + gap
    val ltRect = Box(safe.left, contentTop, safe.left + tW, safe.bottom)
    val rtRect = Box(safe.right - tW, contentTop, safe.right, safe.bottom)
    val content = Box(ltRect.right + gap, contentTop, rtRect.left - gap, safe.bottom)

    val sides = computeSideClusters(content, density, psLayout)
    val topLeftBound = if (psLayout) sides.dpadRect.right else sides.l3Stick.bounds.right
    val halfTopCorridor = min(content.centerX - topLeftBound, sides.abxyRect.left - content.centerX) - gap
    val centre =
        computeCentreCluster(
            content = content,
            density = density,
            halfTopCorridor = halfTopCorridor,
            trackpad = psLayout && trackpad,
            micMute = skin.hasMicMute,
        )

    return GamepadLayout(
        dpadRect = sides.dpadRect,
        abxyRect = sides.abxyRect,
        lbRect = lbRect,
        rbRect = rbRect,
        ltRect = ltRect,
        rtRect = rtRect,
        leftStick = sides.leftStick,
        rightStick = sides.rightStick,
        l3Stick = sides.l3Stick,
        r3Stick = sides.r3Stick,
        btnRadius = sides.btnRadius,
        select = centre.select,
        start = centre.start,
        home = centre.home,
        trackpadRect = centre.trackpadRect,
        micMuteRect = centre.micMuteRect,
    )
}

internal class SideClusters(
    val dpadRect: Box,
    val abxyRect: Box,
    val leftStick: Circle,
    val rightStick: Circle,
    val l3Stick: Circle,
    val r3Stick: Circle,
    val btnRadius: Float,
)

private fun computeSideClusters(
    content: Box,
    density: Float,
    psLayout: Boolean,
): SideClusters {
    val qw = content.width / 4f
    val topRowCy = content.top + content.height * TOP_ROW_Y_FRACTION
    val bottomRowCy = content.top + content.height * BOTTOM_ROW_Y_FRACTION
    val pad = DPAD_INNER_PAD_DP * density
    val gap = CONTENT_GAP_DP * density
    val clusterSize =
        minOf(
            qw * 2f - pad * 2,
            content.height * CLUSTER_HEIGHT_FRACTION,
            MAX_CLUSTER_SIZE_DP * density,
        ).coerceAtLeast(0f)

    val dpadCx = max(content.left + qw * CLUSTER_X_FRACTION_OF_QUARTER, content.left + clusterSize / 2f)
    val dpadCy = if (psLayout) topRowCy else bottomRowCy
    val dpadRect =
        Box(dpadCx - clusterSize / 2, dpadCy - clusterSize / 2, dpadCx + clusterSize / 2, dpadCy + clusterSize / 2)

    val l3Gap = L3_STICK_GAP_DP * density
    val rawLeftStickCx = content.left + qw * STICK_X_FRACTION_OF_QUARTER
    val maxStickRFromCenter =
        (content.centerX - gap / 2f - rawLeftStickCx - l3Gap) / (1f + 2f * L3_STICK_RADIUS_FRACTION)
    val stickRadius =
        minOf(
            qw * STICK_RADIUS_QW_FRACTION,
            content.height * STICK_RADIUS_H_FRACTION,
            MAX_STICK_RADIUS_DP * density,
            maxStickRFromCenter,
        ).coerceAtLeast(0f)
    val l3StickRadius = stickRadius * L3_STICK_RADIUS_FRACTION
    val leftStickCx = max(rawLeftStickCx, content.left + stickRadius)
    val leftStickCy = if (psLayout) bottomRowCy else topRowCy
    val l3StickCx = leftStickCx + stickRadius + l3StickRadius + l3Gap

    val abxyCx = min(content.right - qw * CLUSTER_X_FRACTION_OF_QUARTER, content.right - clusterSize / 2f)
    val abxyRect =
        Box(abxyCx - clusterSize / 2, topRowCy - clusterSize / 2, abxyCx + clusterSize / 2, topRowCy + clusterSize / 2)

    val rightStickCx = min(content.right - qw * STICK_X_FRACTION_OF_QUARTER, content.right - stickRadius)
    val r3StickCx = rightStickCx - stickRadius - l3StickRadius - l3Gap

    return SideClusters(
        dpadRect = dpadRect,
        abxyRect = abxyRect,
        leftStick = Circle(leftStickCx, leftStickCy, stickRadius),
        rightStick = Circle(rightStickCx, bottomRowCy, stickRadius),
        l3Stick = Circle(l3StickCx, leftStickCy, l3StickRadius),
        r3Stick = Circle(r3StickCx, bottomRowCy, l3StickRadius),
        btnRadius = clusterSize * ABXY_BTN_RADIUS_FRACTION,
    )
}

// The controls between the two stick/cluster columns: the trackpad (PlayStation skins only),
// the select/start pair flanking it, the home button and the mic-mute pill below.
internal class CentreCluster(
    val select: Circle,
    val start: Circle,
    val home: Circle,
    val trackpadRect: Box?,
    val micMuteRect: Box?,
)

private fun computeCentreCluster(
    content: Box,
    density: Float,
    halfTopCorridor: Float,
    trackpad: Boolean,
    micMute: Boolean,
): CentreCluster {
    val smallBtnRadius = SMALL_BTN_RADIUS_DP * density
    val centerBtnCy = content.top + smallBtnRadius * CENTER_BTN_TOP_OFFSET_FACTOR
    val centerCx = content.centerX
    val flankGap = TRACKPAD_FLANK_BTN_GAP_DP * density
    val corridorWidth = (halfTopCorridor * 2f).coerceAtLeast(0f)

    // The trackpad sits where the real DS4/DualSense carries it: top centre, with the
    // Share/Create and Options buttons flanking it and the PS button dropping below.
    val trackpadRect =
        if (trackpad) {
            val maxPadWFromCorridor = (corridorWidth - 2f * (2f * smallBtnRadius + flankGap)).coerceAtLeast(0f)
            val maxPadW =
                minOf(
                    content.width * TRACKPAD_WIDTH_FRACTION,
                    MAX_TRACKPAD_WIDTH_DP * density,
                    maxPadWFromCorridor,
                )
            val padH = min(maxPadW / TRACKPAD_ASPECT, content.height * TRACKPAD_MAX_HEIGHT_FRACTION)
            val padW = padH * TRACKPAD_ASPECT
            Box(centerCx - padW / 2, content.top, centerCx + padW / 2, content.top + padH)
        } else {
            null
        }
    val maxHalfGap = max(smallBtnRadius + CONTENT_GAP_DP * density / 2f, halfTopCorridor - smallBtnRadius)
    val centerHalfGap = min(CENTER_BTN_HALF_GAP_DP * density, maxHalfGap)
    val selectCx = trackpadRect?.let { it.left - flankGap - smallBtnRadius } ?: (centerCx - centerHalfGap)
    val startCx = trackpadRect?.let { it.right + flankGap + smallBtnRadius } ?: (centerCx + centerHalfGap)
    val homeCy =
        trackpadRect?.let { it.bottom + TRACKPAD_HOME_GAP_DP * density + smallBtnRadius }
            ?: (centerBtnCy + smallBtnRadius * HOME_VERTICAL_OFFSET_FACTOR)

    // Under the PS button, where the real DualSense puts it. Clamped to the content band so a
    // short screen pushes it up against the bottom edge rather than off it.
    val micMuteRect =
        if (micMute) {
            val muteW = MIC_MUTE_WIDTH_DP * density
            val muteH = MIC_MUTE_HEIGHT_DP * density
            val muteTop =
                min(
                    homeCy + smallBtnRadius + MIC_MUTE_GAP_DP * density,
                    content.bottom - muteH,
                )
            Box(centerCx - muteW / 2, muteTop, centerCx + muteW / 2, muteTop + muteH)
        } else {
            null
        }
    return CentreCluster(
        select = Circle(selectCx, centerBtnCy, smallBtnRadius),
        start = Circle(startCx, centerBtnCy, smallBtnRadius),
        home = Circle(centerCx, homeCy, smallBtnRadius),
        trackpadRect = trackpadRect,
        micMuteRect = micMuteRect,
    )
}
