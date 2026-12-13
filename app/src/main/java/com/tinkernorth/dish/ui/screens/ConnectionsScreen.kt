// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishTone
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
 * Connections place (D-62, D-66, D-68, D-70): adaptive single-pane (< 840 dp) / two-pane (>= 840 dp)
 * list-detail surface with Scan, + Add (unified single-field host[:port] sheet), blocker cards,
 * PC cards with slot meters, and unified PC detail pane.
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
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val twoPane = maxWidth >= CONNECTIONS_LIST_DETAIL_BREAKPOINT
        if (twoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                ConnectionsListPane(
                    ui = ui,
                    onScan = onScan,
                    onAddByAddress = onAddByAddress,
                    onAddBluetooth = onAddBluetooth,
                    onBlockerAction = onBlockerAction,
                    onSelectConnection = onSelectConnection,
                    onPrimaryAction = onPrimaryAction,
                    onSecondaryAction = onSecondaryAction,
                    modifier = Modifier.weight(CONNECTIONS_LIST_WEIGHT),
                )
                VerticalDivider(color = DishTheme.colors.outlineSubtle)
                Column(modifier = Modifier.weight(CONNECTIONS_DETAIL_WEIGHT).fillMaxHeight()) {
                    detailPane(false)
                }
            }
        } else if (ui.selectedConnectionId != null) {
            detailPane(true)
        } else {
            ConnectionsListPane(
                ui = ui,
                onScan = onScan,
                onAddByAddress = onAddByAddress,
                onAddBluetooth = onAddBluetooth,
                onBlockerAction = onBlockerAction,
                onSelectConnection = onSelectConnection,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ConnectionsListPane(
    ui: ConnectionsScreenUi,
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
        contentPadding = PaddingValues(horizontal = DishSpace.s8, vertical = DishSpace.s8),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "hdr") {
            ConnectionsHeaderBar(
                scanning = ui.scanning,
                onScan = onScan,
                onAddByAddress = onAddByAddress,
                onAddBluetooth = onAddBluetooth,
            )
        }
        items(ui.blockers, key = { "blk:${it.id}" }) { blocker ->
            DishBlockerCard(
                title = blocker.title,
                body = blocker.body,
                actionLabel = blocker.actionLabel,
                tone = blocker.tone,
                onAction = { onBlockerAction(blocker.id) },
            )
        }
        if (ui.cards.isEmpty()) {
            item(key = "empty") {
                DishEmptyCard(
                    iconRes = R.drawable.ic_satellite,
                    title = stringResource(id = R.string.dish_no_connections_yet),
                    body = stringResource(id = R.string.dish_satellite_moonlight_or_bluetooth),
                    actionLabel = stringResource(id = R.string.dish_add_a_connection),
                    onAction = onAddByAddress,
                )
            }
        } else {
            items(ui.cards, key = { it.id }) { card ->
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
    scanning: Boolean,
    onScan: () -> Unit,
    onAddByAddress: () -> Unit,
    onAddBluetooth: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(bottom = DishSpace.s2),
    ) {
        Text(
            text = stringResource(id = R.string.nav_connections),
            style = DishType.display,
            color = DishTheme.colors.onSurface,
        )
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

private val CONNECTIONS_LIST_DETAIL_BREAKPOINT = 840.dp
private const val CONNECTIONS_LIST_WEIGHT = 0.44f
private const val CONNECTIONS_DETAIL_WEIGHT = 0.56f
