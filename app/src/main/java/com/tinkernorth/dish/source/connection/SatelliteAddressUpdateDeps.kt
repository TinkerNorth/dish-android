// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.repository.SatelliteAddressUpdateResult
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

internal class SatelliteAddressUpdateDeps(
    val discoveryRepo: DiscoveryGateway,
    val store: ConnectionStore,
    val json: Json,
    val gate: SatelliteTransitionGate,
    val protocol: SatelliteProtocolNegotiator,
    val hostFacts: SatelliteHostFacts,
    val connections: MutableStateFlow<Map<String, SatelliteConnection>>,
    val disconnectAt: (String) -> Unit,
    val connectUser: (DiscoveredServer) -> Unit,
)

internal suspend fun updateRememberedSatelliteAddress(
    deps: SatelliteAddressUpdateDeps,
    connectionId: String,
    host: String,
    udpPort: Int,
    httpPort: Int,
    pairPort: Int,
    beforeReconnect: (oldId: String, newId: String) -> Unit,
): ManualSatelliteConnectResult =
    when (
        val prepared =
            prepareRememberedAddressUpdate(
                connectionId,
                host,
                udpPort,
                httpPort,
                pairPort,
                deps.discoveryRepo,
                deps.store,
                deps.json,
            )
    ) {
        is ManualServerResolution.Failed -> ManualSatelliteConnectResult.Failed(prepared.error)
        is ManualServerResolution.Ready -> commitRememberedAddressUpdate(deps, connectionId, prepared.server, beforeReconnect)
    }

private fun commitRememberedAddressUpdate(
    deps: SatelliteAddressUpdateDeps,
    connectionId: String,
    target: DiscoveredServer,
    beforeReconnect: (oldId: String, newId: String) -> Unit,
): ManualSatelliteConnectResult {
    val precheckError = precheckSatelliteAddressUpdate(deps.store, connectionId, target.ip)
    if (precheckError != null) return ManualSatelliteConnectResult.Failed(precheckError)
    deps.disconnectAt(connectionId)
    val result =
        deps.store.updateSatelliteAddress(connectionId, target.ip, target.udpPort, target.httpPort, target.pairPort)
    val updated =
        (result as? SatelliteAddressUpdateResult.Updated)?.row
            ?: return ManualSatelliteConnectResult.Failed(satelliteAddressUpdateError(result))
    return finishRememberedAddressUpdate(deps, connectionId, updated, beforeReconnect)
}

private fun finishRememberedAddressUpdate(
    deps: SatelliteAddressUpdateDeps,
    connectionId: String,
    updated: RememberedSatellite,
    beforeReconnect: (oldId: String, newId: String) -> Unit,
): ManualSatelliteConnectResult {
    val finalId = updated.id
    val discovered = updated.toDiscovered()
    deps.gate.forget(connectionId)
    deps.protocol.forget(connectionId)
    deps.hostFacts.features.clearRuntimeBackendState(connectionId)
    if (finalId != connectionId) {
        deps.gate.forget(finalId)
        deps.protocol.forget(finalId)
        deps.hostFacts.migrateConnection(connectionId, finalId)
        deps.hostFacts.features.clearRuntimeBackendState(finalId)
        deps.connections.update { it - connectionId }
        beforeReconnect(connectionId, finalId)
    } else {
        deps.connections.value[connectionId]?.updateServer(discovered)
    }
    return if (deps.store.satelliteSharedKey(finalId) == null) {
        ManualSatelliteConnectResult.PairingRequired(discovered)
    } else {
        deps.connectUser(discovered)
        ManualSatelliteConnectResult.Connected(finalId)
    }
}
