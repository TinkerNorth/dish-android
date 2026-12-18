// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
fun DishTone.foreground(): Color =
    when (this) {
        DishTone.PRIMARY -> DishTheme.colors.primary
        DishTone.SUCCESS -> DishTheme.colors.success
        DishTone.WARNING -> DishTheme.colors.warning
        DishTone.ERROR -> DishTheme.colors.error
        DishTone.MUTED -> DishTheme.colors.muted
        DishTone.ON_SURFACE -> DishTheme.colors.onSurface
    }

@Composable
fun DishTone.fill(): Color =
    when (this) {
        DishTone.PRIMARY -> DishTheme.colors.primaryFill
        DishTone.SUCCESS -> DishTheme.colors.successFill
        DishTone.WARNING -> DishTheme.colors.warningFill
        DishTone.ERROR -> DishTheme.colors.errorFill
        DishTone.MUTED -> DishTheme.colors.surfaceDim
        DishTone.ON_SURFACE -> DishTheme.colors.surfaceDim
    }

@Composable
fun DishStatusDot(
    tone: DishTone,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .size(DishSize.statusDot)
                .clip(CircleShape)
                .background(tone.foreground()),
    )
}

@Composable
fun DishStatusMark(
    mark: DishMarkKind,
    tone: DishTone,
    modifier: Modifier = Modifier,
) {
    val color = tone.foreground()
    when (mark) {
        DishMarkKind.SPINNER ->
            CircularProgressIndicator(
                modifier = modifier.size(DishSize.glyphSm),
                color = color,
                strokeWidth = 2.dp,
            )
        DishMarkKind.DOT -> DishStatusDot(tone = tone, modifier = modifier)
        else ->
            Icon(
                painter = painterResource(id = statusMarkDrawable(mark)),
                contentDescription = null,
                tint = color,
                modifier = modifier.size(DishSize.glyphSm),
            )
    }
}

@DrawableRes
private fun statusMarkDrawable(mark: DishMarkKind): Int =
    when (mark) {
        DishMarkKind.DOT, DishMarkKind.SPINNER -> R.drawable.ic_mark_dot
        DishMarkKind.RING -> R.drawable.ic_mark_ring
        DishMarkKind.TRIANGLE -> R.drawable.ic_mark_triangle
        DishMarkKind.CROSS -> R.drawable.ic_mark_cross
        DishMarkKind.DASH -> R.drawable.ic_mark_dash
    }

@Composable
fun DishEyebrow(
    text: String,
    modifier: Modifier = Modifier,
    tone: DishTone = DishTone.MUTED,
) {
    val platformLocale = LocalLocale.current.platformLocale
    val uppercased = remember(text, platformLocale) { text.uppercase(platformLocale) }
    Text(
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            modifier
                .clip(DishShape.chip)
                .background(tone.fill())
                .border(1.dp, DishTheme.colors.outlineSubtle, DishShape.chip)
                .padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = tone.foreground(),
                modifier = Modifier.size(DishSize.glyphSm),
            )
        }
        Text(
            text = label,
            style = DishType.caption,
            color = tone.foreground(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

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
    val borderColor =
        when {
            selected -> DishTheme.colors.primary
            bandTone != null -> bandTone.foreground()
            else -> DishTheme.colors.outline
        }
    val borderWidth = if (selected) 2.dp else 1.dp
    val border = remember(borderWidth, borderColor) { BorderStroke(borderWidth, borderColor) }
    val cardShape = dishCardShapeFor(groupPosition)
    val haptics = LocalHapticFeedback.current
    if (onLongClick != null) {
        val triggerLongClick = { haptics.dishInvokeWithHaptic(HapticFeedbackType.LongPress, action = onLongClick) }
        Surface(
            shape = cardShape,
            color = DishTheme.colors.surface,
            border = border,
            modifier =
                modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .secondaryClickPointer(onSecondaryClick = triggerLongClick)
                    .combinedClickable(
                        onClick = onClick ?: {},
                        onLongClick = triggerLongClick,
                        onLongClickLabel = onLongClickLabel,
                        hapticFeedbackEnabled = false,
                    ),
        ) {
            DishCardBody(bandTone = bandTone, content = content)
        }
    } else if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = cardShape,
            color = DishTheme.colors.surface,
            border = border,
            modifier = modifier.fillMaxWidth(),
        ) {
            DishCardBody(bandTone = bandTone, content = content)
        }
    } else {
        Surface(
            shape = cardShape,
            color = DishTheme.colors.surface,
            border = border,
            modifier = modifier.fillMaxWidth(),
        ) {
            DishCardBody(bandTone = bandTone, content = content)
        }
    }
}

@Composable
private fun DishCardBody(
    bandTone: DishTone?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val bandColor = bandTone?.foreground()
    val bandModifier =
        if (bandColor != null) {
            Modifier.drawBehind { drawRect(color = bandColor, size = Size(size.width, CARD_BAND_HEIGHT.toPx())) }
        } else {
            Modifier
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(bandModifier)
                .padding(
                    start = DishSpace.cardInset,
                    top = if (bandColor != null) DishSpace.cardInset + CARD_BAND_HEIGHT else DishSpace.cardInset,
                    end = DishSpace.cardInset,
                    bottom = DishSpace.cardInset,
                ),
        content = content,
    )
}

/**
 * Full-width selectable radio row/card (D-82) with leading Material 3 radio button, highlighted
 * border and tint when selected, and unmistakable `>= 56 dp` touch target.
 */
@Composable
fun DishSelectableRadioRow(
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val borderColor = if (selected) DishTheme.colors.primary else DishTheme.colors.outline
    val borderWidth = if (selected) SELECTED_BORDER_WIDTH else 1.dp
    val border = remember(borderWidth, borderColor) { BorderStroke(borderWidth, borderColor) }
    val backgroundColor = if (selected) DishTheme.colors.primaryFill else DishTheme.colors.surface
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = DishShape.card,
        color = backgroundColor,
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = selected,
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
            RadioButton(selected = selected, onClick = null)
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s1),
                modifier = Modifier.weight(1f),
                content = content,
            )
            trailing?.invoke()
        }
    }
}

private val RADIO_ROW_MIN_HEIGHT = 56.dp
private val SELECTED_BORDER_WIDTH = 1.5.dp
private val CARD_BAND_HEIGHT = 3.dp
