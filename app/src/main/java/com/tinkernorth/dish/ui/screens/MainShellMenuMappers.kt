// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.bluetoothActionDisplay
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.connections.moonlightActionDisplay
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.mapControllerCard

internal fun hasConnectionId(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): Boolean =
    connectionsUi.satelliteRows.any { row ->
        (row is SatelliteRow.Known && row.summary.id == connectionId) ||
            (row is SatelliteRow.Discovered && satelliteConnectionIdFor(row.server) == connectionId)
    } ||
        connectionsUi.moonlightRows.any { row ->
            (row is MoonlightRow.Known && row.summary.id == connectionId) ||
                (row is MoonlightRow.Discovered && row.host.id == connectionId)
        } ||
        connectionsUi.bluetoothSummaries.any { it.id == connectionId }

internal fun resolveBoundNamesForConnection(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): Pair<String, List<String>>? {
    val sat = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val moon = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val bt = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
    val satDisc =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
            satelliteConnectionIdFor(it.server) == connectionId
        }
    return when {
        sat != null -> sat.summary.label to sat.boundPadNames
        moon != null -> moon.summary.label to moon.boundPadNames
        bt != null -> bt.label to bt.boundSlotIds.mapNotNull { connectionsUi.padNames[it] }
        satDisc != null -> satDisc.server.name to emptyList()
        else -> null
    }
}

internal fun resolveConnectionKindForShortcut(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): Pair<String, ConnectionKind>? {
    val sat = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val moon = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val bt = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
    return when {
        sat != null -> sat.summary.label to sat.summary.kind
        moon != null -> moon.summary.label to moon.summary.kind
        bt != null -> bt.label to bt.kind
        else -> null
    }
}

internal fun findGamepadSlotForDeepLink(
    connectionId: String?,
    mainUi: MainUiState,
): String? =
    if (connectionId != null) {
        mainUi.slots.firstOrNull { it.boundConnectionId == connectionId }?.id
    } else {
        mainUi.slots.firstOrNull { it.boundConnectionId != null }?.id
    }

internal fun findTouchpadSlotForDeepLink(
    slotId: String?,
    mainUi: MainUiState,
): String? =
    if (slotId != null) {
        slotId.takeIf { mainUi.pointerBySlot[it]?.touchpadOpenable == true }
    } else {
        mainUi.pointerBySlot.entries
            .firstOrNull { it.value.touchpadOpenable }
            ?.key
    }

internal fun controllerMenuInputFor(row: ControllerRow): ControllerMenuInput {
    val display = mapControllerCard(row)
    return ControllerMenuInput(
        isBound = row.slot.boundConnectionId != null,
        fixActionLabelRes = display.status.fix?.labelRes,
        primaryActionLabelRes = display.actionBar.primaryLabelRes,
        primaryOpensConfig = display.actionBar.primaryTarget == ControllerPrimaryTarget.OPEN_CONFIG,
    )
}

internal fun pcMenuInputFor(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): PcMenuInput {
    val satKnown = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val moonKnown = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val bt = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
    return when {
        satKnown != null -> satelliteKnownMenuInput(satKnown)
        moonKnown != null -> moonlightKnownMenuInput(moonKnown)
        bt != null -> bluetoothMenuInput(bt, connectionId in connectionsUi.rememberedBtIds)
        else ->
            PcMenuInput(
                canOpenMouse = false,
                canDisconnect = false,
                canForget = false,
                primaryActionLabelRes = R.string.dish_pair,
            )
    }
}

private fun satelliteKnownMenuInput(row: SatelliteRow.Known): PcMenuInput {
    val online = row.summary.live == LinkState.Connected
    val canMouse = online && row.mouseControlSupported && (row.sessionScopedPointer || row.summary.boundSlotIds.isNotEmpty())
    val action = mapSatelliteKnownCard(row).action?.takeIf { it.enabled }
    val primaryRes = action?.takeIf { it.kind != PcActionKind.OPEN_MOUSE && it.kind != PcActionKind.CANCEL }?.labelRes
    val canDisconnect =
        online ||
            row.summary.live == LinkState.Unstable ||
            row.summary.live == LinkState.Connecting ||
            row.awaitingApproval ||
            row.retryRemainingSec != null
    val disconnectIsCancel = row.summary.live == LinkState.Connecting || row.awaitingApproval
    return PcMenuInput(
        canOpenMouse = canMouse,
        canDisconnect = canDisconnect,
        disconnectIsCancel = disconnectIsCancel,
        canForget = true,
        primaryActionLabelRes = primaryRes,
    )
}

private fun moonlightKnownMenuInput(row: MoonlightRow.Known): PcMenuInput {
    val online = row.summary.live == LinkState.Connected
    val action = moonlightActionDisplay(row, online).takeIf { it.enabled }
    val primaryRes = action?.takeIf { it.kind != PcActionKind.OPEN_MOUSE && it.kind != PcActionKind.CANCEL }?.labelRes
    val canDisconnect = online || row.summary.live == LinkState.Unstable || row.summary.live == LinkState.Connecting
    return PcMenuInput(
        canOpenMouse = false,
        canDisconnect = canDisconnect,
        disconnectIsCancel = row.summary.live == LinkState.Connecting,
        canForget = true,
        primaryActionLabelRes = primaryRes,
    )
}

private fun bluetoothMenuInput(
    summary: ConnectionSummary,
    remembered: Boolean,
): PcMenuInput {
    val action = bluetoothActionDisplay(summary)?.takeIf { it.enabled }
    val primaryRes = action?.takeIf { it.kind != PcActionKind.CANCEL }?.labelRes
    val canDisconnect =
        summary.live == LinkState.Connected ||
            summary.live == LinkState.Connecting ||
            summary.live == LinkState.Unstable
    return PcMenuInput(
        canOpenMouse = false,
        canDisconnect = canDisconnect,
        disconnectIsCancel = summary.live == LinkState.Connecting,
        canForget = remembered,
        primaryActionLabelRes = primaryRes,
    )
}
