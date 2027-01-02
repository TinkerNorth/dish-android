// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

internal enum class SatelliteSection { PAIRED, FOUND }

// Maps the satellite session FSM and pairing facts to the UI LinkState. Separates an explicit PC
// refusal (NOT_PAIRED / BAD_PROOF / UNPAIRED -> LinkState.Stale) from simply holding no shared key
// (e.g. a backup restore or unpaired host -> LinkState.Found when answering, LinkState.Saved when
// offline, never Stale).
internal fun satelliteLinkState(
    state: SatelliteSessionState?,
    hasSharedKey: Boolean,
    refusedByHost: Boolean,
    isDiscovered: Boolean,
): LinkState =
    when (state) {
        SatelliteSessionState.Live -> LinkState.Connected
        SatelliteSessionState.Linking -> LinkState.Connecting
        SatelliteSessionState.Faltering -> LinkState.Unstable
        SatelliteSessionState.Idle, null ->
            when {
                hasSharedKey && isDiscovered -> LinkState.Ready
                hasSharedKey -> LinkState.Saved
                refusedByHost -> LinkState.Stale
                isDiscovered -> LinkState.Found
                else -> LinkState.Saved
            }
    }

internal fun satelliteHoldsPairing(
    state: SatelliteSessionState?,
    hasSharedKey: Boolean,
    refusedByHost: Boolean,
): Boolean = satelliteSectionFor(state, hasSharedKey, refusedByHost) == SatelliteSection.PAIRED

internal fun satelliteSectionFor(
    state: SatelliteSessionState?,
    hasSharedKey: Boolean,
    refusedByHost: Boolean,
): SatelliteSection =
    when {
        state == SatelliteSessionState.Live || state == SatelliteSessionState.Faltering -> SatelliteSection.PAIRED
        hasSharedKey || refusedByHost -> SatelliteSection.PAIRED
        else -> SatelliteSection.FOUND
    }

// The satellite side folded into one value: live connections, what discovery currently sees,
// what the store remembers, which ids hold a key, which were refused by their host, and which the
// person closed.
private data class SatelliteWorld(
    val connections: Map<String, SatelliteConnection>,
    val discoveredIds: Set<String>,
    val remembered: List<RememberedSatellite>,
    val keyedIds: Set<String>,
    val refusedIds: Set<String>,
    val closedIds: Set<String>,
)

// The Bluetooth side: live slot states, remembered hosts, the stale ones among them, and the ones
// the person closed.
private data class BluetoothWorld(
    val states: Map<String, BluetoothGamepadRegistry.SlotState>,
    val remembered: List<RememberedBt>,
    val staleIds: Set<String>,
    val closedIds: Set<String>,
)

// The slot tables every kind of host is summarised against.
private data class SlotWorld(
    val bindings: Map<String, String>,
    val types: Map<Pair<String, String>, Int>,
)

