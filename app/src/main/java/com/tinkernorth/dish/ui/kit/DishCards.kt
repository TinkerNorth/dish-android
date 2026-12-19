// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Lean hot-list controller card built directly on Foundation [DishCard], [DishText], [DishWrapRow],
 * and Canvas-native marks. Supports lazy on-demand context menus (`onResolveMenuItems` is invoked
 * strictly on long-press / right-click) and `O(visible)` leaf telemetry slots ([batteryBadge],
 * [telemetryFooter]).
 */
@Composable
fun DishControllerCard(
    ui: DishControllerCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    onFixAction: () -> Unit,
    modifier: Modifier = Modifier,
    hasContextMenu: Boolean = false,
    onResolveMenuItems: (() -> DishList<DishCardMenuItem>)? = null,
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
    batteryBadge: (@Composable () -> Unit)? = null,
    telemetryFooter: (@Composable () -> Unit)? = null,
) {
    var openMenuItems by remember { mutableStateOf<DishList<DishCardMenuItem>?>(null) }
    val canOpenMenu = hasContextMenu && onResolveMenuItems != null
    val openMenu: (() -> Unit)? =
        if (canOpenMenu) {
            { openMenuItems = onResolveMenuItems().takeIf { it.isNotEmpty() } }
        } else {
            null
        }
    DishCard(
        selected = ui.selected,
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = onOpenDetail,
        onLongClick = openMenu,
        onLongClickLabel = menuActionLabel,
        modifier = modifier.semantics { isTraversalGroup = true },
    ) {
        ControllerCardContent(
            ui = ui,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            onFixAction = onFixAction,
            batteryBadge = batteryBadge,
            telemetryFooter = telemetryFooter,
        )
        val menuItems = openMenuItems
        if (menuItems != null) {
            DishCardContextMenu(
                expanded = true,
                items = menuItems,
                onDismiss = { openMenuItems = null },
                onSelectItem = onMenuItemClick,
            )
        }
    }
}

