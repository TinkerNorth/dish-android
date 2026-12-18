// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Material 3 [TooltipBox] + [PlainTooltip] styled with Dish's floating surface tokens for
 * icon-only controls (`Back`, `Dismiss update`, `VerticalDragHandle`, `MicLivePill`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DishTooltip(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(positioning = TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip(
                shape = DishShape.chip,
                containerColor = DishTheme.colors.surfaceFloating,
                contentColor = DishTheme.colors.onSurface,
            ) {
                Text(
                    text = text,
                    style = DishType.caption,
                    color = DishTheme.colors.onSurface,
                )
            }
        },
        state = rememberTooltipState(),
        modifier = modifier,
        content = content,
    )
}
