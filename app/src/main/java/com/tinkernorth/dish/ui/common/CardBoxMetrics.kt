// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.round

internal enum class CardLayoutMode {
    INLINE,
    STACKED,
    TWO_LINE,
}

internal data class CardMetrics(
    val mode: CardLayoutMode,
    val showTile: Boolean,
    val factsVertical: Boolean,
    val stackControllerFix: Boolean,
    val stackControllerBar: Boolean,
    val statusMaxLines: Int,
    val pcStatusMaxLines: Int,
    val sessionMaxLines: Int,
    val headerHeightDp: Int,
    val controllerHeightDp: Int,
    val pcHeightDp: Int,
    val emptyHeightDp: Int,
)

private const val SCALE_EPSILON = 1e-4f
private const val STACKED_SCALE = 1.15f
private const val PC_TWO_LINE_SCALE = 1.30f
private const val TWO_LINE_SCALE = 1.80f
private const val PC_THREE_LINE_SCALE = 2.00f

private const val NAME_SP = 16.0
private const val NAME_LINE_SP = 24.0
private const val BODY_SP = 14.0
private const val BODY_LINE_SP = 20.0
private const val CAPTION_SP = 12.0
private const val CAPTION_LINE_SP = 16.0

private const val CARD_TOP_DP = 16
private const val CARD_BOTTOM_DP = 12
private const val GAP_SM_DP = 4
private const val GAP_MD_DP = 8
private const val TILE_DP = 40.0
private const val BUTTON_MIN_DP = 40.0
private const val BUTTON_CHROME_DP = 20.0
private const val TARGET_MIN_DP = 48.0
private const val STATUS_MIN_DP = 56.0
private const val STATUS_PAD_DP = 16.0
private const val STACKED_STATUS_TOP_DP = 12.0
private const val STACKED_STATUS_BOTTOM_DP = 8.0
private const val STACKED_FACT_GAP_DP = 2.0
private const val ROW_MIN_DP = 20.0
private const val CONTROLLER_FACT_ROWS = 3
private const val ROUND_FACTOR = 1_000_000.0

private val FROM_SP = doubleArrayOf(8.0, 10.0, 12.0, 14.0, 18.0, 20.0, 24.0, 30.0, 100.0)
private val SCALE_TABLE: List<Pair<Float, DoubleArray>> =
    listOf(
        1.05f to doubleArrayOf(8.4, 10.5, 12.6, 14.8, 18.6, 20.6, 24.4, 30.0, 100.0),
        1.15f to doubleArrayOf(9.2, 11.5, 13.8, 16.4, 19.8, 21.8, 25.2, 30.0, 100.0),
        1.20f to doubleArrayOf(9.6, 12.0, 14.4, 17.2, 20.4, 22.4, 25.6, 30.0, 100.0),
        1.30f to doubleArrayOf(10.4, 13.0, 15.6, 18.8, 21.6, 23.6, 26.4, 30.0, 100.0),
        1.50f to doubleArrayOf(12.0, 15.0, 18.0, 22.0, 24.0, 26.0, 28.0, 30.0, 100.0),
        1.80f to doubleArrayOf(14.4, 18.0, 21.6, 24.4, 27.6, 30.8, 32.8, 34.8, 100.0),
        2.00f to doubleArrayOf(16.0, 20.0, 24.0, 26.0, 30.0, 34.0, 36.0, 38.0, 100.0),
    )

