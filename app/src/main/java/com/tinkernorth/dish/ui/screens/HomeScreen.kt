// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishGridColumnsFor
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Calm interactive `N-1` readiness strip shown above `Bindings` on Place 1 Home (D-88).
 */
@Immutable
data class HomeReadinessStripUi(
    val label: String,
    val mark: DishMarkKind = DishMarkKind.DOT,
    val tone: DishTone = DishTone.PRIMARY,
)

/**
 * Pure-Bindings Home UI snapshot (D-88): holds active bindings plus optional top calm readiness
 * strips for ready connections (while idle) and connected unbound physical controllers.
 */
@Immutable
data class HomeScreenUi(
    val bindings: DishList<DishBindingCardUi> = emptyDishList(),
    val readyConnectionsStrip: HomeReadinessStripUi? = null,
    val unboundControllersStrip: HomeReadinessStripUi? = null,
    val singleUnboundControllerSlotId: String? = null,
    val isStreaming: Boolean = false,
    val manualScanningConnections: Boolean = false,
    val localNetworkNeedsPermission: Boolean = false,
    val localNetworkDenied: Boolean = false,
    val discoveryBlockedByNetwork: Boolean = false,
)

internal fun homeShowsHeaderAddBinding(ui: HomeScreenUi): Boolean = ui.bindings.isNotEmpty()

internal fun buildHomeReadinessStrips(
    context: Context,
    mainUi: MainUiState,
    connections: List<ConnectionSummary>,
): Triple<HomeReadinessStripUi?, HomeReadinessStripUi?, String?> {
    val streaming =
        mainUi.slots.any { slot ->
            !slot.isDisconnecting && isSlotStreaming(slot.boundStatus, mainUi.slotAssignments[slot.id])
        }
    val readyConns = connections.filter { it.live == LinkState.Connected || it.live == LinkState.Ready }
    val readyStrip =
        if (!streaming && readyConns.isNotEmpty()) {
            val hasBluetooth = readyConns.any { it.kind == ConnectionKind.BLUETOOTH }
            val single = readyConns.singleOrNull()
            val label =
                when {
                    single != null -> context.getString(R.string.home_ready_single, single.label)
                    hasBluetooth ->
                        context.resources.getQuantityString(R.plurals.home_connections_ready, readyConns.size, readyConns.size)
                    else ->
                        context.resources.getQuantityString(R.plurals.home_pcs_ready, readyConns.size, readyConns.size)
                }
            HomeReadinessStripUi(label = label, mark = DishMarkKind.DOT, tone = DishTone.SUCCESS)
        } else {
            null
        }
    val unboundPhysical =
        mainUi.slots.filter { slot ->
            slot.inputType == SlotInputType.PHYSICAL &&
                !slot.isDisconnecting &&
                slot.boundConnectionId == null
        }
    val unboundStrip =
        if (unboundPhysical.isNotEmpty()) {
            val label =
                context.resources.getQuantityString(
                    R.plurals.home_controllers_ready_to_bind,
                    unboundPhysical.size,
                    unboundPhysical.size,
                )
            HomeReadinessStripUi(label = label, mark = DishMarkKind.RING, tone = DishTone.PRIMARY)
        } else {
            null
        }
    val singleUnboundId = unboundPhysical.singleOrNull()?.id
    return Triple(readyStrip, unboundStrip, singleUnboundId)
}

@Immutable
sealed interface HomeIntent {
    data object AddBinding : HomeIntent

    data object RefreshConnections : HomeIntent

    data object OpenReadyConnections : HomeIntent

    data class OpenUnboundControllers(
        val singleSlotId: String?,
    ) : HomeIntent

    data class OpenBinding(
        val slotId: String,
    ) : HomeIntent

    data class BindingPrimary(
        val slotId: String,
    ) : HomeIntent

    data class BindingEdit(
        val slotId: String,
    ) : HomeIntent

    data class BindingFix(
        val slotId: String,
    ) : HomeIntent

    data class BindingContextMenu(
        val slotId: String,
        val actionId: String,
    ) : HomeIntent
}

/**
 * Place 1 Home (D-88): pure Bindings view with top calm `N-1` readiness strips, `B0` empty state
 * (`No active bindings` + filled `Add a binding`), and 1-column / 2-column `DishBindingCard` grid.
 */
