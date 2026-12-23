// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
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
    val twoPane = currentDishWindowMetrics().supportsTwoPane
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
        if (animatedConnectionId != null) {
            detailPane(true, animatedConnectionId)
        } else {
            Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
                ConnectionsListPane(
                    ui = ui,
                    listState = listState,
                    showTitle = showTitle,
                    extraBottomPadding = extraBottomPadding,
                    headerAccessory = headerAccessory,
                    callbacks = callbacks,
                    modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
                )
            }
        }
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
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics, showTitle = showTitle)
    val title = stringResource(id = R.string.nav_connections)
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = title,
            listState = listState,
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            ConnectionsListContent(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = true,
                showInlineTitle = false,
                inlineHeaderAccessory = null,
                extraBottomPadding = extraBottomPadding,
                callbacks = callbacks,
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            ConnectionsListContent(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = false,
                showInlineTitle = showTitle,
                inlineHeaderAccessory = headerAccessory,
                extraBottomPadding = extraBottomPadding,
                callbacks = callbacks,
            )
        }
    }
}

@Composable
private fun ConnectionsListContent(
    ui: ConnectionsScreenUi,
    title: String,
    listState: LazyListState,
    useMediumTopBar: Boolean,
    showInlineTitle: Boolean,
    inlineHeaderAccessory: (@Composable () -> Unit)?,
    extraBottomPadding: Dp,
    callbacks: ConnectionsListCallbacks,
) {
    val metrics = currentDishWindowMetrics()
    val reduceMotion = LocalDishReduceMotion.current
    val inset = metrics.listPanePageInset
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val topPad = if (useMediumTopBar) 0.dp else verticalPad
    val contentPadding = rememberDishClearedContentPadding(inset, topPad, inset, verticalPad + extraBottomPadding)
    val canRefresh = connectionsCanPullToRefresh(ui)
    val refreshing = connectionsPullRefreshIndicatorActive(ui)
    val activeScan = (ui.scanning || ui.manualScanning) && canRefresh
    val pullState = rememberPullToRefreshState()
    Box(
        modifier = Modifier.fillMaxSize().pullToRefresh(refreshing, pullState, enabled = canRefresh, onRefresh = callbacks.onScan),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (useMediumTopBar) {
                item(key = "expanded_title", contentType = "expanded_title") {
                    DishCollapsingExpandedTitle(title = title, listState = listState)
                }
            }
            item(key = "hdr", contentType = "connections_header") {
                ConnectionsHeaderBar(
                    showTitle = showInlineTitle,
                    compactHeight = metrics.isCompactHeight,
                    headerActions = connectionsHeaderActionsFor(ui),
                    headerAccessory = inlineHeaderAccessory,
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
                )
            }
            if (ui.localNetworkNeedsPermission) {
                item(key = "local_network_primer", contentType = "primer_card") {
                    ConnectionsLocalNetworkPrimerCard(localNetworkDenied = ui.localNetworkDenied, callbacks = callbacks)
                }
            }
            connectionsListBodyItems(ui = ui, activeScan = activeScan, reduceMotion = reduceMotion, callbacks = callbacks)
        }
        if (canRefresh) {
            PullToRefreshDefaults.Indicator(state = pullState, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter))
        }
    }
}

@Stable
private data class ConnectionsListCallbacks(
    val onScan: () -> Unit,
    val onAddByAddress: () -> Unit,
    val onAddBluetooth: () -> Unit,
    val onGetSatellite: () -> Unit,
    val onGrantLocalNetwork: () -> Unit,
    val onOpenLocalNetworkSettings: () -> Unit,
    val onBlockerAction: (String) -> Unit,
    val card: ConnectionCardCallbacks,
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
            ConnectionsBodySectionKind.PAIRED_CARDS ->
                items(items = ui.pairedCards, key = { it.id }, contentType = { "pc_card" }) { card ->
                    ConnectionsCardRow(
                        card = card,
                        selected = card.id == ui.selectedConnectionId,
                        callbacks = callbacks.card,
                        modifier = Modifier.dishAnimateItem(this, reduceMotion),
                    )
                }
            ConnectionsBodySectionKind.FOUND_HEADER ->
                item(key = "searching_row", contentType = "searching_status") {
                    ConnectionsSearchingSectionHeader(
                        activeScan = activeScan,
                        showIdleEmpty = !activeScan && ui.foundCards.isEmpty(),
                        onGetSatellite = callbacks.onGetSatellite,
                    )
                }
            ConnectionsBodySectionKind.FOUND_CARDS ->
                items(items = ui.foundCards, key = { it.id }, contentType = { "pc_card" }) { card ->
                    ConnectionsCardRow(
                        card = card,
                        selected = card.id == ui.selectedConnectionId,
                        callbacks = callbacks.card,
                        modifier = Modifier.dishAnimateItem(this, reduceMotion),
                    )
                }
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
private fun ConnectionsLocalNetworkPrimerCard(
    localNetworkDenied: Boolean,
    callbacks: ConnectionsListCallbacks,
) {
    val bodyRes = if (localNetworkDenied) R.string.local_network_denied_body else R.string.local_network_primer_body
    val primaryLabelRes = if (localNetworkDenied) R.string.local_network_open_settings else R.string.action_continue
    val primaryClick = if (localNetworkDenied) callbacks.onOpenLocalNetworkSettings else callbacks.onGrantLocalNetwork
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
            DishWrapRow(
                horizontalSpacing = DishSpace.s3,
                verticalSpacing = DishSpace.s3,
            ) {
                DishPrimaryButton(
                    text = stringResource(id = primaryLabelRes),
                    onClick = primaryClick,
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = callbacks.onAddByAddress,
                    iconRes = R.drawable.ic_add,
                )
            }
        }
    }
}