internal fun cardMetricsFor(fontScale: Float): CardMetrics {
    val scale = fontScale.coerceAtLeast(1f)
    val stacked = scale >= STACKED_SCALE - SCALE_EPSILON
    val twoLine = scale >= TWO_LINE_SCALE - SCALE_EPSILON
    val mode =
        when {
            twoLine -> CardLayoutMode.TWO_LINE
            stacked -> CardLayoutMode.STACKED
            else -> CardLayoutMode.INLINE
        }
    val statusLines = if (twoLine) 2 else 1
    val pcStatusLines =
        when {
            scale >= PC_THREE_LINE_SCALE - SCALE_EPSILON -> 3
            scale >= PC_TWO_LINE_SCALE - SCALE_EPSILON -> 2
            else -> statusLines
        }

    val nameLine = lineHeightDp(NAME_SP, NAME_LINE_SP, scale)
    val bodyLine = lineHeightDp(BODY_SP, BODY_LINE_SP, scale)
    val captionLine = lineHeightDp(CAPTION_SP, CAPTION_LINE_SP, scale)

    val headerH = ceilWholeDp(max(TILE_DP, nameLine + GAP_SM_DP + bodyLine))
    val buttonH = max(BUTTON_MIN_DP, bodyLine + BUTTON_CHROME_DP)
    val targetH = ceilWholeDp(max(TARGET_MIN_DP, buttonH))

    val statusH =
        if (!stacked) {
            ceilWholeDp(max(STATUS_MIN_DP, buttonH + STATUS_PAD_DP))
        } else {
            ceilWholeDp(STACKED_STATUS_TOP_DP + statusLines * bodyLine + targetH + STACKED_STATUS_BOTTOM_DP)
        }
    val pcStatusH =
        if (!stacked) {
            statusH
        } else {
            ceilWholeDp(max(STATUS_MIN_DP, STATUS_PAD_DP + pcStatusLines * bodyLine + STATUS_PAD_DP))
        }
    val factRowH =
        if (!stacked) {
            ceilWholeDp(max(ROW_MIN_DP, bodyLine))
        } else {
            ceilWholeDp(captionLine + STACKED_FACT_GAP_DP + bodyLine)
        }
    val sessionRowH =
        if (!stacked) {
            factRowH
        } else {
            ceilWholeDp(captionLine + STACKED_FACT_GAP_DP + statusLines * bodyLine)
        }
    val actionBarH = targetH * (if (twoLine) 2 else 1)
    val emptyRowH = ceilWholeDp(max(TILE_DP, statusLines * nameLine))
    val hintH = ceilWholeDp((if (stacked) 2 else 1) * captionLine)

    val controllerH =
        CARD_TOP_DP + headerH + statusH + (CONTROLLER_FACT_ROWS * factRowH + 2 * GAP_MD_DP) +
            GAP_MD_DP + actionBarH + CARD_BOTTOM_DP
    val pcH =
        CARD_TOP_DP + headerH + pcStatusH + (sessionRowH + GAP_MD_DP + factRowH) +
            GAP_MD_DP + targetH + CARD_BOTTOM_DP
    val emptyH = CARD_TOP_DP + emptyRowH + GAP_MD_DP + hintH + GAP_MD_DP + targetH + CARD_BOTTOM_DP

    return CardMetrics(
        mode = mode,
        showTile = !twoLine,
        factsVertical = stacked,
        stackControllerFix = stacked,
        stackControllerBar = twoLine,
        statusMaxLines = statusLines,
        pcStatusMaxLines = pcStatusLines,
        sessionMaxLines = statusLines,
        headerHeightDp = headerH,
        controllerHeightDp = controllerH,
        pcHeightDp = pcH,
        emptyHeightDp = emptyH,
    )
}

private fun lineHeightDp(
    sizeSp: Double,
    lineSp: Double,
    scale: Float,
): Double {
    val scaledSize = convertSpToDp(sizeSp, scale)
    return scaledSize * (lineSp / sizeSp)
}

private fun convertSpToDp(
    sp: Double,
    scale: Float,
): Double {
    if (scale <= 1f) return sp * scale
    val match =
        SCALE_TABLE.firstOrNull { kotlin.math.abs(it.first - scale) <= SCALE_EPSILON }?.second
            ?: return sp * scale
    if (sp <= FROM_SP[0]) return sp * match[0] / FROM_SP[0]
    for (i in 0 until FROM_SP.lastIndex) {
        if (sp in FROM_SP[i]..FROM_SP[i + 1]) {
            val fraction = (sp - FROM_SP[i]) / (FROM_SP[i + 1] - FROM_SP[i])
            return match[i] + fraction * (match[i + 1] - match[i])
        }
    }
    return sp
}

private fun ceilWholeDp(value: Double): Int = ceil(round(value * ROUND_FACTOR) / ROUND_FACTOR).toInt()
