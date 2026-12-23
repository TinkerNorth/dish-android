// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishFloatingShadow

/** Reserve a readable headline, its dismiss target and any page action before pinning the update. */
@Composable
internal fun dishCompactUpdateFits(
    title: String,
    style: TextStyle,
    hasPageAction: Boolean = false,
): Boolean {
    val metrics = currentDishWindowMetrics()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val horizontalBars = safe.getLeft(density, direction) + safe.getRight(density, direction)
    val titleWidth = rememberTextMeasurer().measure(title, style = style, maxLines = 1).size.width
    val content = dishDetailPaneMaxWidth(metrics) - metrics.pageInset * 2
    val headline = DishSize.target * 2
    val actions = if (hasPageAction) DishSize.target * 2 else DishSize.target
    return with(density) {
        val available = content.roundToPx() - horizontalBars - titleWidth - DishSpace.s4.roundToPx()
        available >= (headline + actions).roundToPx()
    }
}

/**
 * Update notice chip (GitHub flavor only; store flavors never supply a visible [DishUpdateChipUi]).
 * In `CompactHeight`, folds into a slim single-row header pill (`compact = true`) so it consumes
 * zero non-scrolling docked vertical chrome (D-080 Law 2).
 */
@Composable
fun DishUpdateChip(
    ui: DishUpdateChipUi?,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (ui == null || !ui.visible) return
    if (compact) {
        CompactUpdatePill(
            ui = ui,
            dismissDescription = dismissDescription,
            onOpenUpdate = onOpenUpdate,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    } else {
        RegularUpdateChip(
            ui = ui,
            dismissDescription = dismissDescription,
            onOpenUpdate = onOpenUpdate,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    }
}

@Composable
private fun RegularUpdateChip(
    ui: DishUpdateChipUi,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val floatingShadow = dishFloatingShadow(colors)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .shadow(
                    elevation = floatingShadow.offsetY,
                    shape = DishShape.floating,
                    clip = false,
                    ambientColor = floatingShadow.color,
                    spotColor = floatingShadow.color,
                ).clip(DishShape.floating)
                .drawDishSurface(
                    shape = DishShape.floating,
                    fillColor = colors.surfaceFloating,
                    borderColor = colors.outlineStrong,
                ),
    ) {
        RegularUpdateHeadlineButton(
            ui = ui,
            onOpenUpdate = onOpenUpdate,
            modifier = Modifier.weight(1f),
        )
        if (ui.dismissible) {
            DishTooltip(text = dismissDescription) {
                DishIconButton(
                    iconRes = R.drawable.ic_close,
                    contentDescription = dismissDescription,
                    tint = colors.muted,
                    onClick = onDismiss,
                    modifier = Modifier.padding(end = DishSpace.s2),
                )
            }
        }
    }
}

@Composable
private fun RegularUpdateHeadlineButton(
    ui: DishUpdateChipUi,
    onOpenUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.Center,
        modifier =
            modifier
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.floating, color = colors.primary)
                .clip(DishShape.floating)
                .clickable(
                    interactionSource = null,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onOpenUpdate,
                ).padding(
                    start = DishSpace.s6,
                    top = DishSpace.s4,
                    end = if (ui.dismissible) DishSpace.s2 else DishSpace.s6,
                    bottom = DishSpace.s4,
                ),
    ) {
        DishText(text = ui.headline, style = DishType.detail, color = colors.onSurface)
        if (ui.detail.isNotBlank()) {
            DishText(text = ui.detail, style = DishType.caption, color = colors.muted)
        }
    }
}

@Composable
private fun CompactUpdatePill(
    ui: DishUpdateChipUi,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier.drawCompactPillChrome(
                fillColor = colors.primaryFill,
                borderColor = colors.outline,
            ),
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .dishMinTouchTarget()
                    .defaultMinSize(minHeight = COMPACT_UPDATE_PILL_HEIGHT)
                    .dishFocusRing(shape = DishShape.pill, color = colors.primary)
                    .clip(DishShape.pill)
                    .clickable(
                        interactionSource = null,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = onOpenUpdate,
                    ).padding(
                        start = DishSpace.s5,
                        end = if (ui.dismissible) DishSpace.s2 else DishSpace.s5,
                        top = DishSpace.s2,
                        bottom = DishSpace.s2,
                    ),
        ) {
            DishText(
                text = ui.headline,
                style = DishType.caption,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (ui.dismissible) {
            CompactUpdateDismissButton(
                dismissDescription = dismissDescription,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun CompactUpdateDismissButton(
    dismissDescription: String,
    onDismiss: () -> Unit,
) {
    val colors = DishTheme.colors
    val dismissRipple = remember(colors.muted) { DishColorRipple(color = colors.muted) }
    DishTooltip(text = dismissDescription) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .dishMinTouchTarget()
                    .size(COMPACT_DISMISS_VISUAL_SIZE)
                    .dishFocusRing(shape = CircleShape, color = colors.primary)
                    .clip(CircleShape)
                    .semantics(mergeDescendants = true) {
                        this.contentDescription = dismissDescription
                    }.clickable(
                        interactionSource = null,
                        indication = dismissRipple,
                        role = Role.Button,
                        onClick = onDismiss,
                    ),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_close,
                tint = colors.muted,
                size = DishSize.glyphSm,
                contentDescription = null,
            )
        }
    }
}

private fun Modifier.drawCompactPillChrome(
    fillColor: Color,
    borderColor: Color,
): Modifier =
    drawWithCache {
        val touchPx = DishSize.target.roundToPx()
        val pillPx = COMPACT_UPDATE_PILL_HEIGHT.toPx()
        val visualH = if (size.height <= touchPx && pillPx < size.height) pillPx else size.height
        val topY = (size.height - visualH) / 2f
        val strokePx = 1.dp.toPx()
        val halfStroke = strokePx / 2f
        val fillRadius = CornerRadius(visualH / 2f, visualH / 2f)
        val borderH = (visualH - strokePx).coerceAtLeast(0f)
        val borderW = (size.width - strokePx).coerceAtLeast(0f)
        val borderRadius = CornerRadius(borderH / 2f, borderH / 2f)
        val stroke = Stroke(width = strokePx)
        onDrawBehind {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(0f, topY),
                size = Size(size.width, visualH),
                cornerRadius = fillRadius,
            )
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, topY + halfStroke),
                size = Size(borderW, borderH),
                cornerRadius = borderRadius,
                style = stroke,
            )
        }
    }

private val COMPACT_UPDATE_PILL_HEIGHT = 40.dp
private val COMPACT_DISMISS_VISUAL_SIZE = 32.dp
