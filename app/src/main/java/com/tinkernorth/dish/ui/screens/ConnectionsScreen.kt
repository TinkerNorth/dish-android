// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPinnedPageTitle
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Connections place (D-62, D-66, D-68, D-70, D-80, D-83): strict 2D two-pane gate (`>= 840 dp × >= 480 dp`),
 * reading/grid width caps (`680 dp` / `1440 dp`), optional title suppression when hosted under a
 * standalone activity toolbar, steady foreground scanning loaders, paired-above-found section
 * ordering, and explicit non-duplicated three-way CTA grammar.
 */
@Composable
fun ConnectionsScreen(
    ui: ConnectionsScreenUi,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
    onBlockerAction: (String) -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    detailPane: @Composable (showBackButton: Boolean, connectionId: String?) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    showTitle: Boolean = true,
    extraBottomPadding: Dp = DishSpace.s0,
    headerAccessory: (@Composable () -> Unit)? = null,
    onGetSatellite: () -> Unit = {},
    onGrantLocalNetwork: () -> Unit = {},
    onOpenLocalNetworkSettings: () -> Unit = {},
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    onCardMenuAction: (String, String) -> Unit = { _, _ -> },
    statusSuffix: (@Composable (String) -> Unit)? = null,
    sessionTelemetry: (@Composable (DishPcCardUi) -> Unit)? = null,
) {
    val isTv = LocalIsTelevision.current
    val twoPane = !isTv && currentDishWindowMetrics().supportsTwoPane
    val callbacks =
        ConnectionsListCallbacks(
            onScan = onScan,
            onAddByAddress = onAddByAddress,
            onAddBluetooth = onAddBluetooth,
            onGetSatellite = onGetSatellite,
            onGrantLocalNetwork = onGrantLocalNetwork,
            onOpenLocalNetworkSettings = onOpenLocalNetworkSettings,
            onBlockerAction = onBlockerAction,
            card =
                ConnectionCardCallbacks(
                    onSelectConnection = onSelectConnection,
                    onPrimaryAction = onPrimaryAction,
                    onSecondaryAction = onSecondaryAction,
                    onResolveMenuItems = onResolveMenuItems,
                    onCardMenuAction = onCardMenuAction,
                    statusSuffix = statusSuffix,
                    sessionTelemetry = sessionTelemetry,
                ),
            isTv = isTv,
        )
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        if (twoPane) {
            DishTwoPaneListDetailScaffold(
                hasSelection = ui.selectedConnectionId != null,
                listPane = {
                    ConnectionsListPane(
                        ui = ui,
                        listState = listState,
                        showTitle = showTitle,
                        extraBottomPadding = extraBottomPadding,
                        headerAccessory = headerAccessory,
                        callbacks = callbacks,
                        modifier = Modifier.fillMaxSize(),
                    )
                },
                detailPane = { detailPane(false, ui.selectedConnectionId) },
            )
        } else {
            ConnectionsSinglePaneBody(
                ui = ui,
                listState = listState,
                showTitle = showTitle,
                extraBottomPadding = extraBottomPadding,
                headerAccessory = headerAccessory,
                callbacks = callbacks,
                detailPane = detailPane,
            )
        }
    }
}

