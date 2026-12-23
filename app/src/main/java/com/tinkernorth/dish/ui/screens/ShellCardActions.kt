// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainViewModel

private fun controllerMenuForSlot(
    context: Context,
    mainVm: MainViewModel,
    slotId: String,
): DishList<DishCardMenuItem> = mainVm.rowFor(slotId)?.let { resolveControllerCardMenuItems(context, it) } ?: emptyDishList()

@Composable
internal fun controllerCardActions(
    mainVm: MainViewModel,
    rowsById: Map<String, ControllerRow>,
    onIntent: (ShellIntent) -> Unit,
): ControllerCardCallbacks {
    val context = LocalContext.current
    return ControllerCardCallbacks(
        onSelectSlot = { onIntent(ShellIntent.SelectController(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ControllerPrimary(it)) },
        onFixAction = { onIntent(ShellIntent.ControllerFix(it)) },
        onResolveMenuItems = { id -> controllerMenuForSlot(context, mainVm, id) },
        onCardMenuAction = { id, action -> onIntent(ShellIntent.ControllerContextMenu(id, action)) },
        batteryBadge = { id -> ControllerBatteryLeaf(id, rowsById[id], mainVm) },
    )
}

@Composable
internal fun connectionCardActions(
    connVm: ConnectionsViewModel,
    onIntent: (ShellIntent) -> Unit,
): ConnectionCardCallbacks {
    val context = LocalContext.current
    return ConnectionCardCallbacks(
        onSelectConnection = { onIntent(ShellIntent.SelectConnection(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ConnectionPrimary(it)) },
        onSecondaryAction = { onIntent(ShellIntent.ConnectionSecondary(it)) },
        onResolveMenuItems = { id -> resolvePcCardMenuItems(context, id, connVm.ui.value) },
        onCardMenuAction = { id, action -> onIntent(ShellIntent.PcContextMenu(id, action)) },
        statusSuffix = { id -> PcStatusTelemetryLeaf(connectionId = id, connections = connVm) },
        sessionTelemetry = { card -> PcSessionTelemetryLeaf(card = card, connections = connVm) },
    )
}
