// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

/**
 * Computes the effective detail-pane container width for a screen rendered inside Dish's
 * adaptive list/detail layout, accounting for the `80 dp` navigation rail and `380 dp` list pane
 * in two-pane mode so nested controls wrap cleanly on split-pane tablets.
 */
fun dishDetailPaneMaxWidth(metrics: DishWindowMetrics): Dp {
    val contentWidth =
        if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
            (metrics.width - NAVIGATION_RAIL_WIDTH).coerceAtLeast(0.dp)
        } else {
            metrics.width
        }
    if (!metrics.supportsTwoPane) return minOf(contentWidth, DishLayout.contentMaxReading)
    return (contentWidth - DISH_LIST_PANE_PREFERRED_WIDTH - DishSpace.s4)
        .coerceAtLeast(0.dp)
        .coerceAtMost(DishLayout.contentMaxReading)
}

/**
 * Estimates available inner width for [DishSegmentedChoice] from the owning container's max width
 * (e.g., split-pane detail width, `DishLayout.sheetMaxWidth` modal sheet, or single-pane reading
 * column) rather than full window width so `en-XA` and `200%` text wrap cleanly everywhere.
 */
fun dishSegmentedAvailableWidthDp(
    metrics: DishWindowMetrics,
    maxContainerWidth: Dp? = null,
    horizontalChromeInset: Dp? = null,
): Float {
    val contentWidth =
        if (maxContainerWidth != null) {
            minOf(metrics.width, maxContainerWidth)
        } else if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
            minOf((metrics.width - NAVIGATION_RAIL_WIDTH).coerceAtLeast(0.dp), DishLayout.contentMaxReading)
        } else {
            minOf(metrics.width, DishLayout.contentMaxReading)
        }
    val inset = horizontalChromeInset ?: (metrics.pageInset * 2 + DishSpace.cardInset * 2)
    return (contentWidth - inset).value.coerceAtLeast(0f)
}

/**
 * Pure width and font-scale fallback policy for [DishSegmentedChoice]: uses Material 3
 * [SingleChoiceSegmentedButtonRow] for 2–3 short options when width and font scale comfortably
 * hold every segment without clipping, and automatically wraps into [FilterChip]s for `4+`
 * options, long pseudo-localized (`en-XA`) labels, or large (`>= 1.5x` / `200%`) font scales.
 */
fun dishShouldWrapSegmentedChoice(
    optionCount: Int,
    maxLabelChars: Int,
    availableWidthDp: Float,
    fontScale: Float,
): Boolean {
    if (optionCount !in MIN_SEGMENT_OPTIONS..MAX_SEGMENT_OPTIONS) return true
    if (fontScale >= WRAP_FONT_SCALE_THRESHOLD) return true
    val estimatedSegmentWidth = maxLabelChars.coerceAtLeast(1) * CHAR_WIDTH_DP_ESTIMATE * fontScale.coerceAtLeast(1f) + SEGMENT_CHROME_DP
    return estimatedSegmentWidth * optionCount > availableWidthDp
}

/**
 * Material 3 [SingleChoiceSegmentedButtonRow] + [SegmentedButton] for compact 2–3 option picks
 * with automatic wrap fallback to [FilterChip]s under narrow container widths, `en-XA` expansion,
 * or large font scales, plus tactile [androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick].
 */
@Composable
fun <T> DishSegmentedChoice(
    options: List<DishSegmentOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxContainerWidth: Dp? = null,
    horizontalChromeInset: Dp? = null,
) {
    if (options.isEmpty()) return
    val metrics = currentDishWindowMetrics()
    val fontScale = LocalDensity.current.fontScale
    val haptics = LocalHapticFeedback.current
    val maxChars = remember(options) { options.maxOfOrNull { it.label.length } ?: 0 }
    val availableWidthDp =
        dishSegmentedAvailableWidthDp(
            metrics = metrics,
            maxContainerWidth = maxContainerWidth,
            horizontalChromeInset = horizontalChromeInset,
        )
    val shouldWrap =
        dishShouldWrapSegmentedChoice(
            optionCount = options.size,
            maxLabelChars = maxChars,
            availableWidthDp = availableWidthDp,
            fontScale = fontScale,
        )
    if (shouldWrap) {
        SegmentedChoiceWrappedRow(
            options = options,
            selected = selected,
            enabled = enabled,
            haptics = haptics,
            onSelect = onSelect,
            modifier = modifier,
        )
    } else {
        SegmentedChoiceButtonsRow(
            options = options,
            selected = selected,
            enabled = enabled,
            haptics = haptics,
            onSelect = onSelect,
            modifier = modifier,
        )
    }
}

@Composable
private fun <T> SegmentedChoiceWrappedRow(
    options: List<DishSegmentOption<T>>,
    selected: T,
    enabled: Boolean,
    haptics: HapticFeedback,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = modifier) {
        for (option in options) {
            FilterChip(
                selected = option.value == selected,
                enabled = enabled,
                onClick = { selectOptionWithHaptic(option.value, selected, onSelect, haptics::dishSegmentTick) },
                label = { Text(text = option.label) },
            )
        }
    }
}

@Composable
private fun <T> SegmentedChoiceButtonsRow(
    options: List<DishSegmentOption<T>>,
    selected: T,
    enabled: Boolean,
    haptics: HapticFeedback,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (enabled) DishTheme.colors.outlineStrong else DishTheme.colors.outline
    val border = remember(borderColor) { BorderStroke(width = 1.dp, color = borderColor) }
    val colors =
        SegmentedButtonDefaults.colors(
            activeContainerColor = DishTheme.colors.primaryFill,
            activeContentColor = DishTheme.colors.onPrimaryFill,
            activeBorderColor = borderColor,
            inactiveContainerColor = DishTheme.colors.surfaceDim,
            inactiveContentColor = DishTheme.colors.onSurface,
            inactiveBorderColor = borderColor,
            disabledActiveContainerColor = DishTheme.colors.disabledFill,
            disabledActiveContentColor = DishTheme.colors.disabled,
            disabledInactiveContainerColor = DishTheme.colors.disabledFill,
            disabledInactiveContentColor = DishTheme.colors.disabled,
        )
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option.value == selected,
                onClick = { selectOptionWithHaptic(option.value, selected, onSelect, haptics::dishSegmentTick) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                enabled = enabled,
                colors = colors,
                border = border,
                label = { Text(text = option.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

private fun <T> selectOptionWithHaptic(
    next: T,
    current: T,
    onSelect: (T) -> Unit,
    tick: () -> Unit,
) {
    if (next != current) {
        tick()
        onSelect(next)
    }
}

private val NAVIGATION_RAIL_WIDTH = 80.dp
private const val MIN_SEGMENT_OPTIONS = 2
private const val MAX_SEGMENT_OPTIONS = 3
private const val WRAP_FONT_SCALE_THRESHOLD = 1.5f
private const val CHAR_WIDTH_DP_ESTIMATE = 8.5f
private const val SEGMENT_CHROME_DP = 44f
