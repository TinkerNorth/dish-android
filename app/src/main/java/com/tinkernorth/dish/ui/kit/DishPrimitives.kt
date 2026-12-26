// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColors
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/** Resolves foreground colour for this [DishTone] without composable overhead. */
fun DishTone.foreground(colors: DishColors): Color =
    when (this) {
        DishTone.PRIMARY -> colors.primary
        DishTone.SUCCESS -> colors.success
        DishTone.WARNING -> colors.warning
        DishTone.ERROR -> colors.error
        DishTone.MUTED -> colors.muted
        DishTone.ON_SURFACE -> colors.onSurface
    }

/** Resolves container fill colour for this [DishTone] without composable overhead. */
fun DishTone.fill(colors: DishColors): Color =
    when (this) {
        DishTone.PRIMARY -> colors.primaryFill
        DishTone.SUCCESS -> colors.successFill
        DishTone.WARNING -> colors.warningFill
        DishTone.ERROR -> colors.errorFill
        DishTone.MUTED -> colors.surfaceDim
        DishTone.ON_SURFACE -> colors.surfaceDim
    }

@Composable
@ReadOnlyComposable
fun DishTone.foreground(): Color = foreground(DishTheme.colors)

@Composable
@ReadOnlyComposable
fun DishTone.fill(): Color = fill(DishTheme.colors)

