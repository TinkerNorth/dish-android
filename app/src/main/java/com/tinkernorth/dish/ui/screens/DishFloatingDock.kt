// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

private val FLOATING_SCRIM_HEIGHT = 56.dp
private const val FLOATING_SCRIM_ALPHA = 0.92f

/**
 * Floating bottom dock hosting optional [DishUpdateChip] and live [sessionBarContent] above the
 * active list without reserving height when idle (`0 × 0`). The `56 dp` bottom gradient scrim is
 * drawn directly inside [FloatingDockPaddingLayout]'s `drawBehind` so it appears on the exact same
 * frame as visible dock content with zero extra `Box`, zero `zIndex`, and zero frame-1 flash.
 */
@Composable
internal fun FloatingDockOverlay(
    compactHeight: Boolean,
    constrainDockWidth: Boolean,
    updateChip: DishUpdateChipUi?,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = DishTheme.colors.background
    val scrimBrush =
        remember(backgroundColor) {
            Brush.verticalGradient(
                listOf(Color.Transparent, backgroundColor.copy(alpha = FLOATING_SCRIM_ALPHA)),
            )
        }
    val showUpdate = updateChip != null && updateChip.visible
    val horizontalPad = if (compactHeight) DishSpace.s6 else DishSpace.s10
    val verticalPad = if (compactHeight) DishSpace.s1 else DishSpace.s4
    val spacing = if (compactHeight) DishSpace.s1 else DishSpace.s4
    val maxChildWidth = if (constrainDockWidth) DishLayout.floatingBarMaxWidth else Dp.Unspecified
    FloatingDockPaddingLayout(
        horizontalPad = horizontalPad,
        verticalPad = verticalPad,
        spacing = spacing,
        maxChildWidth = maxChildWidth,
        scrimBrush = scrimBrush,
        modifier = modifier.fillMaxWidth(),
    ) {
        if (showUpdate) {
            DishUpdateChip(
                ui = updateChip,
                dismissDescription = stringResource(id = R.string.update_pill_dismiss),
                onOpenUpdate = onOpenUpdate,
                onDismiss = onDismissUpdate,
            )
        }
        sessionBarContent(compactHeight)
    }
}

/**
 * Measures dock children without outer padding so an empty idle dock (`S0`) collapses cleanly to
 * `0 × 0` instead of reserving phantom clearance or drawing the bottom gradient scrim.
 */
@Composable
private fun FloatingDockPaddingLayout(
    horizontalPad: Dp,
    verticalPad: Dp,
    spacing: Dp,
    maxChildWidth: Dp,
    scrimBrush: Brush,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(
        content = content,
        modifier =
            modifier.drawBehind {
                if (size.height > 0f && size.width > 0f) {
                    val scrimHeight = minOf(size.height, FLOATING_SCRIM_HEIGHT.toPx())
                    val topOffset = size.height - scrimHeight
                    withTransform({ translate(top = topOffset) }) {
                        drawRect(brush = scrimBrush, size = Size(size.width, scrimHeight))
                    }
                }
            },
    ) { measurables, constraints ->
        val hPadPx = horizontalPad.roundToPx()
        val vPadPx = verticalPad.roundToPx()
        val gapPx = spacing.roundToPx()
        val boundedMax =
            if (maxChildWidth.isSpecified) {
                minOf(constraints.maxWidth, maxChildWidth.roundToPx())
            } else {
                constraints.maxWidth
            }
        val childMaxWidth = (boundedMax - hPadPx * 2).coerceAtLeast(0)
        val childConstraints = constraints.copy(minWidth = 0, maxWidth = childMaxWidth, minHeight = 0)
        val visible = measurables.map { it.measure(childConstraints) }.filter { it.width > 0 && it.height > 0 }
        if (visible.isEmpty()) {
            layout(0, 0) {}
        } else {
            val contentWidth = visible.maxOf { it.width }
            val layoutWidth = maxOf(constraints.minWidth, maxOf(constraints.maxWidth, contentWidth + hPadPx * 2))
            val resolvedWidth = layoutWidth.coerceAtMost(constraints.maxWidth)
            val contentHeight = visible.sumOf { it.height } + (visible.size - 1) * gapPx
            layout(resolvedWidth, contentHeight + vPadPx * 2) {
                var y = vPadPx
                for (placeable in visible) {
                    val x = ((resolvedWidth - placeable.width) / 2).coerceAtLeast(hPadPx)
                    placeable.placeRelative(x, y)
                    y += placeable.height + gapPx
                }
            }
        }
    }
}
