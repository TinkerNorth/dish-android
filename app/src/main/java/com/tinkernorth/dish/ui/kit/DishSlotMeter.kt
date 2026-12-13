// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishTabular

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
            style = DishType.monoDetail.dishTabular(),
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
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s1)) {
        for (i in 0 until maxSlots) {
            val fill =
                when {
                    i < ownSlots -> DishTheme.colors.primary
                    i < ownSlots + otherSlots -> DishTheme.colors.mutedStrong
                    else -> DishTheme.colors.surfaceDim
                }
            Box(
                modifier =
                    Modifier
                        .width(18.dp)
                        .height(8.dp)
                        .clip(DishShape.bar)
                        .background(fill)
                        .border(1.dp, DishTheme.colors.outlineSubtle, DishShape.bar),
            )
        }
    }
}

@Composable
private fun ProportionalSlotBar(
    ownSlots: Int,
    otherSlots: Int,
    maxSlots: Int,
    modifier: Modifier = Modifier,
) {
    val freeSlots = (maxSlots - ownSlots - otherSlots).coerceAtLeast(0)
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s1),
        modifier =
            modifier
                .height(8.dp)
                .clip(DishShape.bar)
                .background(DishTheme.colors.surfaceDim),
    ) {
        if (ownSlots > 0) {
            Box(
                modifier =
                    Modifier
                        .weight(ownSlots.toFloat())
                        .fillMaxHeight()
                        .background(DishTheme.colors.primary),
            )
        }
        if (otherSlots > 0) {
            Box(
                modifier =
                    Modifier
                        .weight(otherSlots.toFloat())
                        .fillMaxHeight()
                        .background(DishTheme.colors.mutedStrong),
            )
        }
        if (freeSlots > 0) {
            Box(
                modifier =
                    Modifier
                        .weight(freeSlots.toFloat())
                        .fillMaxHeight()
                        .background(DishTheme.colors.surfaceDim),
            )
        }
    }
}

private const val PIP_THRESHOLD = 4
