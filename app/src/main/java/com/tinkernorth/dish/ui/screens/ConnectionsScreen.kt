// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSharedBoundsScope
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishSharedBoundsScope
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.dishSharedContainerBounds
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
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
    menuItemsFor: (String) -> List<DishCardMenuItem> = { emptyList() },
    onCardMenuAction: (String, String) -> Unit = { _, _ -> },
) {
    val twoPane = currentDishWindowMetrics().supportsTwoPane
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
                        onScan = onScan,
                        onAddByAddress = onAddByAddress,
                        onAddBluetooth = onAddBluetooth,
                        onGetSatellite = onGetSatellite,
                        onGrantLocalNetwork = onGrantLocalNetwork,
                        onOpenLocalNetworkSettings = onOpenLocalNetworkSettings,
                        onBlockerAction = onBlockerAction,
                        onSelectConnection = onSelectConnection,
                        onPrimaryAction = onPrimaryAction,
                        onSecondaryAction = onSecondaryAction,
                        menuItemsFor = menuItemsFor,
                        onCardMenuAction = onCardMenuAction,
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
                onScan = onScan,
                onAddByAddress = onAddByAddress,
                onAddBluetooth = onAddBluetooth,
                onGetSatellite = onGetSatellite,
                onGrantLocalNetwork = onGrantLocalNetwork,
                onOpenLocalNetworkSettings = onOpenLocalNetworkSettings,
                onBlockerAction = onBlockerAction,
                onSelectConnection = onSelectConnection,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                menuItemsFor = menuItemsFor,
                onCardMenuAction = onCardMenuAction,
                detailPane = detailPane,
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun ConnectionsSinglePaneBody(
    ui: ConnectionsScreenUi,
    listState: LazyListState,
    showTitle: Boolean,
    extraBottomPadding: Dp,
    headerAccessory: (@Composable () -> Unit)?,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
    onGetSatellite: () -> Unit,
    onGrantLocalNetwork: () -> Unit,
    onOpenLocalNetworkSettings: () -> Unit,
    onBlockerAction: (String) -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
    detailPane: @Composable (showBackButton: Boolean, connectionId: String?) -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
        val sharedScope = this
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
            val boundsScope =
                remember(sharedScope, this, reduceMotion) {
                    if (reduceMotion) null else DishSharedBoundsScope(sharedScope, this)
                }
            CompositionLocalProvider(LocalDishSharedBoundsScope provides boundsScope) {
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
                            onScan = onScan,
                            onAddByAddress = onAddByAddress,
                            onAddBluetooth = onAddBluetooth,
                            onGetSatellite = onGetSatellite,
                            onGrantLocalNetwork = onGrantLocalNetwork,
                            onOpenLocalNetworkSettings = onOpenLocalNetworkSettings,
                            onBlockerAction = onBlockerAction,
                            onSelectConnection = onSelectConnection,
                            onPrimaryAction = onPrimaryAction,
                            onSecondaryAction = onSecondaryAction,
                            menuItemsFor = menuItemsFor,
                            onCardMenuAction = onCardMenuAction,
                            modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
                        )
                    }
                }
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
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
    onGetSatellite: () -> Unit,
    onGrantLocalNetwork: () -> Unit,
    onOpenLocalNetworkSettings: () -> Unit,
    onBlockerAction: (String) -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics, showTitle = showTitle)
    val canPullRefresh = connectionsCanPullToRefresh(ui)
    val listBody: @Composable () -> Unit = {
        ConnectionsListContent(
            ui = ui,
            listState = listState,
            showInlineTitle = showTitle && !useMediumTopBar,
            inlineHeaderAccessory = if (useMediumTopBar) null else headerAccessory,
            extraBottomPadding = extraBottomPadding,
            onScan = onScan,
            onAddByAddress = onAddByAddress,
            onAddBluetooth = onAddBluetooth,
            onGetSatellite = onGetSatellite,
            onGrantLocalNetwork = onGrantLocalNetwork,
            onOpenLocalNetworkSettings = onOpenLocalNetworkSettings,
            onBlockerAction = onBlockerAction,
            onSelectConnection = onSelectConnection,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            menuItemsFor = menuItemsFor,
            onCardMenuAction = onCardMenuAction,
        )
    }
    val pullWrappedContent: @Composable () -> Unit = {
        if (canPullRefresh) {
            PullToRefreshBox(
                isRefreshing = connectionsPullRefreshIndicatorActive(ui),
                onRefresh = onScan,
                modifier = Modifier.fillMaxSize(),
            ) {
                listBody()
            }
        } else {
            listBody()
        }
    }
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = stringResource(id = R.string.nav_connections),
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            pullWrappedContent()
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            pullWrappedContent()
        }
    }
}

