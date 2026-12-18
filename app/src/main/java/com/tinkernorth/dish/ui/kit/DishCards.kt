// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishTabular

@Composable
fun DishControllerCard(
    ui: DishControllerCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    onFixAction: () -> Unit,
    modifier: Modifier = Modifier,
    menuItems: List<DishCardMenuItem> = emptyList(),
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasMenu = menuItems.isNotEmpty()
    val openMenu: (() -> Unit)? = if (hasMenu) ({ menuExpanded = true }) else null
    Box(modifier = modifier.fillMaxWidth().semantics { isTraversalGroup = true }) {
        DishCard(
            selected = ui.selected,
            bandTone = if (ui.status.banded) ui.status.tone else null,
            onClick = onOpenDetail,
            onLongClick = openMenu,
            onLongClickLabel = menuActionLabel,
        ) {
            ControllerCardSummary(ui = ui)
            if (ui.fixActionLabel != null) {
                TextButton(
                    onClick = onFixAction,
                    modifier = Modifier.semantics { traversalIndex = TRAVERSAL_PRIMARY },
                ) {
                    Text(text = ui.fixActionLabel, color = DishTheme.colors.primary)
                }
            }
            CardActionRow(
                primary = ui.primaryAction,
                secondary = ui.secondaryAction,
                onPrimary = onPrimaryAction,
                onSecondary = onSecondaryAction,
            )
        }
        if (hasMenu) {
            DishCardContextMenu(
                expanded = menuExpanded,
                items = menuItems,
                onDismiss = { menuExpanded = false },
                onSelectItem = onMenuItemClick,
            )
        }
    }
}

@Composable
private fun ControllerCardSummary(ui: DishControllerCardUi) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { traversalIndex = TRAVERSAL_SUMMARY },
    ) {
        CardHeaderRow(
            glyphRes = ui.glyphRes,
            title = ui.name,
            subtitle = ui.transportLabel,
            trailingBadge = ui.batteryText,
            trailingTone = ui.batteryTone,
            showChevron = true,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardStatusSummary(status = ui.status)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardFactRow(fact = ui.sendsTo)
        Spacer(modifier = Modifier.height(DishSpace.rowGap))
        CardFactRow(fact = ui.emulateAs)
        if (ui.rates != null) {
            Spacer(modifier = Modifier.height(DishSpace.rowGap))
            CardFactRow(fact = ui.rates)
        }
    }
}

@Composable
fun DishPcCard(
    ui: DishPcCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    menuItems: List<DishCardMenuItem> = emptyList(),
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasMenu = menuItems.isNotEmpty()
    val openMenu: (() -> Unit)? = if (hasMenu) ({ menuExpanded = true }) else null
    Box(modifier = modifier.fillMaxWidth().semantics { isTraversalGroup = true }) {
        DishCard(
            selected = ui.selected,
            bandTone = if (ui.status.banded) ui.status.tone else null,
            onClick = onOpenDetail,
            onLongClick = openMenu,
            onLongClickLabel = menuActionLabel,
        ) {
            PcCardSummary(ui = ui)
            CardActionRow(
                primary = ui.primaryAction,
                secondary = ui.secondaryAction,
                onPrimary = onPrimaryAction,
                onSecondary = onSecondaryAction,
            )
        }
        if (hasMenu) {
            DishCardContextMenu(
                expanded = menuExpanded,
                items = menuItems,
                onDismiss = { menuExpanded = false },
                onSelectItem = onMenuItemClick,
            )
        }
    }
}

@Composable
private fun PcCardSummary(ui: DishPcCardUi) {
    val subtitle = if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { traversalIndex = TRAVERSAL_SUMMARY },
    ) {
        CardHeaderRow(
            glyphRes = ui.glyphRes,
            title = ui.name,
            subtitle = subtitle,
            subtitleOverflow = TextOverflow.MiddleEllipsis,
            showChevron = true,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardStatusSummary(status = ui.status)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardFactRow(fact = ui.sessionFact)
        if (ui.showSlotMeter && ui.maxSlots > 0) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            DishSlotMeter(ownSlots = ui.ownSlots, otherSlots = ui.otherSlots, maxSlots = ui.maxSlots)
        }
        Spacer(modifier = Modifier.height(DishSpace.rowGap))
        CardFactRow(fact = ui.pointerFact)
    }
}

