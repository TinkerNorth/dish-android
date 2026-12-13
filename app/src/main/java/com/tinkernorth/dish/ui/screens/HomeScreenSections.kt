// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.theme.DishTheme

@Composable
internal fun HomeControllersHeader(onIntent: (HomeIntent) -> Unit) {
    HomeSectionHeader(
        title = stringResource(id = R.string.section_controllers),
        onSeeAll = { onIntent(HomeIntent.SeeAllControllers) },
    )
}

@Composable
internal fun HomeConnectionsHeader(onIntent: (HomeIntent) -> Unit) {
    HomeSectionHeader(
        title = stringResource(id = R.string.section_connections),
        onSeeAll = { onIntent(HomeIntent.SeeAllConnections) },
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
internal fun HomeEmptyConnectionsCard(onIntent: (HomeIntent) -> Unit) {
    DishEmptyCard(
        iconRes = R.drawable.ic_satellite,
        title = stringResource(id = R.string.dish_no_connections_yet),
        body = stringResource(id = R.string.dish_satellite_moonlight_or_bluetooth),
        actionLabel = stringResource(id = R.string.dish_add_a_connection),
        onAction = { onIntent(HomeIntent.AddConnection) },
    )
}

@Composable
internal fun HomeControllerCardItem(
    card: DishControllerCardUi,
    onIntent: (HomeIntent) -> Unit,
) {
    DishControllerCard(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenController(card.id)) },
        onPrimaryAction = { onIntent(HomeIntent.ControllerPrimary(card.id)) },
        onSecondaryAction = { onIntent(HomeIntent.ControllerSecondary(card.id)) },
        onFixAction = { onIntent(HomeIntent.ControllerFix(card.id)) },
    )
}

@Composable
internal fun HomeConnectionCardItem(
    card: DishPcCardUi,
    onIntent: (HomeIntent) -> Unit,
) {
    DishPcCard(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenConnection(card.id)) },
        onPrimaryAction = { onIntent(HomeIntent.ConnectionPrimary(card.id)) },
        onSecondaryAction = { onIntent(HomeIntent.ConnectionSecondary(card.id)) },
    )
}

@Composable
private fun HomeSectionHeader(
    title: String,
    onSeeAll: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishEyebrow(text = title, modifier = Modifier.weight(1f))
        TextButton(onClick = onSeeAll) {
            Text(text = stringResource(id = R.string.dish_see_all), color = DishTheme.colors.primary)
        }
    }
}
