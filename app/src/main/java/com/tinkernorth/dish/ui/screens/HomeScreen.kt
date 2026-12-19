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
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishText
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
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    controllerBatteryBadge: (@Composable (String) -> Unit)? = null,
    controllerTelemetryFooter: (@Composable (String) -> Unit)? = null,
    connectionStatusSuffix: (@Composable (String) -> Unit)? = null,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)? = null,
) {
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics)
    val title = stringResource(id = R.string.brand_name)
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = title,
            listState = listState,
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            HomeScreenBody(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = true,
                headerAccessory = headerAccessory,
                onResolveControllerMenuItems = onResolveControllerMenuItems,
                onResolveConnectionMenuItems = onResolveConnectionMenuItems,
                controllerBatteryBadge = controllerBatteryBadge,
                controllerTelemetryFooter = controllerTelemetryFooter,
                connectionStatusSuffix = connectionStatusSuffix,
                connectionSessionTelemetry = connectionSessionTelemetry,
                onIntent = onIntent,
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            HomeScreenBody(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = false,
                headerAccessory = headerAccessory,
                onResolveControllerMenuItems = onResolveControllerMenuItems,
                onResolveConnectionMenuItems = onResolveConnectionMenuItems,
                controllerBatteryBadge = controllerBatteryBadge,
                controllerTelemetryFooter = controllerTelemetryFooter,
                connectionStatusSuffix = connectionStatusSuffix,
                connectionSessionTelemetry = connectionSessionTelemetry,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun HomeScreenBody(
    ui: HomeScreenUi,
    title: String,
    listState: LazyListState,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    HomePullToRefreshContainer(
        canRefresh = homeCanPullToRefresh(ui),
        refreshing = homePullRefreshIndicatorActive(ui),
        onRefresh = { onIntent(HomeIntent.RefreshConnections) },
    ) {
        HomeAdaptiveColumns(
            ui = ui,
            title = title,
            listState = listState,
            useMediumTopBar = useMediumTopBar,
            headerAccessory = headerAccessory,
            onResolveControllerMenuItems = onResolveControllerMenuItems,
            onResolveConnectionMenuItems = onResolveConnectionMenuItems,
            controllerBatteryBadge = controllerBatteryBadge,
            controllerTelemetryFooter = controllerTelemetryFooter,
            connectionStatusSuffix = connectionStatusSuffix,
            connectionSessionTelemetry = connectionSessionTelemetry,
            onIntent = onIntent,
        )
    }
}

@Composable
private fun HomeAdaptiveColumns(
    ui: HomeScreenUi,
    title: String,
    listState: LazyListState,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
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
            title = title,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            useMediumTopBar = useMediumTopBar,
            headerAccessory = headerAccessory,
            onResolveControllerMenuItems = onResolveControllerMenuItems,
            onResolveConnectionMenuItems = onResolveConnectionMenuItems,
            controllerBatteryBadge = controllerBatteryBadge,
            controllerTelemetryFooter = controllerTelemetryFooter,
            connectionStatusSuffix = connectionStatusSuffix,
            connectionSessionTelemetry = connectionSessionTelemetry,
            onIntent = onIntent,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        HomeSingleColumnLayout(
            ui = ui,
            title = title,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            bottomClearance = bottomClearance,
            compactHeight = metrics.isCompactHeight,
            useMediumTopBar = useMediumTopBar,
            headerAccessory = headerAccessory,
            onResolveControllerMenuItems = onResolveControllerMenuItems,
            onResolveConnectionMenuItems = onResolveConnectionMenuItems,
            controllerBatteryBadge = controllerBatteryBadge,
            controllerTelemetryFooter = controllerTelemetryFooter,
            connectionStatusSuffix = connectionStatusSuffix,
            connectionSessionTelemetry = connectionSessionTelemetry,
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
    val pullState = rememberPullToRefreshState()
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .pullToRefresh(
                    isRefreshing = refreshing,
                    state = pullState,
                    enabled = canRefresh,
                    onRefresh = onRefresh,
                ),
    ) {
        content()
        if (canRefresh) {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Composable
private fun HomeSingleColumnLayout(
    ui: HomeScreenUi,
    title: String,
    listState: LazyListState,
    pageInset: Dp,
    verticalPad: Dp,
    bottomClearance: Dp,
    compactHeight: Boolean,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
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
                    top = if (useMediumTopBar) 0.dp else verticalPad,
                    end = pageInset,
                    bottom = verticalPad + bottomClearance,
                ),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier =
                Modifier
                    .widthIn(max = DishLayout.contentMaxReading)
                    .fillMaxSize(),
        ) {
            if (useMediumTopBar) {
                item(key = "expanded_title", contentType = "expanded_title") {
                    DishCollapsingExpandedTitle(title = title, listState = listState)
                }
            } else {
                item(key = "header", contentType = "home_header") {
                    HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
                }
            }
            homeControllerItems(
                controllers = ui.controllers,
                showNoControllersEmpty = ui.showNoControllersEmpty,
                showSeeAll = homeShowsSeeAllControllers(ui),
                reduceMotion = reduceMotion,
                onResolveMenuItems = onResolveControllerMenuItems,
                batteryBadge = controllerBatteryBadge,
                telemetryFooter = controllerTelemetryFooter,
                onIntent = onIntent,
            )
            homeConnectionItems(
                ui = ui,
                reduceMotion = reduceMotion,
                onResolveMenuItems = onResolveConnectionMenuItems,
                statusSuffix = connectionStatusSuffix,
                sessionTelemetry = connectionSessionTelemetry,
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
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    batteryBadge: (@Composable (String) -> Unit)?,
    telemetryFooter: (@Composable (String) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "controllers_hdr", contentType = "section_header") {
        HomeControllersHeader(showAction = showSeeAll, onIntent = onIntent)
    }
    if (showNoControllersEmpty || controllers.isEmpty()) {
        item(key = "controllers_empty", contentType = "controllers_empty_card") {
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
                onResolveMenuItems = onResolveMenuItems,
                batteryBadge = batteryBadge,
                telemetryFooter = telemetryFooter,
                onIntent = onIntent,
                modifier = Modifier.dishAnimateItem(this, reduceMotion),
            )
        }
    }
}

private fun LazyListScope.homeConnectionItems(
    ui: HomeScreenUi,
    reduceMotion: Boolean,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    statusSuffix: (@Composable (String) -> Unit)?,
    sessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "connections_hdr", contentType = "section_header") {
        HomeConnectionsHeader(showAction = homeShowsManageConnections(ui), onIntent = onIntent)
    }
    if (ui.connections.isEmpty()) {
        val emptyType = if (ui.localNetworkNeedsPermission) "connections_primer_card" else "connections_empty_card"
        item(key = "connections_empty", contentType = emptyType) {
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
                onResolveMenuItems = onResolveMenuItems,
                statusSuffix = statusSuffix,
                sessionTelemetry = sessionTelemetry,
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
        DishText(
            text = stringResource(id = R.string.brand_name),
            style = if (compactHeight) DishType.title else DishType.display,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        headerAccessory?.invoke()
    }
}