@Singleton
class ConnectionsComposer
    @Inject
    constructor(
        private val copy: ConnectionDetailCopy,
        private val satellite: SatelliteConnectionManager,
        private val bt: BluetoothGamepadRegistry,
        private val moonlight: MoonlightConnectionManager,
        private val store: ConnectionStore,
        private val bindingStore: SlotBindingStore,
        private val typeStore: ControllerTypeStore,
        scope: CoroutineScope,
    ) : AbstractComposer<List<ConnectionSummary>>(scope, emptyList()) {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val flatSatConnections: Flow<Map<String, SatelliteConnection>> =
            satellite.connections.flatMapLatest(::flattenSatelliteStates)

        // The Moonlight world folded into one flow (live sessions + discovered + remembered) so it can
        // ride the combine as a single source, mirroring how the satellite side is assembled.
        @OptIn(ExperimentalCoroutinesApi::class)
        private val moonlightWorld: Flow<MoonlightWorld> =
            moonlight.connections.flatMapLatest(::moonlightWorldFor)

        // Outer map only re-emits on add/remove; flatten so state transitions surface.
        private fun flattenSatelliteStates(satMap: Map<String, SatelliteConnection>): Flow<Map<String, SatelliteConnection>> =
            if (satMap.isEmpty()) {
                flowOf(satMap)
            } else {
                combine(satMap.values.flatMap { listOf(it.state, it.slots) }) { satMap }
            }

        private fun moonlightWorldFor(connMap: Map<String, MoonlightConnection>): Flow<MoonlightWorld> {
            val stateTrigger: Flow<Unit> =
                if (connMap.isEmpty()) flowOf(Unit) else combine(connMap.values.map { it.state }) { }
            return combine(
                stateTrigger,
                moonlight.discovered,
                moonlight.remembered,
            ) { _, discovered, remembered -> MoonlightWorld(connMap, discovered, remembered) }
        }

        private val satellitePairingFacts: Flow<Pair<Set<String>, Set<String>>> =
            combine(
                store.satelliteSharedKeyIdsFlow,
                satellite.staleSatelliteIds,
                store.refusedSatelliteIdsFlow,
            ) { keyed, runtimeRefused, persistedRefused ->
                keyed to (runtimeRefused + persistedRefused)
            }

        // The persisted "known" universe rides each world's combine so a remember/forget re-derives
        // the list instead of an out-of-band store read that could leave a ghost or a missing row.
        private val satelliteWorld: Flow<SatelliteWorld> =
            combine(
                flatSatConnections,
                satellite.discoveredServers,
                store.rememberedSatellitesFlow,
                satellitePairingFacts,
                satellite.closedByThePerson,
            ) { connections, discovered, remembered, (keyed, refused), closed ->
                SatelliteWorld(connections, discoveredIdSet(discovered), remembered, keyed, refused, closed)
            }

        private val bluetoothWorld: Flow<BluetoothWorld> =
            combine(bt.states, store.rememberedBtFlow, bt.staleBtIds, bt.closedByThePerson) { states, remembered, stale, closed ->
                BluetoothWorld(states, remembered, stale.keys, closed)
            }

        private val slotWorld: Flow<SlotWorld> = combine(bindingStore.state, typeStore.state, ::SlotWorld)

        override fun upstream(): Flow<List<ConnectionSummary>> =
            combine(satelliteWorld, bluetoothWorld, slotWorld, moonlightWorld, ::buildSummaries)
                .distinctUntilChanged()

        private fun discoveredIdSet(discovered: List<DiscoveredServer>): Set<String> =
            discovered.mapTo(mutableSetOf()) { satelliteConnectionIdFor(it) }

        private fun buildSummaries(
            satellites: SatelliteWorld,
            bluetooth: BluetoothWorld,
            slots: SlotWorld,
            moonlight: MoonlightWorld,
        ): List<ConnectionSummary> {
            val result = mutableListOf<ConnectionSummary>()
            val boundSlotsByConnId = groupBoundSlotsByConnection(slots.bindings)

            val rememberedById = satellites.remembered.associateBy { it.id }
            val satIds = (rememberedById.keys + satellites.connections.keys).toSet()
            for (id in satIds) {
                val conn = satellites.connections[id]
                val hasSharedKey = id in satellites.keyedIds || !store.satelliteSharedKey(id).isNullOrEmpty()
                val refusedByHost = id in satellites.refusedIds
                // Never promote an unpaired in-flight discovery/pairing session into Connections
                // before it is remembered, holds a shared key, was refused, or goes Live.
                val isSurfaced =
                    id in rememberedById ||
                        hasSharedKey ||
                        refusedByHost ||
                        conn?.state?.value == SatelliteSessionState.Live ||
                        conn?.state?.value == SatelliteSessionState.Faltering
                if (!isSurfaced) continue
                buildSatelliteSummary(
                    id = id,
                    conn = conn,
                    remembered = rememberedById[id],
                    boundSlotIds = boundSlotsByConnId[id].orEmpty(),
                    types = slots.types,
                    discoveredIds = satellites.discoveredIds,
                    hasSharedKey = hasSharedKey,
                    refusedByHost = refusedByHost,
                    isClosedByThePerson = id in satellites.closedIds,
                )?.let(result::add)
            }

            result += buildMoonlightSummaries(moonlight, boundSlotsByConnId, slots.types)

            val rememberedBtIds = mutableSetOf<String>()
            for (entry in bluetooth.remembered) {
                rememberedBtIds += entry.id
                result +=
                    buildRememberedBtSummary(
                        entry = entry,
                        slotState = bluetooth.states[entry.id],
                        boundSlotIds = boundSlotsByConnId[entry.id].orEmpty(),
                        isStale = entry.id in bluetooth.staleIds,
                        isClosedByThePerson = entry.id in bluetooth.closedIds,
                    )
            }

            for ((id, slotState) in bluetooth.states) {
                if (id in rememberedBtIds) continue
                result += buildTransientBtSummary(id, slotState, boundSlotsByConnId[id].orEmpty())
            }
            return result
        }

        private fun groupBoundSlotsByConnection(bindings: Map<String, String>): Map<String, List<String>> {
            if (bindings.isEmpty()) return emptyMap()
            val grouped = HashMap<String, MutableList<String>>(bindings.size)
            for ((slotId, connId) in bindings) {
                grouped.getOrPut(connId) { mutableListOf() }.add(slotId)
            }
            return grouped
        }

        private fun buildSatelliteSummary(
            id: String,
            conn: SatelliteConnection?,
            remembered: RememberedSatellite?,
            boundSlotIds: List<String>,
            types: Map<Pair<String, String>, Int>,
            discoveredIds: Set<String>,
            hasSharedKey: Boolean,
            refusedByHost: Boolean,
            isClosedByThePerson: Boolean,
        ): ConnectionSummary? {
            val server = conn?.server?.value ?: remembered?.toDiscovered() ?: return null
            val sessionState = conn?.state?.value
            val live =
                satelliteLinkState(
                    state = sessionState,
                    hasSharedKey = hasSharedKey,
                    refusedByHost = refusedByHost,
                    isDiscovered = id in discoveredIds,
                )
            val holdsPairing =
                satelliteHoldsPairing(
                    state = sessionState,
                    hasSharedKey = hasSharedKey,
                    refusedByHost = refusedByHost,
                )
            val slots = conn?.slots?.value.orEmpty()
            return ConnectionSummary(
                id = id,
                kind = ConnectionKind.SATELLITE,
                label = server.name.ifEmpty { server.ip },
                detail = copy.discoveredRowDetail(server.ip, server.udpPort),
                live = live,
                boundSlotIds = boundSlotIds,
                satelliteControllerTypes = buildSlotTypes(id, boundSlotIds, types),
                closedByThePerson = isClosedByThePerson,
                unregisteredSlotIds = boundSlotIds.filterTo(mutableSetOf()) { slots[it]?.registered != true },
                holdsPairing = holdsPairing,
            )
        }

        private fun buildRememberedBtSummary(
            entry: RememberedBt,
            slotState: BluetoothGamepadRegistry.SlotState?,
            boundSlotIds: List<String>,
            isStale: Boolean,
            isClosedByThePerson: Boolean,
        ): ConnectionSummary {
            val live =
                if (isStale && slotState?.connected != true) {
                    LinkState.Stale
                } else {
                    liveStateOf(slotState)
                }
            return ConnectionSummary(
                id = entry.id,
                kind = ConnectionKind.BLUETOOTH,
                label = entry.name.ifEmpty { entry.mac },
                detail = copy.btRowDetail(entry.profileName, entry.mac),
                live = live,
                boundSlotIds = boundSlotIds,
                btProfile = entry.profileName,
                closedByThePerson = isClosedByThePerson,
            )
        }

        private fun buildTransientBtSummary(
            id: String,
            slotState: BluetoothGamepadRegistry.SlotState,
            boundSlotIds: List<String>,
        ): ConnectionSummary {
            val detail =
                when {
                    slotState.connected -> slotState.connectedName.orEmpty()
                    slotState.registered -> copy.btTransientReadyToPair()
                    slotState.acquiring || slotState.autoReconnecting -> copy.btTransientAcquiring()
                    else -> copy.btTransientIdle()
                }
            return ConnectionSummary(
                id = id,
                kind = ConnectionKind.BLUETOOTH,
                label = slotState.profileName ?: copy.defaultBluetoothGamepadLabel(),
                detail = detail,
                live = liveStateOf(slotState),
                boundSlotIds = boundSlotIds,
                btProfile = slotState.profileName,
            )
        }

        private fun liveStateOf(slotState: BluetoothGamepadRegistry.SlotState?): LinkState =
            when {
                slotState?.connected == true -> LinkState.Connected
                slotState?.registered == true ||
                    slotState?.autoReconnecting == true ||
                    slotState?.acquiring == true -> LinkState.Connecting
                else -> LinkState.Saved
            }

        private fun buildSlotTypes(
            connId: String,
            boundSlotIds: List<String>,
            satTypes: Map<Pair<String, String>, Int>,
        ): Map<String, Int> {
            val out = mutableMapOf<String, Int>()
            for (slotId in boundSlotIds) {
                val type = satTypes[connId to slotId] ?: continue
                out[slotId] = type
            }
            return out
        }

        // Remembered hosts first, then discovered hosts not already remembered under their id.
        private fun buildMoonlightSummaries(
            world: MoonlightWorld,
            boundSlotsByConnId: Map<String, List<String>>,
            types: Map<Pair<String, String>, Int>,
        ): List<ConnectionSummary> {
            val rememberedById = world.remembered.associateBy { it.id }
            val discoveredById = world.discovered.associateBy { it.id }
            val ids = (rememberedById.keys + discoveredById.keys + world.connections.keys).toSet()
            return ids.map { id ->
                val conn = world.connections[id]
                val host = conn?.host?.value ?: rememberedById[id]?.toHost() ?: discoveredById.getValue(id)
                val live = moonlightLinkState(conn?.state?.value, discovered = id in discoveredById)
                val bound = boundSlotsByConnId[id].orEmpty()
                ConnectionSummary(
                    id = id,
                    kind = ConnectionKind.MOONLIGHT,
                    label = host.name.ifEmpty { host.endpoint },
                    detail = copy.moonlightRowDetail(host.endpoint),
                    live = live,
                    boundSlotIds = bound,
                    satelliteControllerTypes = buildSlotTypes(id, bound, types),
                )
            }
        }
    }

// Flattened Moonlight state: live sessions, discovered hosts, remembered hosts.
internal data class MoonlightWorld(
    val connections: Map<String, MoonlightConnection>,
    val discovered: List<MoonlightHost>,
    val remembered: List<RememberedMoonlight>,
)

// Maps the Moonlight session FSM to the shared UI LinkState (pulled out for testability).
// A dropped or host-ended session is not a live link and never a degraded one: nothing is
// routing, so it reads the same as no session at all and the binding screen says which it was.
internal fun moonlightLinkState(
    state: MoonlightSessionState?,
    discovered: Boolean,
): LinkState =
    when (state) {
        MoonlightSessionState.Live -> LinkState.Connected
        MoonlightSessionState.Launching -> LinkState.Connecting
        MoonlightSessionState.Idle,
        MoonlightSessionState.Dropped,
        MoonlightSessionState.Ended,
        null,
        -> if (discovered) LinkState.Ready else LinkState.Saved
    }
