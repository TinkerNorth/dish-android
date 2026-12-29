// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPinnedPageTitle
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.LocalDishCanvasWidth
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishCompactUpdateFits
import com.tinkernorth.dish.ui.kit.dishGridColumnsFor
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class HomeScreenUi(
    val playCards: DishList<DishPlayCardUi> = emptyDishList(),
    val bindings: DishList<DishBindingCardUi> = emptyDishList(),
    val controllers: DishList<DishControllerCardUi> = emptyDishList(),
    val connections: DishList<DishPcCardUi> = emptyDishList(),
    val manualScanningConnections: Boolean = false,
    val localNetworkNeedsPermission: Boolean = false,
    val localNetworkDenied: Boolean = false,
    val discoveryBlockedByNetwork: Boolean = false,
)

internal fun homeShowsHeaderAddBinding(ui: HomeScreenUi): Boolean =
    ui.playCards.isNotEmpty() || ui.bindings.isNotEmpty() || ui.controllers.isNotEmpty() || ui.connections.isNotEmpty()

@Immutable
sealed interface HomeIntent {
    data object AddBinding : HomeIntent

    data object OpenConnections : HomeIntent

    data object GrantLocalNetwork : HomeIntent

    data object OpenLocalNetworkSettings : HomeIntent

    data object RefreshConnections : HomeIntent

    data class OpenBinding(
        val slotId: String,
    ) : HomeIntent

    data class BindingContextMenu(
        val slotId: String,
        val actionId: String,
    ) : HomeIntent

    data class OpenPlayDetail(
        val connectionId: String,
    ) : HomeIntent

    data class PlayTile(
        val connectionId: String,
        val appId: String,
    ) : HomeIntent

    data class PlaySoundToggle(
        val connectionId: String,
        val currentlyOn: Boolean,
    ) : HomeIntent

    data class PlayStop(
        val connectionId: String,
    ) : HomeIntent

    data class PlayFix(
        val connectionId: String,
    ) : HomeIntent

    data class PlayContextMenu(
        val connectionId: String,
        val actionId: String,
    ) : HomeIntent

    data class OpenPlayDestination(
        val connectionId: String,
    ) : HomeIntent

    data class PlayLiveAction(
        val connectionId: String,
        val actionId: String,
    ) : HomeIntent

    data class FocusPlayLane(
        val connectionId: String,
    ) : HomeIntent
}

@Stable
internal data class HomeCardCallbacks(
    val controllers: ControllerCardCallbacks,
    val connections: ConnectionCardCallbacks,
    val onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    val onResolvePlayMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    val bindingBatteryBadge: (@Composable (String) -> Unit)? = null,
    val bindingTelemetryFooter: (@Composable (String) -> Unit)? = null,
)

@Composable
internal fun HomeScreen(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    cards: HomeCardCallbacks,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    if (LocalIsTelevision.current) {
        TvHomeScreen(
            ui = ui,
            listState = listState,
            cards = cards,
            onIntent = onIntent,
            modifier = modifier,
        )
        return
    }
    val metrics = currentDishWindowMetrics()
    val title = stringResource(id = R.string.brand_name)
    val showAdd = homeShowsHeaderAddBinding(ui)
    if (!showAdd && dishUsesMediumTopAppBar(metrics = metrics)) {
        DishMediumTopAppBarContainer(
            title = title,
            listState = listState,
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            HomeScreenBody(ui, cards, listState, title, onIntent)
        }
    } else {
        val pinUpdate = headerAccessory != null && dishCompactUpdateFits(title, DishType.title, hasPageAction = showAdd)
        val update = if (pinUpdate) headerAccessory else null
        if (metrics.isCompactHeight) {
            HomeInventoryList(ui, cards, listState, onIntent, collapsingTitle = false) {
                item(key = "compact_home_header", contentType = "home_header") {
                    HomeHeaderRowWithActions(compactHeight = true, showAdd = showAdd, update = update, onIntent = onIntent)
                }
                if (!pinUpdate && headerAccessory != null) {
                    item(key = "update", contentType = "update") { headerAccessory() }
                }
            }
        } else {
            Column(modifier = modifier.fillMaxSize()) {
                Box(modifier = Modifier.padding(horizontal = metrics.pageInset)) {
                    HomeHeaderRowWithActions(compactHeight = false, showAdd = showAdd, update = update, onIntent = onIntent)
                }
                HomeInventoryList(ui, cards, listState, onIntent, collapsingTitle = false) {
                    if (!pinUpdate && headerAccessory != null) {
                        item(key = "update", contentType = "update") { headerAccessory() }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeaderRowWithActions(
    compactHeight: Boolean,
    showAdd: Boolean,
    update: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    HomeTopHeaderRow(compactHeight = compactHeight) {
        if (showAdd) {
            HomeHeaderActions(update, onIntent)
        } else {
            update?.invoke()
        }
    }
}

@Composable
private fun HomeScreenBody(
    ui: HomeScreenUi,
    cards: HomeCardCallbacks,
    listState: LazyListState,
    expandedTitle: String,
    onIntent: (HomeIntent) -> Unit,
) {
    HomeInventoryList(ui, cards, listState, onIntent, collapsingTitle = true) {
        item(key = "expanded_title", contentType = "expanded_title") {
            DishCollapsingExpandedTitle(title = expandedTitle, listState = listState)
        }
    }
}

@Composable
private fun HomeInventoryList(
    ui: HomeScreenUi,
    cards: HomeCardCallbacks,
    listState: LazyListState,
    onIntent: (HomeIntent) -> Unit,
    collapsingTitle: Boolean,
    header: LazyListScope.() -> Unit,
) {
    val metrics = currentDishWindowMetrics()
    val density = LocalDensity.current
    val measuredWidthPx = LocalDishCanvasWidth.current.widthPx
    val effectiveCanvas =
        if (measuredWidthPx > 0) {
            with(density) { measuredWidthPx.toDp() }
        } else {
            metrics.width - if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) NAVIGATION_RAIL_WIDTH else 0.dp
        }
    val available = (effectiveCanvas - metrics.pageInset * 2).coerceAtLeast(0.dp)
    val columns = dishGridColumnsFor(available, maxColumns = 2)
    val maxWidth = if (columns == 2) DishLayout.contentMaxGrid else DishLayout.contentMaxReading
    val reduceMotion = LocalDishReduceMotion.current
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val contentPadding =
        rememberDishClearedContentPadding(
            start = metrics.pageInset,
            top = if (collapsingTitle) DishSpace.s0 else verticalPad,
            end = metrics.pageInset,
            baseBottom = verticalPad,
        )
    HomePullToRefreshContainer(
        canRefresh = homeCanPullToRefresh(ui),
        refreshing = homePullRefreshIndicatorActive(ui),
        onRefresh = { onIntent(HomeIntent.RefreshConnections) },
    ) {
        Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
                modifier = Modifier.widthIn(max = maxWidth).fillMaxSize(),
            ) {
                header()
                homeSections(ui, cards, columns, reduceMotion, onIntent)
            }
        }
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

private val NAVIGATION_RAIL_WIDTH = 80.dp

@Composable
internal fun HomeTopHeaderRow(
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
) {
    DishPinnedPageTitle(
        title = stringResource(id = R.string.brand_name),
        compactHeight = compactHeight,
    ) {
        headerAccessory?.invoke()
    }
}
