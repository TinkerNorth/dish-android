// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun DishCardSupportsRow(
    label: String,
    glyphs: DishList<DishCapabilityGlyphUi>,
    fallbackText: String,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val spoken =
        remember(label, glyphs, fallbackText) {
            if (glyphs.isEmpty()) {
                "$label: $fallbackText"
            } else {
                "$label: ${glyphs.joinToString(separator = ", ", transform = DishCapabilityGlyphUi::label)}"
            }
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
    ) {
        DishText(
            text = label,
            style = DishType.caption,
            color = colors.muted,
            modifier = Modifier.width(CARD_FACT_LABEL_WIDTH),
        )
        if (glyphs.isEmpty()) {
            DishText(
                text = fallbackText,
                style = DishType.detail,
                color = colors.muted,
                modifier = Modifier.weight(1f),
            )
        } else {
            DishWrapRow(
                horizontalSpacing = DishSpace.s3,
                verticalSpacing = DishSpace.s2,
                modifier = Modifier.weight(1f),
            ) {
                glyphs.forEach { glyph ->
                    DishIcon(
                        iconRes = glyph.iconRes,
                        tint = colors.muted,
                        size = CAPABILITY_GLYPH_SIZE,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CardHeaderRow(
    @DrawableRes glyphRes: Int,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    trailingBadge: String? = null,
    trailingTone: DishTone = DishTone.MUTED,
    trailingContent: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
    muted: Boolean = false,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(DishSize.glyphXl)
                    .drawDishSurface(shape = DishShape.tile, fillColor = if (muted) colors.surfaceDim else colors.primaryFill),
        ) {
            DishIcon(
                iconRes = glyphRes,
                tint = if (muted) colors.muted else colors.primary,
                size = DishSize.glyphMd,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            DishText(
                text = title,
                style = DishType.heading,
                color = if (muted) colors.muted else colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            DishText(
                text = subtitle,
                style = DishType.caption,
                color = DishTheme.colors.muted,
                maxLines = 1,
                overflow = subtitleOverflow,
            )
        }
        if (trailingContent != null) {
            trailingContent()
        } else if (trailingBadge != null) {
            DishText(
                text = trailingBadge,
                style = DishType.monoDetail,
                color = trailingTone.foreground(colors),
            )
        }
        if (showChevron) {
            DishChevronRight(color = colors.muted)
        }
    }
}

@Composable
internal fun CardStatusSummary(
    status: DishStatusUi,
    modifier: Modifier = Modifier,
    suffix: (@Composable () -> Unit)? = null,
    fixActionLabel: String? = null,
    onFixAction: (() -> Unit)? = null,
) {
    val colors = DishTheme.colors
    DishWrapRow(
        horizontalSpacing = DishSpace.s4,
        verticalSpacing = DishSpace.s2,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishStatusMark(mark = status.mark, tone = status.tone)
            DishText(
                text = status.label,
                style = DishType.detail,
                color = status.tone.foreground(colors),
            )
        }
        if (fixActionLabel != null && onFixAction != null) {
            DishTextButton(
                text = fixActionLabel,
                onClick = onFixAction,
                modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_FIX },
            )
        }
        if (status.latencyText != null) {
            DishText(
                text = status.latencyText,
                style = DishType.monoDetail,
                color = DishTheme.colors.muted,
            )
        }
        suffix?.invoke()
        if (status.secondaryText != null) {
            DishText(
                text = status.secondaryText,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (status.showUpdateReady && status.updateReadyLabel != null) {
            DishText(
                text = status.updateReadyLabel,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
internal fun CardActionRow(
    primary: DishActionUi?,
    secondary: DishActionUi?,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    if (primary == null && secondary == null) return
    DishWrapRow(
        horizontalSpacing = DishSpace.clusterGap,
        verticalSpacing = DishSpace.s3,
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s6),
    ) {
        if (primary != null) {
            DishActionButton(
                action = primary,
                onClick = onPrimary,
                modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_PRIMARY },
            )
        }
        if (secondary != null) {
            DishActionButton(
                action = secondary,
                onClick = onSecondary,
                modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_SECONDARY },
            )
        }
    }
    val reason = primary?.takeIf { !it.enabled }?.disabledReason
    if (reason != null) {
        DishText(
            text = reason,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.padding(top = DishSpace.s2),
        )
    }
}

@Composable
internal fun DishActionButton(
    action: DishActionUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (action.filled) {
        DishPrimaryButton(
            text = action.label,
            onClick = onClick,
            enabled = action.enabled,
            iconRes = action.iconRes,
            modifier = modifier,
        )
    } else {
        DishTonalButton(
            text = action.label,
            onClick = onClick,
            enabled = action.enabled,
            iconRes = action.iconRes,
            modifier = modifier,
        )
    }
}

@Composable
internal fun Modifier.tvCardHeaderClickable(onTvClick: (() -> Unit)?): Modifier {
    if (onTvClick == null) return this
    val colors = DishTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    return this
        .defaultMinSize(minHeight = DishSize.target)
        .dishTvFocusVisual(
            interactionSource = interactionSource,
            cornerRadius = TV_CARD_HEADER_CORNER_RADIUS,
            scaleOnFocus = false,
            outsetX = TV_CARD_HEADER_OUTSET_X,
            outsetY = TV_CARD_HEADER_OUTSET_Y,
            ringCornerRadius = TV_CARD_HEADER_RING_RADIUS,
        ).clip(TvCardHeaderShape)
        .clickable(
            interactionSource = interactionSource,
            indication = ripple,
            role = Role.Button,
            onClick = onTvClick,
        )
}

private val TvCardHeaderShape = RoundedCornerShape(8.dp)
private val TV_CARD_HEADER_CORNER_RADIUS = 8.dp
private val TV_CARD_HEADER_OUTSET_X = 8.dp
private val TV_CARD_HEADER_OUTSET_Y = 4.dp
private val TV_CARD_HEADER_RING_RADIUS = 12.dp

internal val CARD_FACT_LABEL_WIDTH = 74.dp
internal val CAPABILITY_GLYPH_SIZE = 16.dp
internal const val CARD_TRAVERSAL_SUMMARY = 0f
internal const val CARD_TRAVERSAL_FIX = 1f
internal const val CARD_TRAVERSAL_PRIMARY = 2f
internal const val CARD_TRAVERSAL_SECONDARY = 3f