@Composable
fun DishEmptyCard(
    @DrawableRes iconRes: Int,
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DishCard(modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = DishSpace.s6),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(DishSize.glyphXl)
                        .clip(DishShape.tile)
                        .background(DishTheme.colors.primaryFill),
            ) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = DishTheme.colors.primary,
                    modifier = Modifier.size(DishSize.glyphMd),
                )
            }
            Text(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Text(text = body, style = DishType.detail, color = DishTheme.colors.muted)
            DishPrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

@Composable
private fun CardHeaderRow(
    @DrawableRes glyphRes: Int,
    title: String,
    subtitle: String,
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    trailingBadge: String? = null,
    trailingTone: DishTone = DishTone.MUTED,
    showChevron: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(DishSize.glyphXl)
                    .clip(DishShape.tile)
                    .background(DishTheme.colors.primaryFill),
        ) {
            Icon(
                painter = painterResource(id = glyphRes),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphMd),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = DishType.caption,
                color = DishTheme.colors.muted,
                maxLines = 1,
                overflow = subtitleOverflow,
            )
        }
        if (trailingBadge != null) {
            Text(
                text = trailingBadge,
                style = DishType.monoDetail,
                color = trailingTone.foreground(),
            )
        }
        if (showChevron) {
            Icon(
                painter = painterResource(id = R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = DishTheme.colors.muted,
                modifier = Modifier.size(DishSize.glyphSm),
            )
        }
    }
}

@Composable
private fun CardStatusSummary(status: DishStatusUi) {
    DishResponsiveRow(
        horizontalSpacing = DishSpace.s4,
        verticalSpacing = DishSpace.s2,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishStatusMark(mark = status.mark, tone = status.tone)
            Text(
                text = status.label,
                style = DishType.detail,
                color = status.tone.foreground(),
            )
        }
        if (status.latencyText != null) {
            Text(
                text = status.latencyText,
                style = DishType.monoDetail,
                color = DishTheme.colors.muted,
            )
        }
        if (status.secondaryText != null) {
            Text(
                text = status.secondaryText,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (status.showUpdateReady && status.updateReadyLabel != null) {
            Text(
                text = status.updateReadyLabel,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
private fun CardFactRow(fact: DishFactRowUi) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = fact.label,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.width(FACT_LABEL_WIDTH),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier = Modifier.weight(1f),
        ) {
            if (fact.mark != null) {
                DishStatusMark(mark = fact.mark, tone = fact.tone)
            }
            Text(
                text = fact.value,
                style = DetailTabularStyle,
                color = fact.tone.foreground(),
            )
        }
    }
}

@Composable
private fun CardActionRow(
    primary: DishActionUi?,
    secondary: DishActionUi?,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    if (primary == null && secondary == null) return
    Spacer(modifier = Modifier.height(DishSpace.s6))
    DishResponsiveRow(
        horizontalSpacing = DishSpace.clusterGap,
        verticalSpacing = DishSpace.s3,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (primary != null) {
            DishActionButton(
                action = primary,
                onClick = onPrimary,
                modifier = Modifier.semantics { traversalIndex = TRAVERSAL_PRIMARY },
            )
        }
        if (secondary != null) {
            DishActionButton(
                action = secondary,
                onClick = onSecondary,
                modifier = Modifier.semantics { traversalIndex = TRAVERSAL_SECONDARY },
            )
        }
    }
    val reason = primary?.takeIf { !it.enabled }?.disabledReason
    if (reason != null) {
        Text(
            text = reason,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.padding(top = DishSpace.s2),
        )
    }
}

@Composable
private fun DishActionButton(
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

private val DetailTabularStyle = DishType.detail.dishTabular()
private val FACT_LABEL_WIDTH = 74.dp
private const val TRAVERSAL_SUMMARY = 0f
private const val TRAVERSAL_PRIMARY = 1f
private const val TRAVERSAL_SECONDARY = 2f