@Composable
fun DishEyebrow(
    text: String,
    modifier: Modifier = Modifier,
    tone: DishTone = DishTone.MUTED,
) {
    val platformLocale = LocalLocale.current.platformLocale
    val uppercased = remember(text, platformLocale) { text.uppercase(platformLocale) }
    DishText(
        text = uppercased,
        style = DishType.eyebrow,
        color = tone.foreground(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
fun DishCapabilityChip(
    label: String,
    modifier: Modifier = Modifier,
    tone: DishTone = DishTone.PRIMARY,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = DishTheme.colors
    val fgColor = tone.foreground(colors)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            modifier
                .drawDishSurface(
                    shape = DishShape.chip,
                    fillColor = tone.fill(colors),
                    borderColor = colors.outlineSubtle,
                ).padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
    ) {
        if (iconRes != null) {
            DishIcon(
                iconRes = iconRes,
                tint = fgColor,
                size = DishSize.glyphSm,
            )
        }
        DishText(
            text = label,
            style = DishType.caption,
            color = fgColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Single-node Foundation card container: zero Material 3 `Surface`, single `drawWithCache`
 * fill/band/border pass, single `.clip()` only when interactive or banded, lightweight focus ring,
 * lazy `combinedClickable` + zero-coroutine secondary click, and direct padding on the `Column`.
 */
@Composable
fun DishCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    bandTone: DishTone? = null,
    groupPosition: DishCardGroupPosition = DishCardGroupPosition.SINGLE,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val bandColor = bandTone?.foreground(colors)
    val borderColor =
        when {
            selected -> colors.primary
            bandColor != null -> bandColor
            else -> colors.outline
        }
    val borderWidth = if (selected) 2.dp else 1.dp
    val cardShape = dishCardShapeFor(groupPosition)
    val isInteractive = onClick != null || onLongClick != null
    val tvInteractionSource = if (isTv && onClick != null) remember { MutableInteractionSource() } else null
    val clipModifier = if (isInteractive || bandColor != null) Modifier.clip(cardShape) else Modifier
    val interactionModifier =
        if (tvInteractionSource != null && onClick != null) {
            Modifier.clickable(
                interactionSource = tvInteractionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
        } else {
            Modifier.dishCardInteractionModifier(
                cardShape = cardShape,
                focusColor = colors.primary,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
            )
        }
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .tvCardFocusVisual(tvInteractionSource)
                .then(clipModifier)
                .drawDishCardChrome(
                    shape = cardShape,
                    surfaceColor = colors.surface,
                    bandColor = bandColor,
                    borderColor = borderColor,
                    borderWidth = borderWidth,
                ).then(interactionModifier)
                .padding(
                    start = DishSpace.cardInset,
                    top = if (bandColor != null) DishSpace.cardInset + CARD_BAND_HEIGHT else DishSpace.cardInset,
                    end = DishSpace.cardInset,
                    bottom = DishSpace.cardInset,
                ),
        content = content,
    )
}

@Composable
private fun Modifier.dishCardInteractionModifier(
    cardShape: Shape,
    focusColor: Color,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    onLongClickLabel: String?,
): Modifier {
    val indication = LocalIndication.current
    return when {
        onClick != null && onLongClick != null ->
            this
                .dishFocusRing(shape = cardShape, color = focusColor)
                .combinedClickable(
                    interactionSource = null,
                    indication = indication,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onLongClickLabel = onLongClickLabel,
                    hapticFeedbackEnabled = true,
                ).dishSecondaryClick(onSecondaryClick = onLongClick)
        onClick != null ->
            this
                .dishFocusRing(shape = cardShape, color = focusColor)
                .clickable(
                    interactionSource = null,
                    indication = indication,
                    onClick = onClick,
                )
        onLongClick != null ->
            this
                .dishLongPressOnly(
                    onLongClick = onLongClick,
                    onLongClickLabel = onLongClickLabel,
                ).dishSecondaryClick(onSecondaryClick = onLongClick)
        else -> this
    }
}

private fun Modifier.drawDishCardChrome(
    shape: Shape,
    surfaceColor: Color,
    bandColor: Color?,
    borderColor: Color,
    borderWidth: Dp,
): Modifier =
    drawWithCache {
        val bandPx = if (bandColor != null) CARD_BAND_HEIGHT.toPx() else 0f
        val fillOutline = if (bandColor == null) shape.createOutline(size, layoutDirection, this) else null
        val strokePx = borderWidth.toPx()
        val halfStroke = strokePx / 2f
        val insetSize =
            Size(
                width = (size.width - strokePx).coerceAtLeast(0f),
                height = (size.height - strokePx).coerceAtLeast(0f),
            )
        val borderOutline = shape.createOutline(insetSize, layoutDirection, this)
        val borderStroke = Stroke(width = strokePx)
        onDrawWithContent {
            if (bandColor != null) {
                drawRect(color = bandColor, topLeft = Offset.Zero, size = Size(size.width, bandPx))
                val bodyHeight = (size.height - bandPx).coerceAtLeast(0f)
                if (bodyHeight > 0f) {
                    drawRect(color = surfaceColor, topLeft = Offset(0f, bandPx), size = Size(size.width, bodyHeight))
                }
            } else if (fillOutline != null) {
                drawOutline(outline = fillOutline, color = surfaceColor)
            }
            drawContent()
            translate(left = halfStroke, top = halfStroke) {
                drawOutline(outline = borderOutline, color = borderColor, style = borderStroke)
            }
        }
    }

/**
 * Full-width selectable radio row/card (D-82) built on a single Foundation `Row` + Canvas-native
 * [DishRadioIndicator]: zero Material 3 `Surface`, zero Material 3 `RadioButton` coroutines,
 * highlighted border/tint when selected, and `>= 56 dp` touch target.
 */
@Composable
fun DishSelectableRadioRow(
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val borderColor = if (enabled && selected) colors.primary else colors.outline
    val borderWidth = if (enabled && selected) SELECTED_BORDER_WIDTH else 1.dp
    val backgroundColor =
        when {
            !enabled -> colors.surfaceDim
            selected -> colors.primaryFill
            else -> colors.surface
        }
    val tvInteractionSource = if (isTv && enabled) remember { MutableInteractionSource() } else null
    val innerFocusModifier =
        if (enabled && tvInteractionSource == null) Modifier.dishFocusRing(shape = DishShape.card, color = colors.primary) else Modifier
    val haptics = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .fillMaxWidth()
                .tvCardFocusVisual(tvInteractionSource)
                .clip(DishShape.card)
                .drawDishCardChrome(
                    shape = DishShape.card,
                    surfaceColor = backgroundColor,
                    bandColor = null,
                    borderColor = borderColor,
                    borderWidth = borderWidth,
                ).then(innerFocusModifier)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    interactionSource = tvInteractionSource,
                    indication = LocalIndication.current,
                    role = Role.RadioButton,
                    onClick = {
                        haptics.dishInvokeWithHaptic(
                            type = HapticFeedbackType.SegmentTick,
                            shouldPerform = !selected,
                            action = onSelect,
                        )
                    },
                ).defaultMinSize(minHeight = RADIO_ROW_MIN_HEIGHT)
                .padding(horizontal = DishSpace.cardInset, vertical = DishSpace.cardInsetDense),
    ) {
        DishRadioIndicator(
            selected = selected,
            activeColor = if (enabled) colors.primary else colors.disabled,
            inactiveColor = if (enabled) colors.muted else colors.disabled,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s1),
            modifier = Modifier.weight(1f),
            content = content,
        )
        trailing?.invoke()
    }
}

private val RADIO_ROW_MIN_HEIGHT = 56.dp
private val SELECTED_BORDER_WIDTH = 1.5.dp
private val CARD_BAND_HEIGHT = 3.dp
