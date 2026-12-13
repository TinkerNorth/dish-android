// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishGridColumnsFor
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlin.math.max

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
 * Home place (D-62, D-80): derives 1-column vs 2-column layout strictly from measured available
 * content width (`>= 668 dp` via Law 1 `dishGridColumnsFor`), caps grids at `contentMaxGrid`
 * (`1440 dp`) and single-column reading width at `contentMaxReading` (`680 dp`), and keeps the
 * top `"Dish"` header + compact update pill inside scrolling content so `CompactHeight` preserves
 * full vertical reading room.
 */
@Composable
fun HomeScreen(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val metrics = currentDishWindowMetrics(maxWidth, maxHeight)
        val pageInset = metrics.pageInset
        val availableContentWidth = (maxWidth - pageInset * 2).coerceAtLeast(0.dp)
        val twoColumns = dishGridColumnsFor(availableContentWidth, maxColumns = 2) >= 2
        val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
        if (twoColumns) {
            HomeTwoColumnLayout(
                ui = ui,
                pageInset = pageInset,
                verticalPad = verticalPad,
                compactHeight = metrics.isCompactHeight,
                headerAccessory = headerAccessory,
                onIntent = onIntent,
            )
        } else {
            HomeSingleColumnLayout(
                ui = ui,
                pageInset = pageInset,
                verticalPad = verticalPad,
                compactHeight = metrics.isCompactHeight,
                headerAccessory = headerAccessory,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun HomeSingleColumnLayout(
    ui: HomeScreenUi,
    pageInset: Dp,
    verticalPad: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = pageInset, vertical = verticalPad),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier =
                Modifier
                    .widthIn(max = DishLayout.contentMaxReading)
                    .fillMaxSize(),
        ) {
            item(key = "header") {
                HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
            }
            homeControllerItems(ui = ui, onIntent = onIntent)
            homeConnectionItems(ui = ui, onIntent = onIntent)
        }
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
    pageInset: Dp,
    verticalPad: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    val controllersEmpty = ui.showNoControllersEmpty || ui.controllers.isEmpty()
    val connectionsEmpty = ui.connections.isEmpty()
    val leftCount = if (controllersEmpty) 1 else ui.controllers.size
    val rightCount = if (connectionsEmpty) 1 else ui.connections.size
    val rowCount = max(leftCount, rightCount)

    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = pageInset, vertical = verticalPad),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier =
                Modifier
                    .widthIn(max = DishLayout.contentMaxGrid)
                    .fillMaxSize(),
        ) {
            item(key = "header") {
                HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
            }
            item(key = "section_headers") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(modifier = Modifier.weight(1f)) { HomeControllersHeader(onIntent = onIntent) }
                    Box(modifier = Modifier.weight(1f)) { HomeConnectionsHeader(onIntent = onIntent) }
                }
            }
            items(rowCount, key = { row -> "two_col_row:$row" }) { index ->
                HomeTwoColumnRow(
                    index = index,
                    controllersEmpty = controllersEmpty,
                    connectionsEmpty = connectionsEmpty,
                    ui = ui,
                    onIntent = onIntent,
                )
            }
        }
    }
}

@Composable
private fun HomeTwoColumnRow(
    index: Int,
    controllersEmpty: Boolean,
    connectionsEmpty: Boolean,
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            when {
                controllersEmpty && index == 0 -> HomeEmptyControllersCard(onIntent = onIntent)
                !controllersEmpty && index < ui.controllers.size ->
                    HomeControllerCardItem(card = ui.controllers[index], onIntent = onIntent)
                else -> Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            when {
                connectionsEmpty && index == 0 -> HomeEmptyConnectionsCard(onIntent = onIntent)
                !connectionsEmpty && index < ui.connections.size ->
                    HomeConnectionCardItem(card = ui.connections[index], onIntent = onIntent)
                else -> Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun HomeTopHeaderRow(
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(id = R.string.brand_name),
            style = if (compactHeight) DishType.title else DishType.display,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        headerAccessory?.invoke()
    }
}
