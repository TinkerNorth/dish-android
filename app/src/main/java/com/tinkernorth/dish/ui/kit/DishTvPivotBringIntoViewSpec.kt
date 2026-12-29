// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

/**
 * Named immutable [BringIntoViewSpec] keeping focused Android TV items anchored at a predictable
 * pivot with guaranteed unclipped [haloMarginPx] clearance on every edge (D-108).
 */
@Immutable
internal class DishTvPivotBringIntoViewSpec(
    private val parentFraction: Float,
    private val haloMarginPx: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        if (containerSize <= 0f) return 0f
        val desiredStart =
            (containerSize * parentFraction)
                .coerceAtLeast(haloMarginPx)
                .coerceAtMost((containerSize - size - haloMarginPx).coerceAtLeast(haloMarginPx))
        val targetOffset =
            if (size + haloMarginPx * 2f >= containerSize) {
                haloMarginPx
            } else {
                desiredStart
            }
        return offset - targetOffset
    }
}

/**
 * Remembers a [DishTvPivotBringIntoViewSpec] resolved against [LocalDensity] (zero raw density math).
 * - Vertical TV `LazyColumn`: `parentFraction = 0.24f`, `haloMargin = TV_SAFE_VERTICAL` (`27 dp`).
 * - Horizontal TV `LazyRow`: `parentFraction = 0.0f`, `haloMargin = TV_HALO_GUTTER` (`16 dp`).
 */
@Composable
fun rememberTvBringIntoViewSpec(
    parentFraction: Float = 0.24f,
    haloMargin: Dp = TV_SAFE_VERTICAL,
): BringIntoViewSpec {
    val haloMarginPx = with(LocalDensity.current) { haloMargin.toPx() }
    return remember(parentFraction, haloMarginPx) {
        DishTvPivotBringIntoViewSpec(
            parentFraction = parentFraction,
            haloMarginPx = haloMarginPx,
        )
    }
}