@Composable
fun HomeScreen(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    headerAccessory: (@Composable () -> Unit)? = null,
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    bindingBatteryBadge: (@Composable (String) -> Unit)? = null,
    bindingTelemetryFooter: (@Composable (String) -> Unit)? = null,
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
                onResolveBindingMenuItems = onResolveBindingMenuItems,
                bindingBatteryBadge = bindingBatteryBadge,
                bindingTelemetryFooter = bindingTelemetryFooter,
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
                onResolveBindingMenuItems = onResolveBindingMenuItems,
                bindingBatteryBadge = bindingBatteryBadge,
                bindingTelemetryFooter = bindingTelemetryFooter,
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
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    bindingBatteryBadge: (@Composable (String) -> Unit)?,
    bindingTelemetryFooter: (@Composable (String) -> Unit)?,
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
            onResolveBindingMenuItems = onResolveBindingMenuItems,
            bindingBatteryBadge = bindingBatteryBadge,
            bindingTelemetryFooter = bindingTelemetryFooter,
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
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    bindingBatteryBadge: (@Composable (String) -> Unit)?,
    bindingTelemetryFooter: (@Composable (String) -> Unit)?,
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
    if (twoColumns) {
        HomeTwoColumnLayout(
            ui = ui,
            title = title,
            listState = listState,
            pageInset = pageInset,
            verticalPad = verticalPad,
            compactHeight = metrics.isCompactHeight,
            useMediumTopBar = useMediumTopBar,
            headerAccessory = headerAccessory,
            onResolveBindingMenuItems = onResolveBindingMenuItems,
            bindingBatteryBadge = bindingBatteryBadge,
            bindingTelemetryFooter = bindingTelemetryFooter,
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
            compactHeight = metrics.isCompactHeight,
            useMediumTopBar = useMediumTopBar,
            headerAccessory = headerAccessory,
            onResolveBindingMenuItems = onResolveBindingMenuItems,
            bindingBatteryBadge = bindingBatteryBadge,
            bindingTelemetryFooter = bindingTelemetryFooter,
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
    compactHeight: Boolean,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    bindingBatteryBadge: (@Composable (String) -> Unit)?,
    bindingTelemetryFooter: (@Composable (String) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalDishReduceMotion.current
    val contentPadding =
        rememberDishClearedContentPadding(
            start = pageInset,
            top = if (useMediumTopBar) 0.dp else verticalPad,
            end = pageInset,
            baseBottom = verticalPad,
        )
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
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
            homeReadinessStripItems(ui = ui, onIntent = onIntent)
            homeBindingItems(
                bindings = ui.bindings,
                showAddAction = homeShowsHeaderAddBinding(ui),
                reduceMotion = reduceMotion,
                onResolveMenuItems = onResolveBindingMenuItems,
                batteryBadge = bindingBatteryBadge,
                telemetryFooter = bindingTelemetryFooter,
                onIntent = onIntent,
            )
        }
    }
}

internal fun LazyListScope.homeReadinessStripItems(
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    val readyStrip = ui.readyConnectionsStrip
    if (readyStrip != null) {
        item(key = "strip_ready_connections", contentType = "readiness_strip") {
            HomeReadinessStripRow(
                strip = readyStrip,
                intent = HomeIntent.OpenReadyConnections,
                onIntent = onIntent,
            )
        }
    }
    val unboundStrip = ui.unboundControllersStrip
    if (unboundStrip != null) {
        item(key = "strip_unbound_controllers", contentType = "readiness_strip") {
            HomeReadinessStripRow(
                strip = unboundStrip,
                intent = HomeIntent.OpenUnboundControllers(ui.singleUnboundControllerSlotId),
                onIntent = onIntent,
            )
        }
    }
}

private fun LazyListScope.homeBindingItems(
    bindings: DishList<DishBindingCardUi>,
    showAddAction: Boolean,
    reduceMotion: Boolean,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    batteryBadge: (@Composable (String) -> Unit)?,
    telemetryFooter: (@Composable (String) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    item(key = "bindings_hdr", contentType = "section_header") {
        HomeBindingsHeader(showAction = showAddAction, onIntent = onIntent)
    }
    if (bindings.isEmpty()) {
        item(key = "bindings_empty", contentType = "bindings_empty_card") {
            HomeEmptyBindingsCard(onIntent = onIntent)
        }
    } else {
        items(
            items = bindings,
            key = { "bind:${it.id}" },
            contentType = { "binding_card" },
        ) { card ->
            HomeBindingCardItem(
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
