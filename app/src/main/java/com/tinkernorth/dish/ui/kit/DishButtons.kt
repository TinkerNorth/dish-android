// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Primary filled action button with [DishShape.control] (`10 dp`) rounded corners and an optional
 * leading `18 dp` icon (D-84.2). Backed directly by Foundation primitives with zero idle coroutines.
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
    DishButtonBase(
        text = text,
        onClick = onClick,
        containerColor = DishTheme.colors.primary,
        contentColor = DishTheme.colors.onPrimary,
        disabledContainerColor = DishTheme.colors.disabledFill,
        borderColor = null,
        shape = DishShape.control,
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        minWidth = DISH_BUTTON_MIN_WIDTH,
        focusRingColor = DishTheme.colors.onPrimary,
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
        maxLines = maxLines,
    )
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
    DishButtonBase(
        text = text,
        onClick = onClick,
        containerColor = DishTheme.colors.primaryFill,
        contentColor = DishTheme.colors.onPrimaryFill,
        disabledContainerColor = DishTheme.colors.disabledFill,
        borderColor = null,
        shape = DishShape.control,
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        minWidth = DISH_BUTTON_MIN_WIDTH,
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
        maxLines = maxLines,
    )
}

/**
 * Compact tonal icon button (`52 dp × 40 dp`, `>= 48 dp` accessible touch target) built directly on
 * Foundation primitives with [DishShape.control] corners for secondary binding-card edit actions.
 */
@Composable
fun DishTonalIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = DishTheme.colors
    val resolvedContainer = if (enabled) colors.primaryFill else colors.disabledFill
    val resolvedContent = if (enabled) colors.onPrimaryFill else colors.disabled
    val ripple = remember(resolvedContent) { DishColorRipple(color = resolvedContent) }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .dishMinTouchTarget()
                .defaultMinSize(minWidth = DISH_TONAL_ICON_BUTTON_WIDTH, minHeight = DISH_BUTTON_MIN_HEIGHT)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(shape = DishShape.control, fillColor = resolvedContainer)
                .clickable(
                    interactionSource = null,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { this.contentDescription = contentDescription },
    ) {
        DishIcon(
            iconRes = iconRes,
            tint = resolvedContent,
            size = DISH_BUTTON_ICON_SIZE,
        )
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
    DishButtonBase(
        text = text,
        onClick = onClick,
        containerColor = DishTheme.colors.surfaceDim,
        contentColor = DishTheme.colors.onSurface,
        disabledContainerColor = DishTheme.colors.disabledFill,
        borderColor = if (enabled) DishTheme.colors.outlineStrong else DishTheme.colors.outline,
        shape = DishShape.control,
        contentPadding = dishButtonContentPadding(hasIcon = iconRes != null),
        minWidth = DISH_BUTTON_MIN_WIDTH,
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
        maxLines = maxLines,
    )
}

/**
 * Text action button built on [DishButtonBase] with zero idle coroutines, `>= 48 dp` accessible
 * touch target, and ripple tinted to [contentColor].
 */
@Composable
fun DishTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = DishTheme.colors.primary,
    @DrawableRes iconRes: Int? = null,
    maxLines: Int = 1,
) {
    DishButtonBase(
        text = text,
        onClick = onClick,
        containerColor = Color.Transparent,
        contentColor = contentColor,
        disabledContainerColor = Color.Transparent,
        borderColor = null,
        shape = DishShape.control,
        contentPadding = TextButtonPadding,
        minWidth = DISH_TEXT_BUTTON_MIN_WIDTH,
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
        maxLines = maxLines,
    )
}

