// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_CELLULAR
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_NONE
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishContentTransform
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
) {
    val twoPane = currentDishWindowMetrics().supportsTwoPane
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        if (twoPane) {
            ConnectionsTwoPaneBody(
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
                detailPane = detailPane,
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
                detailPane = detailPane,
            )
        }
    }
}

@Composable
private fun ConnectionsTwoPaneBody(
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
    detailPane: @Composable (showBackButton: Boolean, connectionId: String?) -> Unit,
) {
    Row(modifier = Modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize()) {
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
            modifier = Modifier.weight(CONNECTIONS_LIST_WEIGHT),
        )
        VerticalDivider(color = DishTheme.colors.outlineSubtle)
        Column(modifier = Modifier.weight(CONNECTIONS_DETAIL_WEIGHT).fillMaxHeight()) {
            detailPane(false, ui.selectedConnectionId)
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
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val inset = metrics.listPanePageInset
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
    val bottomPad = verticalPad + extraBottomPadding + LocalDishBottomChromeClearance.current
    val discoveryBlocked =
        ui.localNetworkNeedsPermission ||
            ui.blockers.any { it.id == BLOCKER_NETWORK_NONE || it.id == BLOCKER_NETWORK_CELLULAR }
    val activeScan = (ui.scanning || ui.manualScanning) && !discoveryBlocked
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = inset, top = verticalPad, end = inset, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "hdr", contentType = "connections_header") {
            ConnectionsHeaderBar(
                showTitle = showTitle,
                compactHeight = metrics.isCompactHeight,
                headerActions = connectionsHeaderActionsFor(ui),
                headerAccessory = headerAccessory,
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
        connectionsListBodyItems(ui, activeScan, onGetSatellite, onSelectConnection, onPrimaryAction, onSecondaryAction)
    }
}

private fun LazyListScope.connectionsListBodyItems(
    ui: ConnectionsScreenUi,
    activeScan: Boolean,
    onGetSatellite: () -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
) {
    connectionsBodySectionOrder(ui).forEach { section ->
        when (section) {
            ConnectionsBodySectionKind.EMPTY ->
                item(key = "empty", contentType = "empty_discovery_canvas") {
                    ConnectionsEmptyDiscoveryCanvas(
                        scanning = activeScan,
                        supportsBluetoothHost = ui.supportsBluetoothHost,
                        onGetSatellite = onGetSatellite,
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
                        onSelectConnection = onSelectConnection,
                        onPrimaryAction = onPrimaryAction,
                        onSecondaryAction = onSecondaryAction,
                    )
                }
            ConnectionsBodySectionKind.FOUND_HEADER ->
                item(key = "searching_row", contentType = "searching_status") {
                    ConnectionsSearchingSectionHeader(
                        activeScan = activeScan,
                        showIdleEmpty = !activeScan && ui.foundCards.isEmpty(),
                        onGetSatellite = onGetSatellite,
                    )
                }
            ConnectionsBodySectionKind.FOUND_CARDS ->
                items(items = ui.foundCards, key = { it.id }, contentType = { "pc_card" }) { card ->
                    ConnectionsCardRow(
                        card = card,
                        selected = card.id == ui.selectedConnectionId,
                        onSelectConnection = onSelectConnection,
                        onPrimaryAction = onPrimaryAction,
                        onSecondaryAction = onSecondaryAction,
                    )
                }
        }
    }
}

@Composable
private fun ConnectionsCardRow(
    card: DishPcCardUi,
    selected: Boolean,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
) {
    val displayCard = if (card.selected == selected) card else card.copy(selected = selected)
    DishPcCard(
        ui = displayCard,
        onOpenDetail = { onSelectConnection(card.id) },
        onPrimaryAction = { onPrimaryAction(card.id) },
        onSecondaryAction = { onSecondaryAction(card.id) },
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

private const val CONNECTIONS_LIST_WEIGHT = 0.44f
private const val CONNECTIONS_DETAIL_WEIGHT = 0.56f
