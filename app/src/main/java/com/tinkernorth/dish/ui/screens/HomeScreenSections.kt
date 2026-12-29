// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBindingCard
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishIconButton
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPlayCard
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTooltip
import com.tinkernorth.dish.ui.theme.DishTheme

@Composable
internal fun HomeHeaderActions(
    update: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    if (update == null) {
        HomeAddBinding(onIntent)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f, fill = false)) { update() }
            HomeAddIcon(onIntent)
        }
    }
}

@Composable
internal fun HomeAddBinding(onIntent: (HomeIntent) -> Unit) {
    Layout(
        content = {
            DishTextButton(
                text = stringResource(id = R.string.dish_add_a_binding),
                iconRes = R.drawable.ic_add,
                onClick = { onIntent(HomeIntent.AddBinding) },
            )
            Box { HomeAddIcon(onIntent) }
        },
    ) { (label, icon), constraints ->
        val fits = label.maxIntrinsicWidth(Constraints.Infinity) <= constraints.maxWidth
        val button = if (fits) label.measure(constraints) else icon.measure(constraints)
        layout(button.width, button.height) { button.placeRelative(0, 0) }
    }
}

@Composable
private fun HomeAddIcon(onIntent: (HomeIntent) -> Unit) {
    val label = stringResource(id = R.string.dish_add_a_binding)
    DishTooltip(text = label) {
        DishIconButton(
            iconRes = R.drawable.ic_add,
            tint = DishTheme.colors.primary,
            contentDescription = label,
            onClick = { onIntent(HomeIntent.AddBinding) },
        )
    }
}

internal fun LazyListScope.homeSections(
    ui: HomeScreenUi,
    cards: HomeCardCallbacks,
    columns: Int,
    reduceMotion: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    if (!homeShowsHeaderAddBinding(ui)) {
        item(key = "bindings_empty", contentType = "bindings_empty_card") {
            HomeEmptyBindingsCard(onIntent)
        }
        return
    }
    homeCardSection("play", R.string.dish_play, ui.playCards, columns, reduceMotion, DishPlayCardUi::id) { card ->
        HomePlayCardItem(
            card = card,
            onIntent = onIntent,
            onResolveMenuItems = cards.onResolvePlayMenuItems,
        )
    }
    homeCardSection("bind", R.string.home_section_bindings, ui.bindings, columns, reduceMotion, DishBindingCardUi::id) { card ->
        HomeBindingCardItem(
            card = card,
            onIntent = onIntent,
            onResolveMenuItems = cards.onResolveBindingMenuItems,
            batteryBadge = cards.bindingBatteryBadge,
            telemetryFooter = cards.bindingTelemetryFooter,
        )
    }
    homeCardSection(
        "controller",
        R.string.home_section_controllers,
        ui.controllers,
        columns,
        reduceMotion,
        DishControllerCardUi::id,
    ) { card ->
        ControllerCardListItem(card = card, selected = false, callbacks = cards.controllers)
    }
    homeCardSection("connection", R.string.home_section_connections, ui.connections, columns, reduceMotion, DishPcCardUi::id) { card ->
        ConnectionsCardRow(card = card, selected = false, callbacks = cards.connections)
    }
}

@Composable
internal fun HomePlayCardItem(
    card: DishPlayCardUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
) {
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (onResolveMenuItems != null) {
            remember(card.id, onResolveMenuItems) { { onResolveMenuItems(card.id) } }
        } else {
            null
        }
    DishPlayCard(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenPlayDetail(card.id)) },
        onTileClick = { appId -> onIntent(HomeIntent.PlayTile(card.id, appId)) },
        onSoundToggle = { onIntent(HomeIntent.PlaySoundToggle(card.id, card.soundAction?.on == true)) },
        onStopClick = { onIntent(HomeIntent.PlayStop(card.id)) },
        onFixClick = { onIntent(HomeIntent.PlayFix(card.id)) },
        onLiveActionClick = { actionId -> onIntent(HomeIntent.PlayLiveAction(card.id, actionId)) },
        onDestinationClick = { onIntent(HomeIntent.OpenPlayDestination(card.id)) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { onIntent(HomeIntent.PlayContextMenu(card.id, it)) },
        modifier = modifier,
    )
}

@Composable
internal fun HomeEmptyBindingsCard(onIntent: (HomeIntent) -> Unit) {
    DishEmptyCard(
        iconRes = R.drawable.ic_overlay_link,
        title = stringResource(id = R.string.dish_no_active_bindings),
        body = stringResource(id = R.string.dish_connect_a_controller_to_a_pc_or_bluetooth_device_to_start),
        actionLabel = stringResource(id = R.string.dish_add_a_binding),
        onAction = { onIntent(HomeIntent.AddBinding) },
    )
}

@Composable
internal fun HomeBindingCardItem(
    card: DishBindingCardUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    batteryBadge: (@Composable (String) -> Unit)? = null,
    telemetryFooter: (@Composable (String) -> Unit)? = null,
) {
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (onResolveMenuItems != null) {
            remember(card.id, onResolveMenuItems) { { onResolveMenuItems(card.id) } }
        } else {
            null
        }
    DishBindingCard(
        ui = card,
        onEditBinding = { onIntent(HomeIntent.OpenBinding(card.id)) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { onIntent(HomeIntent.BindingContextMenu(card.id, it)) },
        batteryBadge = batteryBadge?.let { leaf -> { leaf(card.id) } },
        telemetryFooter = telemetryFooter?.let { leaf -> { leaf(card.id) } },
        modifier = modifier,
    )
}
