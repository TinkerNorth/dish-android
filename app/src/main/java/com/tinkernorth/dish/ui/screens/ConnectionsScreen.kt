// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class ConnectionBlockerUi(
    val id: String,
    val title: String,
    val body: String,
    val actionLabel: String,
    val tone: DishTone = DishTone.WARNING,
)

@Immutable
data class ConnectionsScreenUi(
    val cards: List<DishPcCardUi>,
    val blockers: List<ConnectionBlockerUi>,
    val scanning: Boolean,
    val selectedConnectionId: String?,
)

/**
 * Connections place (D-62, D-66, D-68, D-70, D-80): strict 2D two-pane gate (`>= 840 dp × >= 480 dp`),
 * reading/grid width caps (`680 dp` / `1440 dp`), optional title suppression when hosted under a
 * standalone activity toolbar, and inline compact update accessory support.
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
    detailPane: @Composable (showBackButton: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    showTitle: Boolean = true,
    extraBottomPadding: Dp = DishSpace.s0,
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    val metrics = currentDishWindowMetrics()
    val twoPane = metrics.supportsTwoPane
    val listPageInset = metrics.listPanePageInset
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
    val bottomClearance = LocalDishBottomChromeClearance.current
    val listPane: @Composable (Modifier) -> Unit = { paneModifier ->
        ConnectionsListPane(
            ui = ui,
            listState = listState,
            showTitle = showTitle,
            pageInset = listPageInset,
            verticalPad = verticalPad,
            extraBottomPadding = extraBottomPadding + bottomClearance,
            compactHeight = metrics.isCompactHeight,
            headerAccessory = headerAccessory,
            onScan = onScan,
            onAddByAddress = onAddByAddress,
            onAddBluetooth = onAddBluetooth,
            onBlockerAction = onBlockerAction,
            onSelectConnection = onSelectConnection,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            modifier = paneModifier,
        )
    }
    ConnectionsPaneScaffold(
        twoPane = twoPane,
        hasSelection = ui.selectedConnectionId != null,
        listPane = listPane,
        detailPane = detailPane,
        modifier = modifier,
    )
}

@Composable
private fun ConnectionsPaneScaffold(
    twoPane: Boolean,
    hasSelection: Boolean,
    listPane: @Composable (Modifier) -> Unit,
    detailPane: @Composable (showBackButton: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        when {
            twoPane ->
                Row(modifier = Modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize()) {
                    listPane(Modifier.weight(CONNECTIONS_LIST_WEIGHT))
                    VerticalDivider(color = DishTheme.colors.outlineSubtle)
                    Column(modifier = Modifier.weight(CONNECTIONS_DETAIL_WEIGHT).fillMaxHeight()) {
                        detailPane(false)
                    }
                }
            hasSelection -> detailPane(true)
            else -> listPane(Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize())
        }
    }
}

@Composable
private fun ConnectionsListPane(
    ui: ConnectionsScreenUi,
    listState: LazyListState,
    showTitle: Boolean,
    pageInset: Dp,
    verticalPad: Dp,
    extraBottomPadding: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
    onBlockerAction: (String) -> Unit,
    onSelectConnection: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = pageInset, top = verticalPad, end = pageInset, bottom = verticalPad + extraBottomPadding),
        verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "hdr", contentType = "connections_header") {
            ConnectionsHeaderBar(
                showTitle = showTitle,
                compactHeight = compactHeight,
                scanning = ui.scanning,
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
        if (ui.cards.isEmpty()) {
            item(key = "empty", contentType = "empty_card") {
                DishEmptyCard(
                    iconRes = R.drawable.ic_satellite,
                    title = stringResource(id = R.string.dish_no_connections_yet),
                    body = stringResource(id = R.string.dish_satellite_moonlight_or_bluetooth),
                    actionLabel = stringResource(id = R.string.dish_add_a_connection),
                    onAction = onAddByAddress,
                )
            }
        } else {
            items(items = ui.cards, key = { it.id }, contentType = { "pc_card" }) { card ->
                DishPcCard(
                    ui = card.copy(selected = card.id == ui.selectedConnectionId),
                    onOpenDetail = { onSelectConnection(card.id) },
                    onPrimaryAction = { onPrimaryAction(card.id) },
                    onSecondaryAction = { onSecondaryAction(card.id) },
                )
            }
        }
    }
}

@Composable
private fun ConnectionsHeaderBar(
    showTitle: Boolean,
    compactHeight: Boolean,
    scanning: Boolean,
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
            OutlinedButton(onClick = onScan) {
                Text(text = stringResource(id = if (scanning) R.string.action_scanning else R.string.action_scan))
            }
            FilledTonalButton(onClick = onAddByAddress) {
                Text(text = stringResource(id = R.string.connections_add_by_address))
            }
            OutlinedButton(onClick = onAddBluetooth) {
                Text(text = stringResource(id = R.string.dish_bluetooth))
            }
        }
    }
}

private const val CONNECTIONS_LIST_WEIGHT = 0.44f
private const val CONNECTIONS_DETAIL_WEIGHT = 0.56f
