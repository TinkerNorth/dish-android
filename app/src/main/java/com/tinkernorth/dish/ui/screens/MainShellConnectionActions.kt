// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.resolveServerById
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.bluetoothActionDisplay
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.connections.moonlightActionDisplay
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import kotlinx.coroutines.flow.StateFlow

internal fun MainShellController.handleConnectionPrimary(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val satKnown = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val satDisc =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
            satelliteConnectionIdFor(it.server) == connectionId
        }
    val moonKnown = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val moonDisc = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
    val btSummary = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
    when {
        satKnown != null -> handleSatelliteAction(satKnown)
        satDisc != null -> openPairing(satDisc.server)
        moonKnown != null -> handleMoonlightAction(moonKnown)
        moonDisc != null -> hooks.pairMoonlight(moonDisc.host)
        btSummary != null -> handleBluetoothAction(btSummary)
    }
}

private fun MainShellController.handleMoonlightAction(row: MoonlightRow.Known) {
    val online = row.summary.live == LinkState.Connected
    val action = moonlightActionDisplay(row, online)
    when (action.kind) {
        PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
            val host = deps.moonlight.rememberedHost(row.summary.id) ?: return
            hooks.pairMoonlight(host)
        }
        PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(row.summary.id)
        PcActionKind.CANCEL -> deps.moonlight.disconnect(row.summary.id)
        PcActionKind.OPEN_MOUSE -> selectConnection(row.summary.id)
        else -> Unit
    }
}

private fun MainShellController.handleBluetoothAction(summary: ConnectionSummary) {
    val action = bluetoothActionDisplay(summary) ?: return
    when (action.kind) {
        PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(summary.id)
        PcActionKind.PAIR_AGAIN -> hooks.onBlockerAction("bt-stale:${summary.id}")
        PcActionKind.CANCEL -> deps.btRegistry.stop(summary.id)
        else -> Unit
    }
}

private fun MainShellController.handleSatelliteAction(row: SatelliteRow.Known) {
    val action = mapSatelliteKnownCard(row).action ?: return
    when (action.kind) {
        PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(row.summary.id)
        PcActionKind.CANCEL -> deps.satellite.disconnect(row.summary.id)
        PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
            val target = deps.satellite.resolveServerById(row.summary.id)
            if (target != null) openPairing(target)
        }
        PcActionKind.OPEN_MOUSE -> openMouseForSatellite(row)
        PcActionKind.HOW_TO_UPDATE ->
            hooks.performSessionAction(
                ShellSessionAction.OpenExternalUrl(
                    deps.context.getString(R.string.url_github),
                    deps.context.getString(R.string.dish_how_to_update),
                ),
            )
        PcActionKind.UPDATE_DISH ->
            hooks.performSessionAction(
                ShellSessionAction.OpenExternalUrl(
                    deps.context.getString(R.string.url_github),
                    deps.context.getString(R.string.dish_update_dish),
                ),
            )
    }
}

internal fun MainShellController.handlePcDetail(
    connectionId: String,
    intent: PcDetailIntent,
    connectionsUi: ConnectionsUiState,
) {
    when (intent) {
        PcDetailIntent.PrimaryAction -> handleConnectionPrimary(connectionId, connectionsUi)
        PcDetailIntent.OpenMouse -> openMouseForConnection(connectionId, connectionsUi)
        PcDetailIntent.Disconnect -> disconnectConnection(connectionId)
        PcDetailIntent.PairAgain, PcDetailIntent.ReopenPairing -> pairAgainConnection(connectionId)
        PcDetailIntent.ForgetConfirmed -> {
            deps.hub.forgetConnection(connectionId)
            navViewModel.update { it.copy(selectedConnectionId = null) }
        }
        PcDetailIntent.InspectHost -> {
            val label = deps.hub.summary(connectionId)?.label ?: connectionId
            deps.nav.toHostInspector(connectionId, label)
        }
        PcDetailIntent.PinToHomeScreen -> {
            val (label, kind) = resolveConnectionKindForShortcut(connectionId, connectionsUi) ?: return
            hooks.performSessionAction(ShellSessionAction.PinPcShortcut(connectionId, label, kind))
        }
        PcDetailIntent.BindController -> startBindControllerToConnection(connectionId, connectionsUi)
        PcDetailIntent.EditAddress -> openEditAddressForConnection(connectionId)
        PcDetailIntent.CopyAddress -> copyConnectionAddress(connectionId, connectionsUi)
        is PcDetailIntent.OpenController -> requestOpenEditBinding(intent.slotId)
        else -> handlePcDetailPlayIntent(connectionId, intent, connectionsUi)
    }
}

