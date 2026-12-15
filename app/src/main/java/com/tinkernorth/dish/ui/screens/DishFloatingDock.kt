// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

private val FLOATING_SCRIM_HEIGHT = 56.dp
private const val FLOATING_SCRIM_ALPHA = 0.92f

@Composable
internal fun BoxScope.FloatingDockOverlay(
    dockVisible: Boolean,
    compactHeight: Boolean,
    constrainDockWidth: Boolean,
    updateChip: DishUpdateChipUi?,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    onMeasuredHeight: (Int) -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
) {
    if (dockVisible) {
        val backgroundColor = DishTheme.colors.background
        val scrimBrush =
            remember(backgroundColor) {
                Brush.verticalGradient(
                    listOf(Color.Transparent, backgroundColor.copy(alpha = FLOATING_SCRIM_ALPHA)),
                )
            }
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(1f)
                    .fillMaxWidth()
                    .height(FLOATING_SCRIM_HEIGHT)
                    .background(scrimBrush),
        )
    }
    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .zIndex(2f)
                .fillMaxWidth()
                .onSizeChanged { size -> onMeasuredHeight(size.height) },
    ) {
        ChromeBottomDock(
            compactHeight = compactHeight,
            constrainDockWidth = constrainDockWidth,
            updateChip = updateChip,
            onOpenUpdate = onOpenUpdate,
            onDismissUpdate = onDismissUpdate,
            sessionBarContent = sessionBarContent,
        )
    }
}

@Composable
private fun ChromeBottomDock(
    compactHeight: Boolean,
    constrainDockWidth: Boolean,
    updateChip: DishUpdateChipUi?,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
) {
    val showUpdate = updateChip != null && updateChip.visible
    val horizontalPad = if (compactHeight) DishSpace.s6 else DishSpace.s10
    val verticalPad = if (compactHeight) DishSpace.s1 else DishSpace.s4
    val spacing = if (compactHeight) DishSpace.s1 else DishSpace.s4
    val baseModifier =
        if (constrainDockWidth) {
            Modifier.widthIn(max = DishLayout.floatingBarMaxWidth).fillMaxWidth()
        } else {
            Modifier.fillMaxWidth()
        }
    FloatingDockPaddingLayout(
        horizontalPad = horizontalPad,
        verticalPad = verticalPad,
        spacing = spacing,
        modifier = baseModifier,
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
 * `0 × 0` instead of reserving phantom clearance or triggering the bottom gradient scrim.
 */
@Composable
private fun FloatingDockPaddingLayout(
    horizontalPad: Dp,
    verticalPad: Dp,
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val hPadPx = horizontalPad.roundToPx()
        val vPadPx = verticalPad.roundToPx()
        val gapPx = spacing.roundToPx()
        val childMaxWidth = (constraints.maxWidth - hPadPx * 2).coerceAtLeast(0)
        val childConstraints = constraints.copy(minWidth = 0, maxWidth = childMaxWidth, minHeight = 0)
        val visible = measurables.map { it.measure(childConstraints) }.filter { it.width > 0 && it.height > 0 }
        if (visible.isEmpty()) {
            layout(0, 0) {}
        } else {
            val contentWidth = visible.maxOf { it.width }
            val layoutWidth = maxOf(constraints.minWidth, (contentWidth + hPadPx * 2).coerceAtMost(constraints.maxWidth))
            val contentHeight = visible.sumOf { it.height } + (visible.size - 1) * gapPx
            layout(layoutWidth, contentHeight + vPadPx * 2) {
                var y = vPadPx
                for (placeable in visible) {
                    val x = ((layoutWidth - placeable.width) / 2).coerceAtLeast(hPadPx)
                    placeable.placeRelative(x, y)
                    y += placeable.height + gapPx
                }
            }
        }
    }
}