@Composable
private fun DishButtonBase(
    text: String,
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    disabledContainerColor: Color,
    borderColor: Color?,
    shape: Shape,
    contentPadding: PaddingValues,
    minWidth: Dp,
    modifier: Modifier = Modifier,
    focusRingColor: Color = DishTheme.colors.primary,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
    maxLines: Int = 1,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val interactionSource = if (isTv) remember { MutableInteractionSource() } else null
    val resolvedContainer = if (enabled) containerColor else disabledContainerColor
    val resolvedContent = if (enabled) contentColor else colors.disabled
    val ripple = remember(resolvedContent) { DishColorRipple(color = resolvedContent) }
    val surfaceModifier =
        if (resolvedContainer.alpha > 0f || borderColor != null) {
            Modifier.drawDishSurface(shape = shape, fillColor = resolvedContainer, borderColor = borderColor)
        } else {
            Modifier
        }
    val focusModifier =
        if (interactionSource != null) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = 10.dp,
                scaleOnFocus = true,
                ringColor = colors.primary,
            )
        } else {
            Modifier.dishFocusRing(shape = shape, color = focusRingColor)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2, Alignment.CenterHorizontally),
        modifier =
            modifier
                .dishMinTouchTarget()
                .defaultMinSize(minWidth = minWidth, minHeight = DISH_BUTTON_MIN_HEIGHT)
                .then(focusModifier)
                .clip(shape)
                .then(surfaceModifier)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(contentPadding),
    ) {
        if (iconRes != null) {
            DishIcon(
                iconRes = iconRes,
                tint = resolvedContent,
                size = DISH_BUTTON_ICON_SIZE,
            )
        }
        DishText(
            text = text,
            style = DishType.buttonLabel,
            color = resolvedContent,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Single-pass wrapping row [Layout] replacing Material/Foundation `FlowRow` on hot cards and
 * toolbars with zero `FlowLayoutOverflowState` / `FlowLayoutBuildingBlocks` / `MutableIntSet`
 * allocations.
 */
@Composable
fun DishWrapRow(
    horizontalSpacing: Dp,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp = DishSpace.s2,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable () -> Unit,
) {
    val measurePolicy =
        remember(horizontalSpacing, verticalSpacing, verticalAlignment) {
            DishWrapRowMeasurePolicy(
                horizontalSpacing = horizontalSpacing,
                verticalSpacing = verticalSpacing,
                verticalAlignment = verticalAlignment,
            )
        }
    Layout(
        content = content,
        modifier = modifier,
        measurePolicy = measurePolicy,
    )
}

/**
 * Lays out chip or button clusters in a single-pass wrapping [DishWrapRow] so items stay on one
 * row whenever width allows and wrap cleanly across narrow phones, long translations, and large
 * fonts.
 */
@Composable
fun DishResponsiveRow(
    horizontalSpacing: Dp,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp = DishSpace.s2,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable () -> Unit,
) {
    DishWrapRow(
        horizontalSpacing = horizontalSpacing,
        verticalSpacing = verticalSpacing,
        verticalAlignment = verticalAlignment,
        modifier = modifier,
        content = content,
    )
}

internal data class DishWrapRowLayoutPlan(
    val width: Int,
    val height: Int,
    val itemX: IntArray,
    val itemRow: IntArray,
    val rowY: IntArray,
    val rowHeights: IntArray,
    val rowCount: Int,
)

internal fun dishSolveWrapRow(
    itemWidths: IntArray,
    itemHeights: IntArray,
    maxWidth: Int,
    horizontalGapPx: Int,
    verticalGapPx: Int,
): DishWrapRowLayoutPlan {
    val count = itemWidths.size
    if (count == 0) {
        return DishWrapRowLayoutPlan(
            width = 0,
            height = 0,
            itemX = IntArray(0),
            itemRow = IntArray(0),
            rowY = IntArray(0),
            rowHeights = IntArray(0),
            rowCount = 0,
        )
    }
    val itemX = IntArray(count)
    val itemRow = IntArray(count)
    val rowHeights = IntArray(count)
    val rowY = IntArray(count)
    var curRow = 0
    var curX = 0
    var curRowHeight = 0
    var maxRowWidth = 0
    var curY = 0

    for (i in 0 until count) {
        val w = itemWidths[i]
        val h = itemHeights[i]
        val nextStart = if (curX == 0) 0 else curX + horizontalGapPx
        if (curX > 0 && nextStart + w > maxWidth) {
            rowHeights[curRow] = curRowHeight
            rowY[curRow] = curY
            maxRowWidth = maxOf(maxRowWidth, curX)
            curY += curRowHeight + verticalGapPx
            curRow++
            curX = 0
            curRowHeight = 0
        }
        val placedX = if (curX == 0) 0 else curX + horizontalGapPx
        itemX[i] = placedX
        itemRow[i] = curRow
        curX = placedX + w
        curRowHeight = maxOf(curRowHeight, h)
    }
    rowHeights[curRow] = curRowHeight
    rowY[curRow] = curY
    maxRowWidth = maxOf(maxRowWidth, curX)
    val totalHeight = curY + curRowHeight
    return DishWrapRowLayoutPlan(
        width = maxRowWidth,
        height = totalHeight,
        itemX = itemX,
        itemRow = itemRow,
        rowY = rowY,
        rowHeights = rowHeights,
        rowCount = curRow + 1,
    )
}

private data class DishWrapRowMeasurePolicy(
    val horizontalSpacing: Dp,
    val verticalSpacing: Dp,
    val verticalAlignment: Alignment.Vertical,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val count = measurables.size
        if (count == 0) {
            return layout(constraints.minWidth, constraints.minHeight) {}
        }
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = Array(count) { i -> measurables[i].measure(childConstraints) }
        val widths = IntArray(count) { i -> placeables[i].width }
        val heights = IntArray(count) { i -> placeables[i].height }
        val plan =
            dishSolveWrapRow(
                itemWidths = widths,
                itemHeights = heights,
                maxWidth = constraints.maxWidth,
                horizontalGapPx = horizontalSpacing.roundToPx(),
                verticalGapPx = verticalSpacing.roundToPx(),
            )
        val layoutWidth = plan.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight = plan.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        return layout(layoutWidth, layoutHeight) {
            for (i in 0 until count) {
                val p = placeables[i]
                val row = plan.itemRow[i]
                val y = plan.rowY[row] + verticalAlignment.align(p.height, plan.rowHeights[row])
                p.placeRelative(x = plan.itemX[i], y = y)
            }
        }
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

private val TextButtonPadding =
    PaddingValues(
        start = DishSpace.s6,
        top = DishSpace.s4,
        end = DishSpace.s6,
        bottom = DishSpace.s4,
    )

private val DISH_BUTTON_MIN_WIDTH = 58.dp
private val DISH_TONAL_ICON_BUTTON_WIDTH = 52.dp
private val DISH_TEXT_BUTTON_MIN_WIDTH = 48.dp
private val DISH_BUTTON_MIN_HEIGHT = 40.dp
private val DISH_BUTTON_ICON_SIZE = 18.dp
