// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

/**
 * Primary filled action button with [DishShape.control] (`10 dp`) rounded corners and an optional
 * leading `18 dp` icon (D-84.2).
 */
@Composable
fun DishPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
    maxLines: Int = 1,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = DishShape.control,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = DishTheme.colors.primary,
                contentColor = DishTheme.colors.onPrimary,
                disabledContainerColor = DishTheme.colors.disabledFill,
                disabledContentColor = DishTheme.colors.disabled,
            ),
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        modifier = modifier.defaultMinSize(minHeight = DISH_BUTTON_MIN_HEIGHT),
    ) {
        DishButtonLabel(text = text, iconRes = iconRes, maxLines = maxLines)
    }
}

/**
 * Tonal action button for prominent toolbar and page actions using [DishShape.control] (`10 dp`)
 * rounded corners and an optional leading `18 dp` icon (D-84.2).
 */
@Composable
fun DishTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
    maxLines: Int = 1,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = DishShape.control,
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = DishTheme.colors.primaryFill,
                contentColor = DishTheme.colors.onPrimaryFill,
                disabledContainerColor = DishTheme.colors.disabledFill,
                disabledContentColor = DishTheme.colors.disabled,
            ),
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        modifier = modifier.defaultMinSize(minHeight = DISH_BUTTON_MIN_HEIGHT),
    ) {
        DishButtonLabel(text = text, iconRes = iconRes, maxLines = maxLines)
    }
}

/**
 * Secondary outlined button with `surfaceDim` fill, `outlineStrong` stroke, `onSurface` ink, and
 * [DishShape.control] (`10 dp`) rounded corners so buttons stay distinct from status pills (D-84.2).
 */
@Composable
fun DishSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
    maxLines: Int = 1,
) {
    val borderColor = if (enabled) DishTheme.colors.outlineStrong else DishTheme.colors.outline
    val border = remember(borderColor) { BorderStroke(width = 1.dp, color = borderColor) }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = DishShape.control,
        colors =
            ButtonDefaults.outlinedButtonColors(
                containerColor = DishTheme.colors.surfaceDim,
                contentColor = DishTheme.colors.onSurface,
                disabledContainerColor = DishTheme.colors.disabledFill,
                disabledContentColor = DishTheme.colors.disabled,
            ),
        border = border,
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        modifier = modifier.defaultMinSize(minHeight = DISH_BUTTON_MIN_HEIGHT),
    ) {
        DishButtonLabel(text = text, iconRes = iconRes, maxLines = maxLines)
    }
}

@Composable
private fun DishButtonLabel(
    text: String,
    @DrawableRes iconRes: Int?,
    maxLines: Int,
) {
    if (iconRes != null) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            modifier = Modifier.size(DISH_BUTTON_ICON_SIZE),
        )
        Spacer(modifier = Modifier.width(DishSpace.s2))
    }
    Text(text = text, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/**
 * Lays out chip or button clusters in a single-pass wrapping [FlowRow] so items stay on one row
 * whenever width allows and wrap cleanly across narrow phones, long translations, and large fonts.
 */
@Composable
fun DishResponsiveRow(
    horizontalSpacing: Dp,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp = DishSpace.s2,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = verticalAlignment,
        modifier = modifier,
    ) {
        content()
    }
}

private fun dishButtonContentPadding(hasIcon: Boolean): PaddingValues = if (hasIcon) ButtonPaddingWithIcon else ButtonPaddingDefault

private val ButtonPaddingDefault =
    PaddingValues(
        start = DishSpace.s8,
        top = DishSpace.s4,
        end = DishSpace.s8,
        bottom = DishSpace.s4,
    )

private val ButtonPaddingWithIcon =
    PaddingValues(
        start = DishSpace.s6,
        top = DishSpace.s4,
        end = DishSpace.s8,
        bottom = DishSpace.s4,
    )

private val DISH_BUTTON_MIN_HEIGHT = 40.dp
private val DISH_BUTTON_ICON_SIZE = 18.dp
