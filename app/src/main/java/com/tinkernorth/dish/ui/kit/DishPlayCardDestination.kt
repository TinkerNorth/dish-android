// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun PlayCardDestinationPillRow(
    pill: DishPlayDestinationPillUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val fill = if (pill.isCasting) colors.primaryFill else colors.controlFill
    val content = if (pill.isCasting) colors.onPrimaryFill else colors.onSurface
    val border = if (pill.isCasting) colors.primary else colors.outlineSubtle
    val ripple = remember(content) { DishColorRipple(color = content) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            modifier
                .dishMinTouchTarget()
                .dishFocusRing(shape = DishShape.chip, color = colors.primary)
                .clip(DishShape.chip)
                .drawDishSurface(shape = DishShape.chip, fillColor = fill, borderColor = border)
                .clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        DishText(
            text = pill.label,
            style = DishType.caption,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
