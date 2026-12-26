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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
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
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Route-first Binding card (D-89) built directly on Foundation [DishCard], [DishText],
 * [DishWrapRow], [DishTonalIconButton], and Canvas-native marks. Supports lazy on-demand context
 * menus (`onResolveMenuItems` invoked strictly on long-press / right-click) and `O(visible)` leaf
 * telemetry slots ([batteryBadge], [telemetryFooter]).
 */
@Composable
fun DishBindingCard(
    ui: DishBindingCardUi,
    onEditBinding: () -> Unit,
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
        onClick = onEditBinding,
        onLongClick = openMenu,
        onLongClickLabel = menuActionLabel,
        modifier = modifier.semantics { isTraversalGroup = true },
    ) {
        BindingCardContent(
            ui = ui,
            onEditBinding = onEditBinding,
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
private fun BindingCardContent(
    ui: DishBindingCardUi,
    onEditBinding: () -> Unit,
    batteryBadge: (@Composable () -> Unit)?,
    telemetryFooter: (@Composable () -> Unit)?,
) {
    val routeSubtitle = remember(ui.destinationName) { "→ ${ui.destinationName}" }
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        muted = ui.paused,
        subtitle = routeSubtitle,
        trailingBadge = ui.batteryText,
        trailingTone = ui.batteryTone,
        trailingContent = batteryBadge,
        showChevron = true,
        modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    CardStatusSummary(
        status = ui.status,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    BindingTypeAndSlot(ui)
    BindingDirectionRow(ui.toDestination)
    BindingDirectionRow(ui.fromDestination)
    if (telemetryFooter != null) {
        telemetryFooter()
    } else {
        DishCardFactRow(
            fact = ui.rates,
            modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
        )
    }
    DishTonalButton(
        text = ui.editActionLabel,
        iconRes = ui.editIconRes,
        onClick = onEditBinding,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = DishSpace.s6)
                .semantics { traversalIndex = CARD_TRAVERSAL_PRIMARY },
    )
}

/**
 * Hardware-and-capabilities Controller card (D-88) built directly on Foundation [DishCard],
 * [DishText], [DishWrapRow], and Canvas-native marks. Shows hardware status only, monochrome
 * capability glyphs (`Supports`), finite-first `Binding` summary, and at most one
 * hardware/navigation action (`Bind` or `Open binding`).
 */
@Composable
fun DishControllerCard(
    ui: DishControllerCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onFixAction: () -> Unit,
    modifier: Modifier = Modifier,
    hasContextMenu: Boolean = false,
    onResolveMenuItems: (() -> DishList<DishCardMenuItem>)? = null,
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
    batteryBadge: (@Composable () -> Unit)? = null,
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
            onFixAction = onFixAction,
            batteryBadge = batteryBadge,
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
    onFixAction: () -> Unit,
    batteryBadge: (@Composable () -> Unit)?,
) {
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        subtitle = ui.transportLabel,
        trailingBadge = ui.batteryText,
        trailingTone = ui.batteryTone,
        trailingContent = batteryBadge,
        showChevron = true,
        modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    CardStatusSummary(
        status = ui.status,
        fixActionLabel = ui.fixActionLabel,
        onFixAction = onFixAction,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    DishCardSupportsRow(
        label = ui.supportsLabel,
        glyphs = ui.capabilityGlyphs,
        fallbackText = ui.supportsFallbackText,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    DishCardFactRow(
        fact = ui.bindingFact,
        modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    val primary = ui.primaryAction
    if (primary != null) {
        DishActionButton(
            action = primary,
            onClick = onPrimaryAction,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = DishSpace.s6)
                    .semantics { traversalIndex = CARD_TRAVERSAL_PRIMARY },
        )
    }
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
    val isTv = LocalIsTelevision.current
    var openMenuItems by remember { mutableStateOf<DishList<DishCardMenuItem>?>(null) }
    val canOpenMenu = !isTv && hasContextMenu && onResolveMenuItems != null
    val openMenu: (() -> Unit)? =
        if (canOpenMenu) {
            { openMenuItems = onResolveMenuItems().takeIf { it.isNotEmpty() } }
        } else {
            null
        }
    DishCard(
        selected = ui.selected,
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = if (isTv) null else onOpenDetail,
        onLongClick = openMenu,
        onLongClickLabel = menuActionLabel,
        modifier = modifier.semantics { isTraversalGroup = true },
    ) {
        CompositionLocalProvider(LocalTvPcHeaderClick provides if (isTv) onOpenDetail else null) {
            PcCardContent(
                ui = ui,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                statusSuffix = statusSuffix,
                sessionTelemetry = sessionTelemetry,
            )
        }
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

private val LocalTvPcHeaderClick = compositionLocalOf<(() -> Unit)?> { null }

@Composable
private fun PcCardContent(
    ui: DishPcCardUi,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    statusSuffix: (@Composable () -> Unit)?,
    sessionTelemetry: (@Composable () -> Unit)?,
) {
    val isTv = LocalIsTelevision.current
    val onTvHeaderClick = LocalTvPcHeaderClick.current
    val subtitle =
        remember(ui.kindLabel, ui.address) {
            if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
        }
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        subtitle = subtitle,
        subtitleOverflow = TextOverflow.MiddleEllipsis,
        showChevron = !isTv,
        modifier = Modifier.tvCardHeaderClickable(onTvHeaderClick).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    CardStatusSummary(
        status = ui.status,
        suffix = statusSuffix,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
    if (!isTv && sessionTelemetry != null) {
        sessionTelemetry()
    } else if (!isTv || ui.sessionFact.value.isNotBlank()) {
        DishCardFactRow(
            fact = ui.sessionFact,
            modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
        )
        if (!isTv && ui.showSlotMeter && ui.maxSlots > 0) {
            DishSlotMeter(
                ownSlots = ui.ownSlots,
                otherSlots = ui.otherSlots,
                maxSlots = ui.maxSlots,
                modifier = Modifier.padding(top = DishSpace.s3),
            )
        }
    }
    if (!isTv) {
        DishCardFactRow(
            fact = ui.pointerFact,
            modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
        )
    }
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
 * Reusable single-line fact row matching [DishBindingCard], [DishControllerCard], and [DishPcCard]
 * label/value alignment so `O(visible)` telemetry leaf composables render consistently.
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
            modifier = Modifier.width(CARD_FACT_LABEL_WIDTH),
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
                DishStatusMark(mark = fact.mark, tone = fact.markTone)
                DishText(
                    text = fact.value,
                    style = DishType.detailTabular,
                    color = fact.tone.foreground(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