internal fun MainShellController.disconnectConnection(connectionId: String) {
    deps.satellite.disconnect(connectionId)
    deps.moonlight.disconnect(connectionId)
    if (isBluetoothSessionId(connectionId)) deps.btRegistry.disconnect(connectionId)
}

internal fun MainShellController.pairAgainConnection(connectionId: String) {
    val active = state.value.activePairing
    if (active != null && satelliteConnectionIdFor(active.server) == connectionId) {
        openPairing(active.server)
        return
    }
    val satServer = deps.satellite.resolveServerById(connectionId)
    if (satServer != null) {
        openPairing(satServer)
        return
    }
    val moonlightHost = deps.moonlight.rememberedHost(connectionId)
    if (moonlightHost != null) {
        hooks.pairMoonlight(moonlightHost)
    }
}

internal fun MainShellController.openMouseForConnection(
    connectionId: String?,
    connectionsUi: ConnectionsUiState = ConnectionsUiState.Empty,
) {
    val connectionsFlow: StateFlow<*> = deps.hub.connections
    val liveConns = (connectionsFlow.value as? List<*>)?.filterIsInstance<ConnectionSummary>().orEmpty()
    if (liveConns.isNotEmpty()) {
        val (targetId, slotId) = resolveLiveMouseTarget(connectionId, liveConns, deps.hostFeatures) ?: return
        if (isShowingPictureHere(targetId)) {
            deps.nav.toPlaySurface(connectionId = targetId, initialLayer = PlayLayer.MOUSE)
        } else {
            deps.nav.toMouse(connectionId = targetId, slotId = slotId)
        }
        return
    }
    val target =
        if (connectionId != null) {
            connectionsUi.satelliteRows
                .filterIsInstance<SatelliteRow.Known>()
                .firstOrNull { it.summary.id == connectionId }
        } else {
            connectionsUi.satelliteRows
                .filterIsInstance<SatelliteRow.Known>()
                .firstOrNull { it.summary.live == LinkState.Connected && it.mouseControlSupported }
        } ?: return
    openMouseForSatellite(target)
}

private fun resolveLiveMouseTarget(
    connectionId: String?,
    connections: List<ConnectionSummary>,
    features: Map<String, HostFeatureSet>,
): Pair<String, String>? =
    connections.firstNotNullOfOrNull { summary ->
        val matchesId = connectionId == null || summary.id == connectionId
        val feat = features[summary.id]
        val mouseSupported = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
        val sessionScopedPointer = (feat?.protocolVersion ?: 0) >= DISH_PROTOCOL_SESSION_POINTER
        val slotId =
            when {
                !matchesId || summary.kind != ConnectionKind.SATELLITE || summary.live != LinkState.Connected -> null
                !mouseSupported -> null
                summary.boundSlotIds.isNotEmpty() -> summary.boundSlotIds.first()
                sessionScopedPointer -> MouseOverlayActivity.SLOT_SESSION_POINTER
                else -> null
            }
        slotId?.let { summary.id to it }
    }

private fun MainShellController.openMouseForSatellite(row: SatelliteRow.Known) {
    if (row.summary.live != LinkState.Connected || !row.mouseControlSupported) return
    val slotId =
        row.summary.boundSlotIds.firstOrNull()
            ?: if (row.sessionScopedPointer) MouseOverlayActivity.SLOT_SESSION_POINTER else return
    if (isShowingPictureHere(row.summary.id)) {
        deps.nav.toPlaySurface(connectionId = row.summary.id, initialLayer = PlayLayer.MOUSE)
    } else {
        deps.nav.toMouse(connectionId = row.summary.id, slotId = slotId)
    }
}
