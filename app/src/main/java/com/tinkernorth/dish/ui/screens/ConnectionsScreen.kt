// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPinnedPageTitle
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishCompactUpdateFits
import com.tinkernorth.dish.ui.kit.dishContentTransform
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
            val isTv = LocalIsTelevision.current
            val paneModifier =
                if (isTv) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()
                }
            Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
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
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val compact = metrics.isCompactHeight
    val shortLabel = ui.hasAnyCards || compact
    val label = if (shortLabel) R.string.connections_searching else R.string.connections_looking_for_network
    val scanLabel = if (connectionsScanActive(ui)) stringResource(id = label) else null
    val inlineScan = compact && showTitle && scanLabel != null
    val title = stringResource(id = R.string.nav_connections)
    val pinUpdate = showTitle && !inlineScan && headerAccessory != null && dishCompactUpdateFits(title, DishType.heading)
    val titlePadding =
        if (isTv) {
            Modifier.padding(top = TV_SAFE_VERTICAL, end = TV_SAFE_HORIZONTAL)
        } else {
            Modifier.padding(horizontal = metrics.listPanePageInset)
        }
    Column(modifier = modifier.fillMaxSize()) {
        if (showTitle) {
            DishPinnedPageTitle(
                title = title,
                compactHeight = compact,
                compactStyle = DishType.heading,
                wrapTrailingLabel = inlineScan,
                modifier = titlePadding,
            ) {
                if (inlineScan) {
                    DishLinearIndeterminateBar(label = scanLabel)
                } else if (pinUpdate) {
                    headerAccessory()
                }
            }
        }
        ConnectionsListContent(
            ui = ui,
            scanLabel = scanLabel,
            listState = listState,
            compactHeight = compact,
            showScanBelowTitle = !inlineScan,
            headerAccessory = if (pinUpdate) null else headerAccessory,
            extraBottomPadding = extraBottomPadding,
            callbacks = callbacks,
        )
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
) {
    val isTv = LocalIsTelevision.current
    val reduceMotion = LocalDishReduceMotion.current
    val inset = currentDishWindowMetrics().listPanePageInset
    val verticalPad = if (compactHeight) DishSpace.s4 else DishSpace.s6
    val standaloneHost = extraBottomPadding > 0.dp
    val contentPadding =
        if (isTv) {
            rememberDishClearedContentPadding(
                start = if (standaloneHost) TV_SAFE_HORIZONTAL else 0.dp,
                top = if (standaloneHost) TV_SAFE_VERTICAL else DishSpace.s4,
                end = TV_SAFE_HORIZONTAL,
                baseBottom = TV_SAFE_VERTICAL + extraBottomPadding,
            )
        } else {
            rememberDishClearedContentPadding(inset, verticalPad, inset, verticalPad + extraBottomPadding)
        }
    val canRefresh = !isTv && connectionsCanPullToRefresh(ui)
    val refreshing = !isTv && connectionsPullRefreshIndicatorActive(ui)
    val pullState = rememberPullToRefreshState()
    if (showScanBelowTitle && scanLabel != null) {
        val scanPad =
            if (isTv) {
                Modifier.padding(end = TV_SAFE_HORIZONTAL, top = DishSpace.s2, bottom = DishSpace.s2)
            } else {
                Modifier.padding(horizontal = inset, vertical = DishSpace.s2)
            }
        DishLinearIndeterminateBar(label = scanLabel, modifier = scanPad)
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
                )
            }
            if (isTv) {
                connectionsListBodyItemsForPlatform(ui, activeScan = scanLabel != null, isTv = true, reduceMotion, callbacks)
            } else {
                connectionsListBodyItems(ui = ui, activeScan = scanLabel != null, reduceMotion = reduceMotion, callbacks = callbacks)
            }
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
) = connectionsListBodyItemsForPlatform(ui, activeScan, isTv = false, reduceMotion, callbacks)

private fun LazyListScope.connectionsListBodyItemsForPlatform(
    ui: ConnectionsScreenUi,
    activeScan: Boolean,
    isTv: Boolean,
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
            ConnectionsBodySectionKind.PAIRED_CARDS, ConnectionsBodySectionKind.FOUND_CARDS -> {
                val cards = if (section == ConnectionsBodySectionKind.PAIRED_CARDS) ui.pairedCards else ui.foundCards
                if (isTv) {
                    val pairs = cards.chunked(2)
                    val prefix = if (section == ConnectionsBodySectionKind.PAIRED_CARDS) "tv_paired" else "tv_found"
                    items(
                        items = pairs,
                        key = { row -> homeCardRowKey(prefix, row[0].id, row.getOrNull(1)?.id) },
                        contentType = { "tv_pc_card_row" },
                    ) { pair ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
                            modifier = Modifier.fillMaxWidth().dishAnimateItem(this, reduceMotion),
                        ) {
                            ConnectionsCardRow(
                                card = pair[0],
                                selected = pair[0].id == ui.selectedConnectionId,
                                callbacks = callbacks.card,
                                modifier = Modifier.weight(1f),
                            )
                            val right = pair.getOrNull(1)
                            if (right != null) {
                                ConnectionsCardRow(
                                    card = right,
                                    selected = right.id == ui.selectedConnectionId,
                                    callbacks = callbacks.card,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    items(items = cards, key = { it.id }, contentType = { "pc_card" }) { card ->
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
        if (!scanning) {
            DishText(
                text = stringResource(id = R.string.connections_no_connections_found_yet),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
        }
        val isTv = LocalIsTelevision.current
        DishText(
            text =
                stringResource(
                    id =
                        when {
                            isTv -> R.string.connections_empty_hint_tv
                            supportsBluetoothHost -> R.string.connections_discovery_helper
                            else -> R.string.connections_discovery_helper_no_bt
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
    hasResults: Boolean,
    onGetSatellite: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s2),
    ) {
        DishEyebrow(text = stringResource(id = R.string.connections_found_on_network))
        if (!activeScan && !hasResults) {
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
    showInlineAccessory: Boolean,
    compactHeight: Boolean,
    headerActions: ConnectionsHeaderActionsUi,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ConnectionsListCallbacks,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(bottom = DishSpace.s2),
    ) {
        if (showInlineAccessory) headerAccessory?.invoke()
        DishWrapRow(
            horizontalSpacing = DishSpace.s3,
            verticalSpacing = if (compactHeight) DishSpace.s1 else DishSpace.s3,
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