@Composable
private fun ConnectionsSinglePaneBody(
    ui: ConnectionsScreenUi,
    listState: LazyListState,
    showTitle: Boolean,
    extraBottomPadding: Dp,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ConnectionsListCallbacks,
    detailPane: @Composable (showBackButton: Boolean, connectionId: String?) -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    val isTv = LocalIsTelevision.current
    val tabActive = LocalTvTabActive.current
    val drawerExpanded = LocalTvDrawerExpanded.current
    val drawerClosedToken = LocalTvDrawerClosedToken.current
    val listFocusRequester = remember { FocusRequester() }
    val detailFocusRequester = remember { FocusRequester() }
    val firstHeaderFocusRequester = remember { FocusRequester() }

    if (isTv) {
        LaunchedEffect(ui.selectedConnectionId, tabActive, drawerExpanded, drawerClosedToken) {
            if (tabActive && !drawerExpanded) {
                val target = if (ui.selectedConnectionId != null) detailFocusRequester else listFocusRequester
                if (!target.requestFocusWithRetry() && ui.selectedConnectionId == null) {
                    firstHeaderFocusRequester.requestFocusWithRetry()
                }
            }
        }
    }

    AnimatedContent(
        targetState = ui.selectedConnectionId,
        transitionSpec = {
            dishContentTransform(
                direction = classifyListDetailTransition(initialState, targetState),
                reduceMotion = reduceMotion,
            )
        },
        label = "connections_list_detail",
        modifier = Modifier.fillMaxSize(),
    ) { animatedConnectionId ->
        ConnectionsSinglePaneSlot(
            isTv = isTv,
            paneActive = animatedConnectionId == ui.selectedConnectionId,
            animatedConnectionId = animatedConnectionId,
            listFocusRequester = listFocusRequester,
            listFallbackFocusRequester = firstHeaderFocusRequester,
            detailFocusRequester = detailFocusRequester,
            listContent = { paneModifier ->
                CompositionLocalProvider(LocalTvFirstFocusRequester provides firstHeaderFocusRequester) {
                    ConnectionsListPane(
                        ui = ui,
                        listState = listState,
                        showTitle = showTitle,
                        extraBottomPadding = extraBottomPadding,
                        headerAccessory = headerAccessory,
                        callbacks = callbacks,
                        modifier = paneModifier,
                    )
                }
            },
            detailPane = detailPane,
        )
    }
}

@Composable
private fun ConnectionsListPane(
    ui: ConnectionsScreenUi,
    listState: LazyListState,
    showTitle: Boolean,
    extraBottomPadding: Dp,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ConnectionsListCallbacks,
    modifier: Modifier = Modifier,
) {
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val compact = metrics.isCompactHeight
    val scanLabelRes = if (ui.hasAnyCards || compact) R.string.connections_searching else R.string.connections_looking_for_network
    val scanLabel = if (connectionsScanActive(ui)) stringResource(id = scanLabelRes) else null
    val plan =
        resolveConnectionsPaneHeaderPlan(
            title = stringResource(id = R.string.nav_connections),
            scanLabel = scanLabel,
            isTv = isTv,
            compact = compact,
            showTitle = showTitle,
            headerAccessory = headerAccessory,
        )
    Column(modifier = modifier.fillMaxSize()) {
        if (showTitle && !plan.foldTitleIntoList) {
            ConnectionsPinnedHeader(
                title = plan.title,
                compact = compact,
                inlineScan = plan.inlineScan,
                scanLabel = plan.scanLabel,
                updateAccessory = plan.pinnedUpdateAccessory,
                modifier = Modifier.connectionsTitleModifier(isTv, metrics.listPanePageInset),
            )
        }
        CompositionLocalProvider(LocalConnectionsStandaloneHost provides !showTitle) {
            ConnectionsListContent(
                ui = ui,
                scanLabel = plan.scanLabel,
                listState = listState,
                compactHeight = compact,
                showScanBelowTitle = !plan.inlineScan,
                headerAccessory = plan.listHeaderAccessory,
                extraBottomPadding = extraBottomPadding,
                callbacks = callbacks,
                foldedTitleSpec = plan.foldedSpec,
            )
        }
    }
}

private fun Modifier.connectionsTitleModifier(
    isTv: Boolean,
    inset: Dp,
): Modifier = if (isTv) padding(start = TV_HALO_GUTTER, top = TV_SAFE_VERTICAL, end = TV_SAFE_HORIZONTAL) else padding(horizontal = inset)

@Composable
private fun ConnectionsPinnedHeader(
    title: String,
    compact: Boolean,
    inlineScan: Boolean,
    scanLabel: String?,
    updateAccessory: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    DishPinnedPageTitle(
        title = title,
        compactHeight = compact,
        compactStyle = DishType.heading,
        wrapTrailingLabel = inlineScan,
        modifier = modifier,
    ) {
        if (inlineScan && scanLabel != null) {
            DishLinearIndeterminateBar(label = scanLabel)
        } else if (updateAccessory != null) {
            updateAccessory()
        }
    }
}