@Composable
private fun ConnectionsListContent(
    ui: ConnectionsScreenUi,
    listState: LazyListState,
    showInlineTitle: Boolean,
    inlineHeaderAccessory: (@Composable () -> Unit)?,
    extraBottomPadding: Dp,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
    onGetSatellite: () -> Unit,
    onGrantLocalNetwork: () -> Unit,
    onOpenLocalNetworkSettings: () -> Unit,
    onBlockerAction: (String) -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
) {
    val metrics = currentDishWindowMetrics()
    val reduceMotion = LocalDishReduceMotion.current
    val inset = metrics.listPanePageInset
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val bottomPad = verticalPad + extraBottomPadding + LocalDishBottomChromeClearance.current
    val activeScan = (ui.scanning || ui.manualScanning) && connectionsCanPullToRefresh(ui)
    val callbacks =
        remember(onGetSatellite, onSelectConnection, onPrimaryAction, onSecondaryAction, menuItemsFor, onCardMenuAction) {
            ConnectionsListCallbacks(
                onGetSatellite = onGetSatellite,
                onSelectConnection = onSelectConnection,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                menuItemsFor = menuItemsFor,
                onCardMenuAction = onCardMenuAction,
            )
        }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = inset, top = verticalPad, end = inset, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "hdr", contentType = "connections_header") {
            ConnectionsHeaderBar(
                showTitle = showInlineTitle,
                compactHeight = metrics.isCompactHeight,
                headerActions = connectionsHeaderActionsFor(ui),
                headerAccessory = inlineHeaderAccessory,
                onScan = onScan,
                onAddByAddress = onAddByAddress,
                onAddBluetooth = onAddBluetooth,
            )
        }
        items(items = ui.blockers, key = { "blk:${it.id}" }, contentType = { "blocker_card" }) { blocker ->
            DishBlockerCard(
                title = blocker.title,
                body = blocker.body,
                actionLabel = blocker.actionLabel,
                tone = blocker.tone,
                onAction = { onBlockerAction(blocker.id) },
            )
        }
        if (ui.localNetworkNeedsPermission) {
            item(key = "local_network_primer", contentType = "primer_card") {
                ConnectionsLocalNetworkPrimerCard(ui.localNetworkDenied, onGrantLocalNetwork, onOpenLocalNetworkSettings, onAddByAddress)
            }
        }
        connectionsListBodyItems(ui = ui, activeScan = activeScan, reduceMotion = reduceMotion, callbacks = callbacks)
    }
}

@Stable
private class ConnectionsListCallbacks(
    val onGetSatellite: () -> Unit,
    val onSelectConnection: (String) -> Unit,
    val onPrimaryAction: (String) -> Unit,
    val onSecondaryAction: (String) -> Unit,
    val menuItemsFor: (String) -> List<DishCardMenuItem>,
    val onCardMenuAction: (String, String) -> Unit,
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
                        callbacks = callbacks,
                        modifier = Modifier.dishAnimateItem(this, reduceMotion).dishSharedContainerBounds("pc_card_${card.id}"),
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
                        callbacks = callbacks,
                        modifier = Modifier.dishAnimateItem(this, reduceMotion).dishSharedContainerBounds("pc_card_${card.id}"),
                    )
                }
        }
    }
}

