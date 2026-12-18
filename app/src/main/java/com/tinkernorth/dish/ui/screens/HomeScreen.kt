// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishGridColumnsFor
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class HomeScreenUi(
    val controllers: List<DishControllerCardUi>,
    val connections: List<DishPcCardUi>,
    val showNoControllersEmpty: Boolean,
    val scanningConnections: Boolean = false,
    val manualScanningConnections: Boolean = false,
    val localNetworkNeedsPermission: Boolean = false,
    val localNetworkDenied: Boolean = false,
    val discoveryBlockedByNetwork: Boolean = false,
)

internal fun homeShowsSeeAllControllers(ui: HomeScreenUi): Boolean = !ui.showNoControllersEmpty && ui.controllers.isNotEmpty()

internal fun homeShowsManageConnections(ui: HomeScreenUi): Boolean = ui.connections.isNotEmpty()

@Immutable
sealed interface HomeIntent {
    data object AddController : HomeIntent

    data object AddConnection : HomeIntent

    data object CustomConnection : HomeIntent

    data object RefreshConnections : HomeIntent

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

    data class ControllerContextMenu(
        val slotId: String,
        val actionId: String,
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

    data class ConnectionContextMenu(
        val connectionId: String,
        val actionId: String,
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
    controllerMenuItemsFor: (String) -> List<DishCardMenuItem> = { emptyList() },
    connectionMenuItemsFor: (String) -> List<DishCardMenuItem> = { emptyList() },
) {
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics)
    val contentBody: @Composable () -> Unit = {
        HomePullToRefreshContainer(
            canRefresh = homeCanPullToRefresh(ui),
            refreshing = homePullRefreshIndicatorActive(ui),
            onRefresh = { onIntent(HomeIntent.RefreshConnections) },
        ) {
            HomeAdaptiveColumns(
                ui = ui,
                listState = listState,
                showInlineHeader = !useMediumTopBar,
                headerAccessory = headerAccessory,
                controllerMenuItemsFor = controllerMenuItemsFor,
                connectionMenuItemsFor = connectionMenuItemsFor,
                onIntent = onIntent,
            )
        }
    }
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = stringResource(id = R.string.brand_name),
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            contentBody()
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            contentBody()
        }
    }
}

@Composable
private fun HomeAdaptiveColumns(
    ui: HomeScreenUi,
    listState: LazyListState,
    showInlineHeader: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    controllerMenuItemsFor: (String) -> List<DishCardMenuItem>,
    connectionMenuItemsFor: (String) -> List<DishCardMenuItem>,
    onIntent: (HomeIntent) -> Unit,
) {
    val metrics = currentDishWindowMetrics()
    val pageInset = metrics.pageInset
    val paneWidth =
        if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
            (metrics.width - NAVIGATION_RAIL_WIDTH).coerceAtLeast(0.dp)
        } else {
            metrics.width
        }
    val twoColumns = dishGridColumnsFor((paneWidth - pageInset * 2).coerceAtLeast(0.dp), maxColumns = 2) >= 2
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val bottomClearance = LocalDishBottomChromeClearance.current
    if (twoColumns) {
        HomeTwoColumnLayout(
            ui = ui,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            showInlineHeader = showInlineHeader,
            headerAccessory = headerAccessory,
            controllerMenuItemsFor = controllerMenuItemsFor,
            connectionMenuItemsFor = connectionMenuItemsFor,
            onIntent = onIntent,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        HomeSingleColumnLayout(
            ui = ui,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            showInlineHeader = showInlineHeader,
            headerAccessory = headerAccessory,
            controllerMenuItemsFor = controllerMenuItemsFor,
            connectionMenuItemsFor = connectionMenuItemsFor,
            onIntent = onIntent,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun HomePullToRefreshContainer(
    canRefresh: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (canRefresh) {
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            content()
        }
    } else {
        content()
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
    showInlineHeader: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    controllerMenuItemsFor: (String) -> List<DishCardMenuItem>,
    connectionMenuItemsFor: (String) -> List<DishCardMenuItem>,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalDishReduceMotion.current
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
            if (showInlineHeader) {
                item(key = "header", contentType = "home_header") {
                    HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
                }
            }
            homeControllerItems(
                controllers = ui.controllers,
                showNoControllersEmpty = ui.showNoControllersEmpty,
                showSeeAll = homeShowsSeeAllControllers(ui),
                reduceMotion = reduceMotion,
                menuItemsFor = controllerMenuItemsFor,
                onIntent = onIntent,
            )
            homeConnectionItems(
                ui = ui,
                reduceMotion = reduceMotion,
                menuItemsFor = connectionMenuItemsFor,
                onIntent = onIntent,
            )
        }
    }
}

private fun LazyListScope.homeControllerItems(
    controllers: List<DishControllerCardUi>,
    showNoControllersEmpty: Boolean,
    showSeeAll: Boolean,
    reduceMotion: Boolean,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "controllers_hdr", contentType = "section_header") {
        HomeControllersHeader(showAction = showSeeAll, onIntent = onIntent)
    }
    if (showNoControllersEmpty || controllers.isEmpty()) {
        item(key = "controllers_empty", contentType = "empty_card") {
            HomeEmptyControllersCard(onIntent = onIntent)
        }
    } else {
        items(
            items = controllers,
            key = { "ctrl:${it.id}" },
            contentType = { "controller_card" },
        ) { card ->
            HomeControllerCardItem(
                card = card,
                menuItems = menuItemsFor(card.id),
                onIntent = onIntent,
                modifier = Modifier.dishAnimateItem(this, reduceMotion),
            )
        }
    }
}

private fun LazyListScope.homeConnectionItems(
    ui: HomeScreenUi,
    reduceMotion: Boolean,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "connections_hdr", contentType = "section_header") {
        HomeConnectionsHeader(showAction = homeShowsManageConnections(ui), onIntent = onIntent)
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
            HomeConnectionCardItem(
                card = card,
                menuItems = menuItemsFor(card.id),
                onIntent = onIntent,
                modifier = Modifier.dishAnimateItem(this, reduceMotion),
            )
        }
    }
}

private val NAVIGATION_RAIL_WIDTH = 80.dp

@Composable
internal fun HomeTopHeaderRow(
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
