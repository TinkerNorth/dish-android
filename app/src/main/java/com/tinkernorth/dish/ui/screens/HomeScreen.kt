// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class HomeScreenUi(
    val controllers: List<DishControllerCardUi>,
    val connections: List<DishPcCardUi>,
    val showNoControllersEmpty: Boolean,
)

@Immutable
sealed interface HomeIntent {
    data object AddController : HomeIntent

    data object AddConnection : HomeIntent

    data object SeeAllControllers : HomeIntent

    data object SeeAllConnections : HomeIntent

    data class OpenController(
        val slotId: String,
    ) : HomeIntent

    data class ControllerPrimary(
        val slotId: String,
    ) : HomeIntent

    data class ControllerSecondary(
        val slotId: String,
    ) : HomeIntent

    data class ControllerFix(
        val slotId: String,
    ) : HomeIntent

    data class OpenConnection(
        val connectionId: String,
    ) : HomeIntent

    data class ConnectionPrimary(
        val connectionId: String,
    ) : HomeIntent

    data class ConnectionSecondary(
        val connectionId: String,
    ) : HomeIntent
}

/**
 * Home place (D-62): adaptive 1-column (< 600 dp) / 2-column (>= 600 dp) dashboard showing active
 * controllers and connections. Fixes the "No controllers yet" empty state when no controllers are
 * present or configured.
 */
@Composable
fun HomeScreen(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val twoColumns = maxWidth >= TWO_COLUMN_BREAKPOINT
        if (twoColumns) {
            HomeTwoColumnLayout(ui = ui, onIntent = onIntent)
        } else {
            HomeSingleColumnLayout(ui = ui, onIntent = onIntent)
        }
    }
}

@Composable
private fun HomeSingleColumnLayout(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = DishSpace.s8, vertical = DishSpace.s8),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header") {
            Text(
                text = stringResource(id = R.string.brand_name),
                style = DishType.display,
                color = DishTheme.colors.onSurface,
            )
        }
        homeControllerItems(ui = ui, onIntent = onIntent)
        homeConnectionItems(ui = ui, onIntent = onIntent)
    }
}

private fun LazyListScope.homeControllerItems(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "controllers_hdr") {
        HomeControllersHeader(onIntent = onIntent)
    }
    if (ui.showNoControllersEmpty || ui.controllers.isEmpty()) {
        item(key = "controllers_empty") {
            HomeEmptyControllersCard(onIntent = onIntent)
        }
    } else {
        items(ui.controllers, key = { "ctrl:${it.id}" }) { card ->
            HomeControllerCardItem(card = card, onIntent = onIntent)
        }
    }
}

private fun LazyListScope.homeConnectionItems(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "connections_hdr") {
        HomeConnectionsHeader(onIntent = onIntent)
    }
    if (ui.connections.isEmpty()) {
        item(key = "connections_empty") {
            HomeEmptyConnectionsCard(onIntent = onIntent)
        }
    } else {
        items(ui.connections, key = { "conn:${it.id}" }) { card ->
            HomeConnectionCardItem(card = card, onIntent = onIntent)
        }
    }
}

@Composable
private fun HomeTwoColumnLayout(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = DishSpace.s10, vertical = DishSpace.s8),
    ) {
        Text(
            text = stringResource(id = R.string.brand_name),
            style = DishType.display,
            color = DishTheme.colors.onSurface,
        )
        Spacer(modifier = Modifier.height(DishSpace.s6))
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s10),
            modifier = Modifier.fillMaxSize(),
        ) {
            HomeControllersColumn(ui = ui, onIntent = onIntent, modifier = Modifier.weight(1f))
            HomeConnectionsColumn(ui = ui, onIntent = onIntent, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun HomeControllersColumn(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxSize(),
    ) {
        homeControllerItems(ui = ui, onIntent = onIntent)
    }
}

@Composable
private fun HomeConnectionsColumn(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxSize(),
    ) {
        homeConnectionItems(ui = ui, onIntent = onIntent)
    }
}

private val TWO_COLUMN_BREAKPOINT = 600.dp