@Composable
private fun ControllerCardContent(
    ui: DishControllerCardUi,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    onFixAction: () -> Unit,
    batteryBadge: (@Composable () -> Unit)?,
    telemetryFooter: (@Composable () -> Unit)?,
) {
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        subtitle = ui.transportLabel,
        trailingBadge = ui.batteryText,
        trailingTone = ui.batteryTone,
        trailingContent = batteryBadge,
        showChevron = true,
        modifier = Modifier.semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    CardStatusSummary(
        status = ui.status,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    DishCardFactRow(
        fact = ui.sendsTo,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    DishCardFactRow(
        fact = ui.emulateAs,
        modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    if (telemetryFooter != null) {
        telemetryFooter()
    } else if (ui.rates != null) {
        DishCardFactRow(
            fact = ui.rates,
            modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = TRAVERSAL_SUMMARY },
        )
    }
    if (ui.fixActionLabel != null) {
        DishTextButton(
            text = ui.fixActionLabel,
            onClick = onFixAction,
            modifier = Modifier.semantics { traversalIndex = TRAVERSAL_FIX },
        )
    }
    CardActionRow(
        primary = ui.primaryAction,
        secondary = ui.secondaryAction,
        onPrimary = onPrimaryAction,
        onSecondary = onSecondaryAction,
    )
}

/**
 * Lean hot-list PC / host card built directly on Foundation [DishCard], [DishText], [DishWrapRow],
 * and Canvas-native marks. Supports lazy on-demand context menus and `O(visible)` leaf telemetry
 * slots ([statusSuffix], [sessionTelemetry]).
 */
@Composable
fun DishPcCard(
    ui: DishPcCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    hasContextMenu: Boolean = false,
    onResolveMenuItems: (() -> DishList<DishCardMenuItem>)? = null,
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
    statusSuffix: (@Composable () -> Unit)? = null,
    sessionTelemetry: (@Composable () -> Unit)? = null,
) {
    var openMenuItems by remember { mutableStateOf<DishList<DishCardMenuItem>?>(null) }
    val canOpenMenu = hasContextMenu && onResolveMenuItems != null
    val openMenu: (() -> Unit)? =
        if (canOpenMenu) {
            { openMenuItems = onResolveMenuItems().takeIf { it.isNotEmpty() } }
        } else {
            null
        }
    DishCard(
        selected = ui.selected,
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = onOpenDetail,
        onLongClick = openMenu,
        onLongClickLabel = menuActionLabel,
        modifier = modifier.semantics { isTraversalGroup = true },
    ) {
        PcCardContent(
            ui = ui,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            statusSuffix = statusSuffix,
            sessionTelemetry = sessionTelemetry,
        )
        val menuItems = openMenuItems
        if (menuItems != null) {
            DishCardContextMenu(
                expanded = true,
                items = menuItems,
                onDismiss = { openMenuItems = null },
                onSelectItem = onMenuItemClick,
            )
        }
    }
}

@Composable
private fun PcCardContent(
    ui: DishPcCardUi,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    statusSuffix: (@Composable () -> Unit)?,
    sessionTelemetry: (@Composable () -> Unit)?,
) {
    val subtitle =
        remember(ui.kindLabel, ui.address) {
            if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
        }
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        subtitle = subtitle,
        subtitleOverflow = TextOverflow.MiddleEllipsis,
        showChevron = true,
        modifier = Modifier.semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    CardStatusSummary(
        status = ui.status,
        suffix = statusSuffix,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    if (sessionTelemetry != null) {
        sessionTelemetry()
    } else {
        DishCardFactRow(
            fact = ui.sessionFact,
            modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = TRAVERSAL_SUMMARY },
        )
        if (ui.showSlotMeter && ui.maxSlots > 0) {
            DishSlotMeter(
                ownSlots = ui.ownSlots,
                otherSlots = ui.otherSlots,
                maxSlots = ui.maxSlots,
                modifier = Modifier.padding(top = DishSpace.s3),
            )
        }
    }
    DishCardFactRow(
        fact = ui.pointerFact,
        modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = TRAVERSAL_SUMMARY },
    )
    CardActionRow(
        primary = ui.primaryAction,
        secondary = ui.secondaryAction,
        onPrimary = onPrimaryAction,
        onSecondary = onSecondaryAction,
    )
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
    val colors = DishTheme.colors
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
                        .drawDishSurface(shape = DishShape.tile, fillColor = colors.primaryFill),
            ) {
                DishIcon(
                    iconRes = iconRes,
                    tint = colors.primary,
                    size = DishSize.glyphMd,
                )
            }
            DishText(text = title, style = DishType.heading, color = colors.onSurface)
            DishText(text = body, style = DishType.detail, color = DishTheme.colors.muted)
            DishPrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

/**
 * Reusable single-line fact row matching [DishControllerCard] and [DishPcCard] label/value
 * alignment so `O(visible)` telemetry leaf composables can render rates or session rows cleanly.
 */
@Composable
fun DishCardFactRow(
    fact: DishFactRowUi,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = modifier.fillMaxWidth(),
    ) {
        DishText(
            text = fact.label,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.width(FACT_LABEL_WIDTH),
        )
        if (fact.mark == null) {
            DishText(
                text = fact.value,
                style = DishType.detailTabular,
                color = fact.tone.foreground(),
                modifier = Modifier.weight(1f),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                modifier = Modifier.weight(1f),
            ) {
                DishStatusMark(mark = fact.mark, tone = fact.tone)
                DishText(
                    text = fact.value,
                    style = DishType.detailTabular,
                    color = fact.tone.foreground(),
                )
            }
        }
    }
}

@Composable
private fun CardHeaderRow(
    @DrawableRes glyphRes: Int,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    trailingBadge: String? = null,
    trailingTone: DishTone = DishTone.MUTED,
    trailingContent: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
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
                    .drawDishSurface(shape = DishShape.tile, fillColor = colors.primaryFill),
        ) {
            DishIcon(
                iconRes = glyphRes,
                tint = colors.primary,
                size = DishSize.glyphMd,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            DishText(
                text = title,
                style = DishType.heading,
                color = colors.onSurface,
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
private fun CardStatusSummary(
    status: DishStatusUi,
    modifier: Modifier = Modifier,
    suffix: (@Composable () -> Unit)? = null,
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
private fun CardActionRow(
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
        DishText(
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

private val FACT_LABEL_WIDTH = 74.dp
private const val TRAVERSAL_SUMMARY = 0f
private const val TRAVERSAL_FIX = 1f
private const val TRAVERSAL_PRIMARY = 2f
private const val TRAVERSAL_SECONDARY = 3f
