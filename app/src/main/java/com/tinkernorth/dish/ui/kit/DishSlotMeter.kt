// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Slot occupancy meter (D-62, D-69):
 * - `maxSlots <= 4`: discrete pips with 2 dp gap (`DishSpace.s1`).
 * - `maxSlots in 5..16`: proportional segmented bar with `primary` (yours) and `mutedStrong` (elsewhere).
 */
@Composable
fun DishSlotMeter(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
    modifier: Modifier = Modifier,
) {
    val safeMax = maxSlots.coerceAtLeast(1)
    val safeOwn = ownSlots.coerceIn(0, safeMax)
    val safeOther = otherSlots.coerceIn(0, (safeMax - safeOwn).coerceAtLeast(0))
    val total = safeOwn + safeOther
    val isFull = total >= safeMax

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (safeMax <= PIP_THRESHOLD) {
            DiscreteSlotPips(ownSlots = safeOwn, otherSlots = safeOther, maxSlots = safeMax)
        } else {
            ProportionalSlotBar(
                ownSlots = safeOwn,
                otherSlots = safeOther,
                maxSlots = safeMax,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = "$total/$safeMax",
            style = DishType.monoDetail,
            color = if (isFull) DishTheme.colors.warning else DishTheme.colors.muted,
        )
    }
}

@Composable
private fun DiscreteSlotPips(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
) {
    val primaryColor = DishTheme.colors.primary
    val otherColor = DishTheme.colors.mutedStrong
    val freeColor = DishTheme.colors.surfaceDim
    val borderColor = DishTheme.colors.outlineSubtle
    val totalWidth = PIP_WIDTH * maxSlots + DishSpace.s1 * (maxSlots - 1)
    Spacer(
        modifier =
            Modifier
                .width(totalWidth)
                .height(SLOT_BAR_HEIGHT)
                .drawBehind {
                    drawDiscreteSlotPips(
                        ownSlots = ownSlots,
                        otherSlots = otherSlots,
                        maxSlots = maxSlots,
                        primaryColor = primaryColor,
                        otherColor = otherColor,
                        freeColor = freeColor,
                        borderColor = borderColor,
                    )
                },
    )
}

private fun DrawScope.drawDiscreteSlotPips(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
    primaryColor: Color,
    otherColor: Color,
    freeColor: Color,
    borderColor: Color,
) {
    val pipW = PIP_WIDTH.toPx()
    val pipH = size.height
    val gap = DishSpace.s1.toPx()
    val radius = CornerRadius(BAR_CORNER_RADIUS.toPx(), BAR_CORNER_RADIUS.toPx())
    val strokePx = PIP_BORDER_WIDTH.toPx()
    val halfStroke = strokePx / 2f
    val borderSize = Size((pipW - strokePx).coerceAtLeast(0f), (pipH - strokePx).coerceAtLeast(0f))
    val borderRadius = CornerRadius((radius.x - halfStroke).coerceAtLeast(0f), (radius.y - halfStroke).coerceAtLeast(0f))
    val borderStyle = Stroke(width = strokePx)
    for (i in 0 until maxSlots) {
        val x = i * (pipW + gap)
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - pipW else x
        val fill =
            when {
                i < ownSlots -> primaryColor
                i < ownSlots + otherSlots -> otherColor
                else -> freeColor
            }
        drawRoundRect(color = fill, topLeft = Offset(left, 0f), size = Size(pipW, pipH), cornerRadius = radius)
        drawRoundRect(
            color = borderColor,
            topLeft = Offset(left + halfStroke, halfStroke),
            size = borderSize,
            cornerRadius = borderRadius,
            style = borderStyle,
        )
    }
}

@Composable
private fun ProportionalSlotBar(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
    modifier: Modifier = Modifier,
) {
    val primaryColor = DishTheme.colors.primary
    val otherColor = DishTheme.colors.mutedStrong
    val freeColor = DishTheme.colors.surfaceDim
    Spacer(
        modifier =
            modifier
                .height(SLOT_BAR_HEIGHT)
                .drawBehind {
                    drawProportionalSlotBar(
                        ownSlots = ownSlots,
                        otherSlots = otherSlots,
                        maxSlots = maxSlots,
                        primaryColor = primaryColor,
                        otherColor = otherColor,
                        freeColor = freeColor,
                    )
                },
    )
}

private fun DrawScope.drawProportionalSlotBar(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
    primaryColor: Color,
    otherColor: Color,
    freeColor: Color,
) {
    val freeSlots = (maxSlots - ownSlots - otherSlots).coerceAtLeast(0)
    val segments = (if (ownSlots > 0) 1 else 0) + (if (otherSlots > 0) 1 else 0) + (if (freeSlots > 0) 1 else 0)
    if (segments == 0) return
    val gapPx = DishSpace.s1.toPx()
    val usableWidth = (size.width - (segments - 1) * gapPx).coerceAtLeast(0f)
    val radius = CornerRadius(BAR_CORNER_RADIUS.toPx(), BAR_CORNER_RADIUS.toPx())
    val rtl = layoutDirection == LayoutDirection.Rtl
    drawRoundRect(color = freeColor, topLeft = Offset.Zero, size = size, cornerRadius = radius)
    var x = 0f
    if (ownSlots > 0) {
        val w = usableWidth * ownSlots / maxSlots
        val left = if (rtl) size.width - x - w else x
        drawRoundRect(color = primaryColor, topLeft = Offset(left, 0f), size = Size(w, size.height), cornerRadius = radius)
        x += w + gapPx
    }
    if (otherSlots > 0) {
        val w = usableWidth * otherSlots / maxSlots
        val left = if (rtl) size.width - x - w else x
        drawRoundRect(color = otherColor, topLeft = Offset(left, 0f), size = Size(w, size.height), cornerRadius = radius)
    }
}

private const val PIP_THRESHOLD = 4
private val PIP_WIDTH = 18.dp
private val SLOT_BAR_HEIGHT = 8.dp
private val BAR_CORNER_RADIUS = 2.dp
private val PIP_BORDER_WIDTH = 1.dp
