// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.res.Resources
import com.tinkernorth.dish.R

internal enum class CardLayoutTier {
    INLINE,
    STACKED,
    TWO_LINE,
}

private const val STACKED_BODY_DP = 16f
private const val PC_TWO_LINE_BODY_DP = 18f
private const val TWO_LINE_BODY_DP = 24f
private const val PC_THREE_LINE_BODY_DP = 25.5f

private const val PC_STATUS_LINES_DEFAULT = 1
private const val PC_STATUS_LINES_MEDIUM = 2
private const val PC_STATUS_LINES_LARGE = 3

internal fun scaledBodyTextDp(resources: Resources): Float {
    val bodyPx = resources.getDimension(R.dimen.text_body_lg)
    val density = resources.displayMetrics.density
    return if (density > 0f) bodyPx / density else 0f
}

internal fun cardLayoutTierFor(scaledBodyDp: Float): CardLayoutTier =
    when {
        scaledBodyDp >= TWO_LINE_BODY_DP -> CardLayoutTier.TWO_LINE
        scaledBodyDp >= STACKED_BODY_DP -> CardLayoutTier.STACKED
        else -> CardLayoutTier.INLINE
    }

internal fun pcStatusLinesFor(scaledBodyDp: Float): Int =
    when {
        scaledBodyDp >= PC_THREE_LINE_BODY_DP -> PC_STATUS_LINES_LARGE
        scaledBodyDp >= PC_TWO_LINE_BODY_DP -> PC_STATUS_LINES_MEDIUM
        else -> PC_STATUS_LINES_DEFAULT
    }