@Composable
private fun ConnectionsEmptyDiscoveryCanvas(
    scanning: Boolean,
    supportsBluetoothHost: Boolean,
    onGetSatellite: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = Modifier.fillMaxWidth().padding(vertical = DishSpace.s6),
    ) {
        DishIcon(
            iconRes = R.drawable.ic_satellite,
            tint = DishTheme.colors.muted,
            size = DishSize.glyphLg,
        )
        if (scanning) {
            DishLinearIndeterminateBar(modifier = Modifier.fillMaxWidth())
        }
        DishText(
            text =
                stringResource(
                    id =
                        if (scanning) {
                            R.string.connections_looking_for_network
                        } else {
                            R.string.connections_no_connections_found_yet
                        },
                ),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        DishText(
            text =
                stringResource(
                    id =
                        if (supportsBluetoothHost) {
                            R.string.connections_discovery_helper
                        } else {
                            R.string.connections_discovery_helper_no_bt
                        },
                ),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
        DishTextButton(
            text = stringResource(id = R.string.connections_get_satellite),
            onClick = onGetSatellite,
        )
    }
}

@Composable
private fun ConnectionsSearchingSectionHeader(
    activeScan: Boolean,
    showIdleEmpty: Boolean,
    onGetSatellite: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishEyebrow(
                text = stringResource(id = R.string.connections_found_on_network),
                modifier = Modifier.weight(1f),
            )
            if (activeScan) {
                DishText(
                    text = stringResource(id = R.string.connections_searching),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
            }
        }
        if (activeScan) {
            DishLinearIndeterminateBar(modifier = Modifier.fillMaxWidth())
        } else if (showIdleEmpty) {
            DishText(
                text = stringResource(id = R.string.connections_no_new_connections_found),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            DishTextButton(
                text = stringResource(id = R.string.connections_get_satellite),
                onClick = onGetSatellite,
            )
        }
    }
}

@Composable
private fun ConnectionsHeaderBar(
    showTitle: Boolean,
    compactHeight: Boolean,
    headerActions: ConnectionsHeaderActionsUi,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ConnectionsListCallbacks,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(bottom = DishSpace.s2),
    ) {
        if (showTitle) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishText(
                    text = stringResource(id = R.string.nav_connections),
                    style = if (compactHeight) DishType.title else DishType.display,
                    color = DishTheme.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                headerAccessory?.invoke()
            }
        } else if (headerAccessory != null) {
            headerAccessory()
        }
        DishWrapRow(
            horizontalSpacing = DishSpace.s3,
            verticalSpacing = DishSpace.s3,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (headerActions.showCustomConnection) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = callbacks.onAddByAddress,
                    iconRes = R.drawable.ic_add,
                )
            }
            if (headerActions.showPairBluetooth) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_pair_bluetooth),
                    onClick = callbacks.onAddBluetooth,
                    iconRes = R.drawable.ic_bluetooth,
                )
            }
            if (headerActions.showScanAgain) {
                val scanLabelRes = if (headerActions.scanningInProgress) R.string.action_scanning else R.string.dish_scan_again
                DishTonalButton(
                    text = stringResource(id = scanLabelRes),
                    onClick = callbacks.onScan,
                    enabled = headerActions.scanEnabled,
                    iconRes = R.drawable.ic_refresh,
                )
            }
        }
    }
}
