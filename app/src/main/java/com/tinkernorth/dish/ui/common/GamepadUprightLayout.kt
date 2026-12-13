// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.core.model.GamepadSkin
import kotlin.math.max
import kotlin.math.min

private class UprightShoulders(
    val ltRect: Box,
    val lbRect: Box,
    val rbRect: Box,
    val rtRect: Box,
    val bottom: Float,
)

private class UprightCentre(
    val cluster: CentreCluster,
    val bottom: Float,
)

internal fun computeUprightGamepadLayout(
    safe: Box,
    density: Float,
    skin: GamepadSkin,
    trackpad: Boolean,
): GamepadLayout {
    val bounds = uprightBoundsFor(safe, density)
    val psLayout = skin == GamepadSkin.PlayStation || skin == GamepadSkin.DualSense
    val gap = CONTENT_GAP_DP * density
    val shoulders = computeUprightShoulders(bounds, density, gap)
    val centre =
        computeUprightCentre(
            safe = bounds,
            top = shoulders.bottom + gap,
            density = density,
            gap = gap,
            trackpad = psLayout && trackpad,
            micMute = skin.hasMicMute,
        )
    val sides = computeUprightSides(bounds, top = centre.bottom + gap, density = density, gap = gap, psLayout = psLayout)
    return GamepadLayout(
        dpadRect = sides.dpadRect,
        abxyRect = sides.abxyRect,
        lbRect = shoulders.lbRect,
        rbRect = shoulders.rbRect,
        ltRect = shoulders.ltRect,
        rtRect = shoulders.rtRect,
        leftStick = sides.leftStick,
        rightStick = sides.rightStick,
        l3Stick = sides.l3Stick,
        r3Stick = sides.r3Stick,
        btnRadius = sides.btnRadius,
        select = centre.cluster.select,
        start = centre.cluster.start,
        home = centre.cluster.home,
        trackpadRect = centre.cluster.trackpadRect,
        micMuteRect = centre.cluster.micMuteRect,
    )
}

private fun uprightBoundsFor(
    safe: Box,
    density: Float,
): Box =
    if (safe.width >= UPRIGHT_TABLET_BAND_MIN_WIDTH_DP * density &&
        safe.height >= UPRIGHT_TABLET_BAND_MIN_HEIGHT_DP * density
    ) {
        Box(
            left = safe.left,
            top = max(safe.top, safe.bottom - UPRIGHT_TABLET_BAND_HEIGHT_DP * density),
            right = safe.right,
            bottom = safe.bottom,
        )
    } else {
        safe
    }

private fun computeUprightShoulders(
    safe: Box,
    density: Float,
    gap: Float,
): UprightShoulders {
    val bandH = min(SHOULDER_BAND_HEIGHT_DP * density, safe.height * UPRIGHT_SHOULDER_HEIGHT_FRACTION)
    val slotW = ((safe.width - 3f * gap) / 4f).coerceAtLeast(0f)
    val top = safe.top
    val bottom = top + bandH
    val lt = Box(safe.left, top, safe.left + slotW, bottom)
    val lb = Box(lt.right + gap, top, lt.right + gap + slotW, bottom)
    val rb = Box(lb.right + gap, top, lb.right + gap + slotW, bottom)
    val rt = Box(rb.right + gap, top, safe.right, bottom)
    return UprightShoulders(ltRect = lt, lbRect = lb, rbRect = rb, rtRect = rt, bottom = bottom)
}

private fun computeUprightCentre(
    safe: Box,
    top: Float,
    density: Float,
    gap: Float,
    trackpad: Boolean,
    micMute: Boolean,
): UprightCentre {
    val smallR = min(SMALL_BTN_RADIUS_DP * density, safe.height * UPRIGHT_SMALL_BTN_HEIGHT_FRACTION)
    val muteW = MIC_MUTE_WIDTH_DP * density
    val muteH = min(MIC_MUTE_HEIGHT_DP * density, smallR * 2f)
    return if (trackpad) {
        computeUprightTrackpadCentre(safe, top, density, gap, smallR, muteW, muteH, micMute)
    } else {
        computeUprightCompactCentre(safe, top, density, gap, smallR, muteW, muteH, micMute)
    }
}

