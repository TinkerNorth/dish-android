// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val SATELLITE_DISC_PORT = 9879
private const val SATELLITE_DISC_TIMEOUT_MS = 4000

/**
 * Owns single-flight Satellite LAN discovery sweeps, canonical host sorting, MAC learning, and
 * retry wake-target selection for [SatelliteConnectionManager].
 */
internal class SatelliteDiscoveryController(
    private val scope: CoroutineScope,
    private val discoverServers: suspend (Int, Int) -> List<DiscoveredServer>,
    private val store: ConnectionStore,
    private val gate: SatelliteTransitionGate,
    private val rememberedMacs: RememberedMacStore?,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val _discoveredServers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredServer>> = _discoveredServers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _lastScanAtMs = MutableStateFlow<Long?>(null)
    val lastScanAtMs: StateFlow<Long?> = _lastScanAtMs.asStateFlow()

    private val discoveryLock = Mutex()
    private var manualDiscoveryJob: Job? = null

    fun startDiscovery(
        connectionsSnapshot: () -> Map<String, SatelliteConnection>,
        onWakeTarget: (DiscoveredServer) -> Unit,
    ) {
        if (!_isScanning.compareAndSet(expect = false, update = true)) return
        manualDiscoveryJob =
            scope.launch {
                try {
                    sweepDiscoveryOnce(connectionsSnapshot, onWakeTarget)
                    _lastScanAtMs.value = nowMs()
                } finally {
                    _isScanning.value = false
                }
            }
    }

    fun stopDiscovery() {
        manualDiscoveryJob?.cancel()
        manualDiscoveryJob = null
    }

    suspend fun sweepDiscoveryOnce(
        connectionsSnapshot: () -> Map<String, SatelliteConnection>,
        onWakeTarget: (DiscoveredServer) -> Unit,
    ) {
        val wakeTargets =
            discoveryLock.withLock {
                val servers = discoverServers(SATELLITE_DISC_PORT, SATELLITE_DISC_TIMEOUT_MS)
                currentCoroutineContext().ensureActive()
                servers.forEach { srv -> rememberedMacs?.learnMac(satelliteConnectionIdFor(srv), srv.macAddress) }
                store.refreshFromDiscovery(servers)
                val targets = collectDiscoveredRetryTargets(servers, connectionsSnapshot(), store, gate)
                val normalized =
                    servers.sortedWith(compareBy(DiscoveredServer::name, DiscoveredServer::ip, DiscoveredServer::udpPort))
                if (satelliteHostsDiffer(_discoveredServers.value, normalized)) _discoveredServers.value = normalized
                targets
            }
        wakeTargets.forEach(onWakeTarget)
    }
}

private data class SatelliteHostProjection(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val httpPort: Int,
    val pairPort: Int,
)

private fun satelliteHostProjection(server: DiscoveredServer): SatelliteHostProjection =
    SatelliteHostProjection(
        id = satelliteConnectionIdFor(server),
        name = server.name,
        address = server.ip,
        port = server.udpPort,
        httpPort = server.httpPort,
        pairPort = server.pairPort,
    )

internal fun collectDiscoveredRetryTargets(
    servers: List<DiscoveredServer>,
    connections: Map<String, SatelliteConnection>,
    store: ConnectionStore,
    gate: SatelliteTransitionGate,
): List<DiscoveredServer> {
    val wakeTargets = mutableListOf<DiscoveredServer>()
    servers.forEach { server ->
        val id = satelliteConnectionIdFor(server)
        val conn = connections[id]
        val idle = conn == null || conn.state.value == SatelliteSessionState.Idle
        if (conn != null && idle && satelliteHostProjection(conn.server.value) != satelliteHostProjection(server)) {
            conn.updateServer(server)
        }
        if (store.satelliteSharedKey(id) != null && idle && gate.wakePendingRetry(id)) {
            wakeTargets += store.remembered().firstOrNull { it.id == id }?.toDiscovered() ?: server
        }
    }
    return wakeTargets
}

internal fun satelliteHostsDiffer(
    current: List<DiscoveredServer>,
    incoming: List<DiscoveredServer>,
): Boolean = current.map(::satelliteHostProjection).sortedBy { it.id } != incoming.map(::satelliteHostProjection).sortedBy { it.id }
