// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class MoonlightSessionStateFlows(
    val connections: MutableStateFlow<Map<String, MoonlightConnection>>,
    val verifiedHostIds: MutableStateFlow<Set<String>>,
    val sessionHostIds: MutableStateFlow<Set<String>>,
    val activeVideoPlaying: MutableStateFlow<Boolean>,
    val takenOverHostIds: MutableStateFlow<Set<String>>,
    val events: MutableSharedFlow<MoonlightConnectionEvent>,
)

internal class MoonlightConvergerDeps(
    val scope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher,
    val gateway: MoonlightHttpGateway,
    val store: RememberedMoonlightRepository,
    val bindings: MoonlightBindingRepository,
    val hostFacts: MoonlightHostFactsStore,
    val discoveryController: MoonlightDiscoveryController,
    val epochs: MoonlightHostEpochs,
    val convergeLock: Mutex,
)

/**
 * Owns [MoonlightConnectionManager]'s session table convergence, pad placement, active-video
 * tracking, and serialized forget/teardown lifecycle.
 */
internal class MoonlightSessionConverger(
    private val deps: MoonlightConvergerDeps,
    private val flows: MoonlightSessionStateFlows,
    private val launcherProvider: () -> MoonlightSessionLauncher,
) {
    @Volatile private var desired: Map<String, List<MoonlightPadRequest>> = emptyMap()

    fun trackTakeoverEvent(event: MoonlightConnectionEvent) {
        when (event) {
            is MoonlightConnectionEvent.EndedByHost -> flows.takenOverHostIds.value += event.host.id
            is MoonlightConnectionEvent.AppAlreadyRunning ->
                if (!event.resumable) flows.takenOverHostIds.value += event.host.id
            else -> Unit
        }
    }

    fun findOrCreate(host: MoonlightHost): MoonlightConnection {
        val id = host.id
        val updated =
            flows.connections.updateAndGet { map ->
                if (map.containsKey(id)) {
                    map
                } else {
                    map + (id to MoonlightConnection(id, host, deps.scope, deps.ioDispatcher, ::refreshActiveVideoPlaying))
                }
            }
        return updated.getValue(id)
    }

    fun refreshActiveVideoPlaying() {
        flows.activeVideoPlaying.value =
            flows.connections.value.values
                .any { it.activeVideo != null }
    }

    fun applyDesired(nextDesired: Map<String, List<MoonlightPadRequest>>) {
        desired = nextDesired
        Log.i(TAG, "desired pads: ${nextDesired.entries.joinToString { "${it.key}=${it.value.size}" }.ifEmpty { "none" }}")
        converge()
    }

    fun converge() {
        val snapshot = desired
        deps.scope.launch(deps.ioDispatcher) {
            deps.convergeLock.withLock {
                for ((hostId, pads) in snapshot) {
                    if (pads.isEmpty()) continue
                    runCatching { convergeHost(hostId, pads) }
                        .onFailure { Log.w(TAG, "converge failed for $hostId: ${it.message}", it) }
                }
                for (hostId in flows.connections.value.keys - snapshot.filterValues { it.isNotEmpty() }.keys) {
                    runCatching { releaseHost(hostId) }
                        .onFailure { Log.w(TAG, "release failed for $hostId: ${it.message}", it) }
                }
                publishSessionHosts()
            }
        }
    }

    fun publishSessionHosts() {
        val active =
            flows.connections.value
                .filterValues { it.pads.value.isNotEmpty() && it.state.value != MoonlightSessionState.Idle }
                .keys
        flows.sessionHostIds.value = active
        if (active.isNotEmpty()) flows.takenOverHostIds.value -= active
    }

    fun hostFor(hostId: String): MoonlightHost? =
        flows.connections.value[hostId]
            ?.host
            ?.value
            ?: deps.store.get(hostId)?.toHost()
            ?: deps.discoveryController.findById(hostId)

    fun forget(id: String) {
        deps.scope.launch(deps.ioDispatcher) {
            deps.convergeLock.withLock {
                deps.epochs.bump(id)
                val host = hostFor(id)
                Log.i(TAG, "forgetting ${host?.address ?: id}")
                releaseSessionFor(id, host)
                deps.epochs.alone { erase(id) }
                publishSessionHosts()
            }
        }
    }

    fun releaseSessionFor(
        id: String,
        host: MoonlightHost?,
    ) {
        val conn = flows.connections.value[id] ?: return
        val live = conn.state.value == MoonlightSessionState.Live
        conn.pads.value.keys
            .toList()
            .forEach(conn::releasePad)
        conn.markDisconnected()
        if (live && host != null) bestEffort { launcherProvider().cancelHostApp(host) }
    }

    private suspend fun convergeHost(
        hostId: String,
        pads: List<MoonlightPadRequest>,
    ) {
        val host = hostFor(hostId)
        if (host == null) {
            Log.w(TAG, "no host for $hostId; ${pads.size} pad(s) cannot be placed")
            return
        }
        val conn = findOrCreate(host)
        conn.updateHost(host)
        val wanted = pads.associateBy { it.slotId }
        for (slotId in conn.pads.value.keys - wanted.keys) conn.releasePad(slotId)
        when (moonlightConverge(conn.state.value, wanted.size)) {
            MoonlightConverge.WAIT -> Unit
            MoonlightConverge.OPEN -> {
                placeMoonlightPads(conn, wanted.values)
                launcherProvider().openStream(conn, host)
            }
            MoonlightConverge.ANNOUNCE -> {
                repeat(placeMoonlightPads(conn, wanted.values).size) {
                    flows.events.emit(MoonlightConnectionEvent.HostFull(host))
                }
            }
            MoonlightConverge.RELEASE, MoonlightConverge.CANCEL -> releaseHost(hostId)
        }
    }

    private fun releaseHost(hostId: String) {
        val conn = flows.connections.value[hostId] ?: return
        conn.pads.value.keys
            .toList()
            .forEach(conn::releasePad)
        val cancels = moonlightConverge(conn.state.value, wantedPads = 0) == MoonlightConverge.CANCEL
        conn.markDisconnected()
        if (cancels) bestEffort { launcherProvider().cancelHostApp(conn.host.value) }
    }

    private fun erase(id: String) {
        deps.store.remove(id)
        deps.bindings.forHost(id).forEach { deps.bindings.remove(it.descriptor) }
        deps.gateway.forgetPin(id)
        deps.hostFacts.forget(id)
        flows.connections.updateAndGet { it - id }
        deps.discoveryController.removeHost(id)
        flows.verifiedHostIds.value -= id
        flows.takenOverHostIds.value -= id
        deps.epochs.bump(id)
    }

    private companion object {
        const val TAG = "MoonlightConnectionMgr"
    }
}
