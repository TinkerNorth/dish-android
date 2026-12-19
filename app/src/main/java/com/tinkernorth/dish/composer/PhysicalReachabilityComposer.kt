// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.isSyntheticId
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.TelemetrySink
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.PresenceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PhysicalReachabilityComposer
    @Inject
    constructor(
        private val registry: PhysicalGamepadRegistry,
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val presence: PresenceSource,
        scope: CoroutineScope,
    ) : AbstractComposer<Map<String, TelemetrySink>>(scope, emptyMap()) {
        override fun upstream(): Flow<Map<String, TelemetrySink>> =
            reachableSlots(
                registry.devices,
                hub.bindings,
                hub.connections,
                satellite.connections,
                moonlight.connections,
                presence.state,
            )
    }

@OptIn(ExperimentalCoroutinesApi::class)
internal fun reachableSlots(
    devices: Flow<Map<Int, PhysicalGamepadRegistry.Device>>,
    bindings: Flow<Map<String, String>>,
    summaries: Flow<List<ConnectionSummary>>,
    connections: Flow<Map<String, SatelliteConnection>>,
    moonlightConnections: Flow<Map<String, MoonlightConnection>> = flowOf(emptyMap()),
    presence: Flow<DishPresence> = flowOf(DishPresence.ON_SCREEN),
): Flow<Map<String, TelemetrySink>> =
    combine(connections, moonlightConnections, ::Pair).flatMapLatest { (satConns, moonConns) ->
        reachableSinksFlow(devices, bindings, summaries, presence, satConns, moonConns)
    }

// Outer maps only re-emit on add/remove; fold each slot/pad table so
// post-CONNECT registrations (every auto-reconnect) are picked up.
private fun reachableSinksFlow(
    devices: Flow<Map<Int, PhysicalGamepadRegistry.Device>>,
    bindings: Flow<Map<String, String>>,
    summaries: Flow<List<ConnectionSummary>>,
    presence: Flow<DishPresence>,
    satConns: Map<String, SatelliteConnection>,
    moonConns: Map<String, MoonlightConnection>,
): Flow<Map<String, TelemetrySink>> {
    val innerFlows: List<Flow<Any>> =
        satConns.values.map { it.slots } + moonConns.values.map { it.pads }
    val innerTrigger: Flow<Unit> =
        if (innerFlows.isEmpty()) flowOf(Unit) else combine(innerFlows) { }
    val deviceIds: Flow<Set<Int>> = devices.map { it.keys }.distinctUntilChanged()
    return combine(deviceIds, bindings, summaries, presence, innerTrigger) { ids, binds, summ, where, _ ->
        reachableSinks(padsAbleToReport(ids, where), binds, summ, satConns, moonConns)
    }.distinctUntilChanged()
}

// A pad the window feeds is quiet while Dish has no screen in front, so nothing of it (motion,
// battery, its touch surface) is sent on its behalf either.
internal fun padsAbleToReport(
    deviceIds: Set<Int>,
    presence: DishPresence,
): Set<Int> = if (presence == DishPresence.ON_SCREEN) deviceIds else deviceIds.filterTo(mutableSetOf(), ::isSyntheticId)

internal fun reachableSinks(
    deviceIds: Set<Int>,
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
    connections: Map<String, SatelliteConnection>,
    moonlightConnections: Map<String, MoonlightConnection> = emptyMap(),
): Map<String, TelemetrySink> {
    val summariesById = summaries.associateBy { it.id }
    return deviceIds
        .map { it.toString() }
        .mapNotNull { slotId ->
            telemetrySinkFor(slotId, bindings, summariesById, connections, moonlightConnections)
                ?.let { slotId to it }
        }.toMap()
}

internal fun telemetrySinkFor(
    slotId: String,
    bindings: Map<String, String>,
    summariesById: Map<String, ConnectionSummary>,
    connections: Map<String, SatelliteConnection>,
    moonlightConnections: Map<String, MoonlightConnection> = emptyMap(),
): TelemetrySink? {
    val cid = bindings[slotId] ?: return null
    val summary = summariesById[cid] ?: return null
    if (summary.live != LinkState.Connected) return null
    return when (summary.kind) {
        ConnectionKind.SATELLITE ->
            connections[cid]?.takeIf { it.slots.value[slotId]?.registered == true }
        // A Moonlight sink is reachable once the pad is announced on the
        // live control stream; the connection itself gates motion on the
        // host's MOTION_EVENT request.
        ConnectionKind.MOONLIGHT ->
            moonlightConnections[cid]?.takeIf { it.padFor(slotId) != null }
        // The Bluetooth HID descriptor is a plain gamepad: no telemetry lane.
        ConnectionKind.BLUETOOTH -> null
    }
}

internal fun satelliteSinkFor(
    slotId: String,
    bindings: Map<String, String>,
    summariesById: Map<String, ConnectionSummary>,
    connections: Map<String, SatelliteConnection>,
): SatelliteConnection? = telemetrySinkFor(slotId, bindings, summariesById, connections) as? SatelliteConnection
