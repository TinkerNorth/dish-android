// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishResponsiveRow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun HomeTwoColumnSectionHeaders(
    showSeeAllControllers: Boolean,
    showManageConnections: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            HomeControllersHeader(showAction = showSeeAllControllers, onIntent = onIntent)
        }
        Box(modifier = Modifier.weight(1f)) {
            HomeConnectionsHeader(showAction = showManageConnections, onIntent = onIntent)
        }
    }
}

@Composable
internal fun HomeControllersHeader(
    showAction: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    HomeSectionHeader(
        title = stringResource(id = R.string.section_controllers),
        actionLabel = if (showAction) stringResource(id = R.string.dish_see_all) else null,
        onAction = { onIntent(HomeIntent.SeeAllControllers) },
    )
}

@Composable
internal fun HomeConnectionsHeader(
    showAction: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    HomeSectionHeader(
        title = stringResource(id = R.string.section_connections),
        actionLabel = if (showAction) stringResource(id = R.string.dish_manage_connections) else null,
        onAction = { onIntent(HomeIntent.ManageConnections) },
    )
}

@Composable
internal fun HomeEmptyControllersCard(onIntent: (HomeIntent) -> Unit) {
    DishEmptyCard(
        iconRes = R.drawable.ic_gamepad,
        title = stringResource(id = R.string.dish_no_controllers_yet),
        body = stringResource(id = R.string.dish_wired_bluetooth_or_on_screen),
        actionLabel = stringResource(id = R.string.dish_add_a_controller),
        onAction = { onIntent(HomeIntent.AddController) },
    )
}

@Composable
internal fun HomeEmptyConnectionsCard(
    scanningConnections: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    if (localNetworkNeedsPermission) {
        HomeLocalNetworkPrimerCard(localNetworkDenied = localNetworkDenied, onIntent = onIntent)
        return
    }
    DishCard {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_satellite,
                tint = DishTheme.colors.muted,
                size = DishSize.glyphLg,
            )
            DishText(
                text = stringResource(id = R.string.dish_no_connections_yet),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            DishText(
                text = stringResource(id = R.string.dish_satellite_moonlight_or_bluetooth),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            if (scanningConnections) {
                HomeConnectionsScanningProgress()
            }
            DishResponsiveRow(horizontalSpacing = DishSpace.s3, verticalSpacing = DishSpace.s3) {
                DishPrimaryButton(
                    text = stringResource(id = R.string.dish_add_a_connection),
                    onClick = { onIntent(HomeIntent.AddConnection) },
                )
                DishTonalButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = { onIntent(HomeIntent.CustomConnection) },
                    iconRes = R.drawable.ic_add,
                )
            }
        }
    }
}

@Composable
private fun HomeConnectionsScanningProgress() {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishLinearIndeterminateBar(modifier = Modifier.fillMaxWidth())
        DishText(
            text = stringResource(id = R.string.connections_looking_for_network),
            style = DishType.detail,
            color = DishTheme.colors.mutedStrong,
        )
    }
}

@Composable
private fun HomeLocalNetworkPrimerCard(
    localNetworkDenied: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    val bodyRes = if (localNetworkDenied) R.string.local_network_denied_body else R.string.local_network_primer_body
    val primaryLabelRes = if (localNetworkDenied) R.string.local_network_open_settings else R.string.action_continue
    val primaryIntent =
        if (localNetworkDenied) HomeIntent.OpenLocalNetworkSettings else HomeIntent.GrantLocalNetworkPermission
    DishCard(bandTone = DishTone.WARNING) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_satellite,
                tint = DishTheme.colors.warning,
                size = DishSize.glyphLg,
            )
            DishText(
                text = stringResource(id = R.string.local_network_primer_title),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            DishText(
                text = stringResource(id = bodyRes),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            DishResponsiveRow(horizontalSpacing = DishSpace.s3, verticalSpacing = DishSpace.s3) {
                DishPrimaryButton(
                    text = stringResource(id = primaryLabelRes),
                    onClick = { onIntent(primaryIntent) },
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = { onIntent(HomeIntent.CustomConnection) },
                    iconRes = R.drawable.ic_add,
                )
            }
        }
    }
}

@Composable
internal fun HomeControllerCardItem(
    card: DishControllerCardUi,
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
    DishControllerCard(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenController(card.id)) },
        onPrimaryAction = { onIntent(HomeIntent.ControllerPrimary(card.id)) },
        onSecondaryAction = { onIntent(HomeIntent.ControllerSecondary(card.id)) },
        onFixAction = { onIntent(HomeIntent.ControllerFix(card.id)) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { onIntent(HomeIntent.ControllerContextMenu(card.id, it)) },
        batteryBadge = batteryBadge?.let { leaf -> { leaf(card.id) } },
        telemetryFooter = telemetryFooter?.let { leaf -> { leaf(card.id) } },
        modifier = modifier,
    )
}

@Composable
internal fun HomeConnectionCardItem(
    card: DishPcCardUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    statusSuffix: (@Composable (String) -> Unit)? = null,
    sessionTelemetry: (@Composable (DishPcCardUi) -> Unit)? = null,
) {
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (onResolveMenuItems != null) {
            remember(card.id, onResolveMenuItems) { { onResolveMenuItems(card.id) } }
        } else {
            null
        }
    DishPcCard(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenConnection(card.id)) },
        onPrimaryAction = { onIntent(HomeIntent.ConnectionPrimary(card.id)) },
        onSecondaryAction = { onIntent(HomeIntent.ConnectionSecondary(card.id)) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { onIntent(HomeIntent.ConnectionContextMenu(card.id, it)) },
        statusSuffix = statusSuffix?.let { leaf -> { leaf(card.id) } },
        sessionTelemetry = sessionTelemetry?.let { leaf -> { leaf(card) } },
        modifier = modifier,
    )
}

@Composable
private fun HomeSectionHeader(
    title: String,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishEyebrow(text = title, modifier = Modifier.weight(1f))
        if (actionLabel != null) {
            DishTextButton(text = actionLabel, onClick = onAction)
        }
    }
}