@Composable
private fun ConnectionsListContent(
    ui: ConnectionsScreenUi,
    scanLabel: String?,
    listState: LazyListState,
    compactHeight: Boolean,
    showScanBelowTitle: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    extraBottomPadding: Dp,
    callbacks: ConnectionsListCallbacks,
    foldedTitleSpec: ConnectionsFoldedTitleSpec? = null,
) {
    val isTv = LocalIsTelevision.current
    val reduceMotion = LocalDishReduceMotion.current
    val inset = currentDishWindowMetrics().listPanePageInset
    val standaloneHost = LocalConnectionsStandaloneHost.current
    val contentPadding = rememberConnectionsListPadding(isTv, inset, compactHeight, extraBottomPadding, standaloneHost)
    val canRefresh = !isTv && connectionsCanPullToRefresh(ui)
    val refreshing = !isTv && connectionsPullRefreshIndicatorActive(ui)
    val pullState = rememberPullToRefreshState()
    if (showScanBelowTitle && scanLabel != null && foldedTitleSpec == null) {
        DishLinearIndeterminateBar(label = scanLabel, modifier = Modifier.connectionsScanBarPadding(isTv, standaloneHost, inset))
    }
    Box(
        modifier = Modifier.fillMaxSize().pullToRefresh(refreshing, pullState, enabled = canRefresh, onRefresh = callbacks.onScan),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = Modifier.fillMaxSize(),
        ) {
            connectionsFoldedTitleItem(foldedTitleSpec = foldedTitleSpec, scanLabel = scanLabel)
            item(key = "hdr", contentType = "connections_header") {
                ConnectionsHeaderBar(
                    showInlineAccessory = headerAccessory != null,
                    compactHeight = compactHeight,
                    headerActions = connectionsHeaderActionsFor(ui),
                    headerAccessory = headerAccessory,
                    callbacks = callbacks,
                )
            }
            items(items = ui.blockers, key = { "blk:${it.id}" }, contentType = { "blocker_card" }) { blocker ->
                DishBlockerCard(
                    title = blocker.title,
                    body = blocker.body,
                    actionLabel = blocker.actionLabel,
                    onAction = { callbacks.onBlockerAction(blocker.id) },
                    tone = blocker.tone,
                    modifier = Modifier.tvLeftEdgeOpensDrawer(),
                )
            }
            connectionsListBodyItems(ui = ui, activeScan = scanLabel != null, reduceMotion = reduceMotion, callbacks = callbacks)
        }
        if (canRefresh) {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Stable
internal data class ConnectionsListCallbacks(
    val onScan: () -> Unit,
    val onAddByAddress: () -> Unit,
    val onAddBluetooth: () -> Unit,
    val onGetSatellite: () -> Unit,
    val onGrantLocalNetwork: () -> Unit,
    val onOpenLocalNetworkSettings: () -> Unit,
    val onBlockerAction: (String) -> Unit,
    val card: ConnectionCardCallbacks,
    val isTv: Boolean = false,
)

@Stable
internal data class ConnectionCardCallbacks(
    val onSelectConnection: (String) -> Unit,
    val onPrimaryAction: (String) -> Unit,
    val onSecondaryAction: (String) -> Unit,
    val onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    val onCardMenuAction: (String, String) -> Unit,
    val statusSuffix: (@Composable (String) -> Unit)?,
    val sessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
)

private fun LazyListScope.connectionsListBodyItems(
    ui: ConnectionsScreenUi,
    activeScan: Boolean,
    reduceMotion: Boolean,
    callbacks: ConnectionsListCallbacks,
) {
    if (ui.localNetworkNeedsPermission) {
        item(key = "local_network_primer", contentType = "primer_card") {
            ConnectionsLocalNetworkPrimerCard(localNetworkDenied = ui.localNetworkDenied, callbacks = callbacks)
        }
    }
    connectionsBodySectionOrder(ui).forEach { section ->
        when (section) {
            ConnectionsBodySectionKind.EMPTY ->
                item(key = "empty", contentType = "empty_discovery_canvas") {
                    ConnectionsEmptyDiscoveryCanvas(
                        scanning = activeScan,
                        supportsBluetoothHost = ui.supportsBluetoothHost,
                        onGetSatellite = callbacks.onGetSatellite,
                    )
                }
            ConnectionsBodySectionKind.PAIRED_HEADER ->
                item(key = "paired_header", contentType = "section_eyebrow") {
                    DishEyebrow(
                        text = stringResource(id = R.string.dish_paired),
                        modifier = Modifier.padding(top = DishSpace.s2),
                    )
                }
            ConnectionsBodySectionKind.FOUND_HEADER ->
                item(key = "found_header", contentType = "section_eyebrow") {
                    ConnectionsSearchingSectionHeader(
                        activeScan = activeScan,
                        hasResults = ui.foundCards.isNotEmpty(),
                        onGetSatellite = callbacks.onGetSatellite,
                    )
                }
            ConnectionsBodySectionKind.PAIRED_CARDS ->
                connectionsSectionCards(ui.pairedCards, ui.selectedConnectionId, "tv_paired", callbacks.isTv, reduceMotion, callbacks.card)
            ConnectionsBodySectionKind.FOUND_CARDS ->
                connectionsSectionCards(ui.foundCards, ui.selectedConnectionId, "tv_found", callbacks.isTv, reduceMotion, callbacks.card)
        }
    }
}

@Composable
internal fun ConnectionsCardRow(
    card: DishPcCardUi,
    selected: Boolean,
    callbacks: ConnectionCardCallbacks,
    modifier: Modifier = Modifier,
) {
    val displayCard = if (card.selected == selected) card else card.copy(selected = selected)
    val resolver = callbacks.onResolveMenuItems
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (resolver != null) {
            remember(card.id, resolver) { { resolver(card.id) } }
        } else {
            null
        }
    DishPcCard(
        ui = displayCard,
        onOpenDetail = { callbacks.onSelectConnection(card.id) },
        onPrimaryAction = { callbacks.onPrimaryAction(card.id) },
        onSecondaryAction = { callbacks.onSecondaryAction(card.id) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { callbacks.onCardMenuAction(card.id, it) },
        statusSuffix = callbacks.statusSuffix?.let { leaf -> { leaf(card.id) } },
        sessionTelemetry = callbacks.sessionTelemetry?.let { leaf -> { leaf(displayCard) } },
        modifier = modifier,
    )
}

@Composable
private fun ConnectionsHeaderBar(
    showInlineAccessory: Boolean,
    compactHeight: Boolean,
    headerActions: ConnectionsHeaderActionsUi,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ConnectionsListCallbacks,
) {
    val firstHeaderFocusRequester = LocalTvFirstFocusRequester.current
    val hGap = if (callbacks.isTv) DishSpace.s12 else DishSpace.s3
    val vGap =
        if (callbacks.isTv) {
            DishSpace.s8
        } else if (compactHeight) {
            DishSpace.s1
        } else {
            DishSpace.s3
        }
    val firstTarget = firstHeaderFocusFor(headerActions)
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .tvLeftEdgeOpensDrawer()
                .padding(top = if (callbacks.isTv) DishSpace.s2 else DishSpace.s0, bottom = DishSpace.s2),
    ) {
        if (showInlineAccessory) headerAccessory?.invoke()
        DishWrapRow(horizontalSpacing = hGap, verticalSpacing = vGap, verticalAlignment = Alignment.CenterVertically) {
            if (headerActions.showCustomConnection) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = callbacks.onAddByAddress,
                    iconRes = R.drawable.ic_add,
                    modifier = Modifier.headerFocusIf(firstTarget == ConnectionsHeaderFirstFocus.CUSTOM, firstHeaderFocusRequester),
                )
            }
            if (headerActions.showPairBluetooth) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_pair_bluetooth),
                    onClick = callbacks.onAddBluetooth,
                    iconRes = R.drawable.ic_bluetooth,
                    modifier = Modifier.headerFocusIf(firstTarget == ConnectionsHeaderFirstFocus.BLUETOOTH, firstHeaderFocusRequester),
                )
            }
            if (headerActions.showScanAgain) {
                val scanLabelRes = if (headerActions.scanningInProgress) R.string.action_scanning else R.string.dish_scan_again
                DishTonalButton(
                    text = stringResource(id = scanLabelRes),
                    onClick = callbacks.onScan,
                    enabled = headerActions.scanEnabled,
                    iconRes = R.drawable.ic_refresh,
                    modifier = Modifier.headerFocusIf(firstTarget == ConnectionsHeaderFirstFocus.SCAN, firstHeaderFocusRequester),
                )
            }
        }
    }
}