private fun computeUprightTrackpadCentre(
    safe: Box,
    top: Float,
    density: Float,
    gap: Float,
    smallR: Float,
    muteW: Float,
    muteH: Float,
    micMute: Boolean,
): UprightCentre {
    val flankGap = TRACKPAD_FLANK_BTN_GAP_DP * density
    val maxTpW = min(safe.width - 2f * (2f * smallR + flankGap + gap), MAX_TRACKPAD_WIDTH_DP * density).coerceAtLeast(0f)
    val tpH = min(maxTpW / TRACKPAD_ASPECT, safe.height * UPRIGHT_TRACKPAD_HEIGHT_FRACTION)
    val tpW = tpH * TRACKPAD_ASPECT
    val tp = Box(safe.centerX - tpW / 2f, top, safe.centerX + tpW / 2f, top + tpH)
    val row1Cy = top + max(tpH / 2f, smallR)
    val select = Circle(tp.left - flankGap - smallR, row1Cy, smallR)
    val start = Circle(tp.right + flankGap + smallR, row1Cy, smallR)
    val row2Top = max(tp.bottom, row1Cy + smallR) + TRACKPAD_HOME_GAP_DP * density
    val stackedMute = micMute && safe.height >= UPRIGHT_STACKED_MUTE_MIN_HEIGHT_DP * density
    val home: Circle
    val micMuteRect: Box?
    val bottom: Float
    if (stackedMute) {
        home = Circle(safe.centerX, row2Top + smallR, smallR)
        val muteTop = home.bounds.bottom + MIC_MUTE_GAP_DP * density
        micMuteRect = Box(safe.centerX - muteW / 2f, muteTop, safe.centerX + muteW / 2f, muteTop + muteH)
        bottom = micMuteRect.bottom
    } else if (micMute) {
        val rowH = max(smallR * 2f, muteH)
        val rowCy = row2Top + rowH / 2f
        val totalW = smallR * 2f + gap + muteW
        val startX = safe.centerX - totalW / 2f
        home = Circle(startX + smallR, rowCy, smallR)
        val muteLeft = home.bounds.right + gap
        micMuteRect = Box(muteLeft, rowCy - muteH / 2f, muteLeft + muteW, rowCy + muteH / 2f)
        bottom = row2Top + rowH
    } else {
        home = Circle(safe.centerX, row2Top + smallR, smallR)
        micMuteRect = null
        bottom = home.bounds.bottom
    }
    return UprightCentre(
        cluster = CentreCluster(select = select, start = start, home = home, trackpadRect = tp, micMuteRect = micMuteRect),
        bottom = bottom,
    )
}

private fun computeUprightCompactCentre(
    safe: Box,
    top: Float,
    density: Float,
    gap: Float,
    smallR: Float,
    muteW: Float,
    muteH: Float,
    micMute: Boolean,
): UprightCentre {
    val rowCy = top + smallR
    val maxHalfGap = ((safe.width - 2f * smallR) / 2f).coerceAtLeast(smallR * 2f + gap)
    val preferredHalfGap = min(CENTER_BTN_HALF_GAP_DP * density + smallR, (safe.width - 6f * smallR) / 4f + smallR * 2f)
    val halfGap = preferredHalfGap.coerceIn(smallR * 2f + gap, maxHalfGap)
    val select = Circle(safe.centerX - halfGap, rowCy, smallR)
    val home = Circle(safe.centerX, rowCy, smallR)
    val start = Circle(safe.centerX + halfGap, rowCy, smallR)
    val micMuteRect =
        if (micMute) {
            val muteTop = home.bounds.bottom + gap
            Box(safe.centerX - muteW / 2f, muteTop, safe.centerX + muteW / 2f, muteTop + muteH)
        } else {
            null
        }
    val bottom = micMuteRect?.bottom ?: home.bounds.bottom
    return UprightCentre(
        cluster = CentreCluster(select = select, start = start, home = home, trackpadRect = null, micMuteRect = micMuteRect),
        bottom = bottom,
    )
}

private fun computeUprightSides(
    safe: Box,
    top: Float,
    density: Float,
    gap: Float,
    psLayout: Boolean,
): SideClusters {
    val halfW = ((safe.width - gap) / 2f).coerceAtLeast(0f)
    val bandH = ((safe.bottom - top - gap) / 2f).coerceAtLeast(0f)
    val leftHalfCx = safe.left + halfW / 2f
    val rightHalfCx = safe.right - halfW / 2f
    val band3Cy = top + bandH / 2f
    val band4Cy = top + bandH + gap + bandH / 2f

    val clusterSize = minOf(halfW, bandH, MAX_CLUSTER_SIZE_DP * density).coerceAtLeast(0f)
    val dpadCy = if (psLayout) band3Cy else band4Cy
    val dpadRect =
        Box(leftHalfCx - clusterSize / 2f, dpadCy - clusterSize / 2f, leftHalfCx + clusterSize / 2f, dpadCy + clusterSize / 2f)
    val abxyRect =
        Box(rightHalfCx - clusterSize / 2f, band3Cy - clusterSize / 2f, rightHalfCx + clusterSize / 2f, band3Cy + clusterSize / 2f)

    val l3Gap = min(L3_STICK_GAP_DP * density, halfW * UPRIGHT_L3_GAP_HALF_WIDTH_FRACTION)
    val maxStickRFromW = (halfW - l3Gap) / (2f * (1f + L3_STICK_RADIUS_FRACTION))
    val stickR = minOf(maxStickRFromW, bandH / 2f, MAX_STICK_RADIUS_DP * density).coerceAtLeast(0f)
    val l3R = stickR * L3_STICK_RADIUS_FRACTION
    val pairW = 2f * stickR + l3Gap + 2f * l3R

    val leftStickCx = leftHalfCx - pairW / 2f + stickR
    val leftStickCy = if (psLayout) band4Cy else band3Cy
    val l3StickCx = leftStickCx + stickR + l3Gap + l3R

    val rightStickCx = rightHalfCx + pairW / 2f - stickR
    val r3StickCx = rightStickCx - stickR - l3Gap - l3R

    return SideClusters(
        dpadRect = dpadRect,
        abxyRect = abxyRect,
        leftStick = Circle(leftStickCx, leftStickCy, stickR),
        rightStick = Circle(rightStickCx, band4Cy, stickR),
        l3Stick = Circle(l3StickCx, leftStickCy, l3R),
        r3Stick = Circle(r3StickCx, band4Cy, l3R),
        btnRadius = clusterSize * ABXY_BTN_RADIUS_FRACTION,
    )
}
