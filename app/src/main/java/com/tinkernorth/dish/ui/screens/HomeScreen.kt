// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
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
    val scanningConnections: Boolean = false,
    val localNetworkNeedsPermission: Boolean = false,
    val localNetworkDenied: Boolean = false,
)

@Immutable
sealed interface HomeIntent {
    data object AddController : HomeIntent

    data object AddConnection : HomeIntent

    data object CustomConnection : HomeIntent

    data object GrantLocalNetworkPermission : HomeIntent

    data object OpenLocalNetworkSettings : HomeIntent

    data object SeeAllControllers : HomeIntent

    data object ManageConnections : HomeIntent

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
    listState: LazyListState = rememberLazyListState(),
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    val metrics = currentDishWindowMetrics()
    val pageInset = metrics.pageInset
    val paneWidth =
        if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
            (metrics.width - NAVIGATION_RAIL_WIDTH).coerceAtLeast(0.dp)
        } else {
            metrics.width
        }
    val availableContentWidth = (paneWidth - pageInset * 2).coerceAtLeast(0.dp)
    val twoColumns = dishGridColumnsFor(availableContentWidth, maxColumns = 2) >= 2
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
    val bottomClearance = LocalDishBottomChromeClearance.current
    if (twoColumns) {
        HomeTwoColumnLayout(
            ui = ui,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            headerAccessory = headerAccessory,
            onIntent = onIntent,
            modifier = modifier,
        )
    } else {
        HomeSingleColumnLayout(
            ui = ui,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            headerAccessory = headerAccessory,
            onIntent = onIntent,
            modifier = modifier,
        )
    }
}

@Composable
private fun HomeSingleColumnLayout(
    ui: HomeScreenUi,
    listState: LazyListState,
    pageInset: Dp,
    verticalPad: Dp,
    bottomClearance: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding =
                PaddingValues(
                    start = pageInset,
                    top = verticalPad,
                    end = pageInset,
                    bottom = verticalPad + bottomClearance,
                ),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier =
                Modifier
                    .widthIn(max = DishLayout.contentMaxReading)
                    .fillMaxSize(),
        ) {
            item(key = "header", contentType = "home_header") {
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
    item(key = "controllers_hdr", contentType = "section_header") {
        HomeControllersHeader(onIntent = onIntent)
    }
    if (ui.showNoControllersEmpty || ui.controllers.isEmpty()) {
        item(key = "controllers_empty", contentType = "empty_card") {
            HomeEmptyControllersCard(onIntent = onIntent)
        }
    } else {
        items(
            items = ui.controllers,
            key = { "ctrl:${it.id}" },
            contentType = { "controller_card" },
        ) { card ->
            HomeControllerCardItem(card = card, onIntent = onIntent)
        }
    }
}

private fun LazyListScope.homeConnectionItems(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "connections_hdr", contentType = "section_header") {
        HomeConnectionsHeader(onIntent = onIntent)
    }
    if (ui.connections.isEmpty()) {
        item(key = "connections_empty", contentType = "empty_card") {
            HomeEmptyConnectionsCard(
                scanningConnections = ui.scanningConnections,
                localNetworkNeedsPermission = ui.localNetworkNeedsPermission,
                localNetworkDenied = ui.localNetworkDenied,
                onIntent = onIntent,
            )
        }
    } else {
        items(
            items = ui.connections,
            key = { "conn:${it.id}" },
            contentType = { "pc_card" },
        ) { card ->
            HomeConnectionCardItem(card = card, onIntent = onIntent)
        }
    }
}

@Composable
private fun HomeTwoColumnLayout(
    ui: HomeScreenUi,
    listState: LazyListState,
    pageInset: Dp,
    verticalPad: Dp,
    bottomClearance: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controllersEmpty = ui.showNoControllersEmpty || ui.controllers.isEmpty()
    val connectionsEmpty = ui.connections.isEmpty()
    val leftCount = if (controllersEmpty) 1 else ui.controllers.size
    val rightCount = if (connectionsEmpty) 1 else ui.connections.size
    val rowCount = max(leftCount, rightCount)

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding =
                PaddingValues(
                    start = pageInset,
                    top = verticalPad,
                    end = pageInset,
                    bottom = verticalPad + bottomClearance,
                ),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier =
                Modifier
                    .widthIn(max = DishLayout.contentMaxGrid)
                    .fillMaxSize(),
        ) {
            item(key = "header", contentType = "home_header") {
                HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
            }
            item(key = "section_headers", contentType = "section_headers_row") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(modifier = Modifier.weight(1f)) { HomeControllersHeader(onIntent = onIntent) }
                    Box(modifier = Modifier.weight(1f)) { HomeConnectionsHeader(onIntent = onIntent) }
                }
            }
            items(
                count = rowCount,
                key = { row ->
                    homeTwoColumnRowKey(
                        index = row,
                        controllersEmpty = controllersEmpty,
                        controllerId = if (controllersEmpty) null else ui.controllers.getOrNull(row)?.id,
                        connectionsEmpty = connectionsEmpty,
                        connectionId = if (connectionsEmpty) null else ui.connections.getOrNull(row)?.id,
                    )
                },
                contentType = { "two_col_row" },
            ) { index ->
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

internal fun homeTwoColumnRowKey(
    index: Int,
    controllersEmpty: Boolean,
    controllerId: String?,
    connectionsEmpty: Boolean,
    connectionId: String?,
): String {
    val leftPart =
        when {
            controllersEmpty && index == 0 -> "empty_ctrl"
            controllerId != null -> "ctrl:$controllerId"
            else -> "none_ctrl"
        }
    val rightPart =
        when {
            connectionsEmpty && index == 0 -> "empty_conn"
            connectionId != null -> "conn:$connectionId"
            else -> "none_conn"
        }
    return "row:$leftPart:$rightPart"
}

private val NAVIGATION_RAIL_WIDTH = 80.dp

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
                connectionsEmpty && index == 0 ->
                    HomeEmptyConnectionsCard(
                        scanningConnections = ui.scanningConnections,
                        localNetworkNeedsPermission = ui.localNetworkNeedsPermission,
                        localNetworkDenied = ui.localNetworkDenied,
                        onIntent = onIntent,
                    )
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