@Composable
private fun ConnectionsCardRow(
    card: DishPcCardUi,
    selected: Boolean,
    callbacks: ConnectionsListCallbacks,
    modifier: Modifier = Modifier,
) {
    val displayCard = if (card.selected == selected) card else card.copy(selected = selected)
    DishPcCard(
        ui = displayCard,
        onOpenDetail = { callbacks.onSelectConnection(card.id) },
        onPrimaryAction = { callbacks.onPrimaryAction(card.id) },
        onSecondaryAction = { callbacks.onSecondaryAction(card.id) },
        menuItems = callbacks.menuItemsFor(card.id),
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { callbacks.onCardMenuAction(card.id, it) },
        modifier = modifier,
    )
}

@Composable
private fun ConnectionsLocalNetworkPrimerCard(
    localNetworkDenied: Boolean,
    onGrantLocalNetwork: () -> Unit,
    onOpenSettings: () -> Unit,
    onCustomConnection: () -> Unit,
) {
    val bodyRes = if (localNetworkDenied) R.string.local_network_denied_body else R.string.local_network_primer_body
    val primaryLabelRes = if (localNetworkDenied) R.string.local_network_open_settings else R.string.action_continue
    val primaryClick = if (localNetworkDenied) onOpenSettings else onGrantLocalNetwork
    DishCard(bandTone = DishTone.WARNING) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_satellite),
                contentDescription = null,
                tint = DishTheme.colors.warning,
                modifier = Modifier.size(DishSize.glyphLg),
            )
            Text(
                text = stringResource(id = R.string.local_network_primer_title),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            Text(
                text = stringResource(id = bodyRes),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
                verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
            ) {
                DishPrimaryButton(
                    text = stringResource(id = primaryLabelRes),
                    onClick = primaryClick,
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = onCustomConnection,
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
        Icon(
            painter = painterResource(id = R.drawable.ic_satellite),
            contentDescription = null,
            tint = DishTheme.colors.muted,
            modifier = Modifier.size(DishSize.glyphLg),
        )
        if (scanning) {
            LinearProgressIndicator(
                color = DishTheme.colors.primary,
                trackColor = DishTheme.colors.primaryFill,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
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
        Text(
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
        TextButton(onClick = onGetSatellite) {
            Text(text = stringResource(id = R.string.connections_get_satellite), color = DishTheme.colors.primary)
        }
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
                Text(
                    text = stringResource(id = R.string.connections_searching),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
            }
        }
        if (activeScan) {
            LinearProgressIndicator(
                color = DishTheme.colors.primary,
                trackColor = DishTheme.colors.primaryFill,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (showIdleEmpty) {
            Text(
                text = stringResource(id = R.string.connections_no_new_connections_found),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            TextButton(onClick = onGetSatellite) {
                Text(text = stringResource(id = R.string.connections_get_satellite), color = DishTheme.colors.primary)
            }
        }
    }
}

@Composable
private fun ConnectionsHeaderBar(
    showTitle: Boolean,
    compactHeight: Boolean,
    headerActions: ConnectionsHeaderActionsUi,
    headerAccessory: (@Composable () -> Unit)?,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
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
                Text(
                    text = stringResource(id = R.string.nav_connections),
                    style = if (compactHeight) DishType.title else DishType.display,
                    color = DishTheme.colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                headerAccessory?.invoke()
            }
        } else if (headerAccessory != null) {
            headerAccessory()
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (headerActions.showCustomConnection) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = onAddByAddress,
                    iconRes = R.drawable.ic_add,
                )
            }
            if (headerActions.showPairBluetooth) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_pair_bluetooth),
                    onClick = onAddBluetooth,
                    iconRes = R.drawable.ic_bluetooth,
                )
            }
            if (headerActions.showScanAgain) {
                val scanLabelRes = if (headerActions.scanningInProgress) R.string.action_scanning else R.string.dish_scan_again
                DishTonalButton(
                    text = stringResource(id = scanLabelRes),
                    onClick = onScan,
                    enabled = headerActions.scanEnabled,
                    iconRes = R.drawable.ic_refresh,
                )
            }
        }
    }
}
