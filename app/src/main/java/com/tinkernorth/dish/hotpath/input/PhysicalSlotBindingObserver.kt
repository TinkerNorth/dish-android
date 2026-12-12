// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.lights.FrameworkLightGateway
import com.tinkernorth.dish.source.lights.LightSource
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.PresenceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

// The ordered native/hub effects reconcileSlots resolves from one snapshot. Kept a pure value type so
// the routing decision (which physical device id lands on which server-side controller) is testable
// without the JNI side effects; getting it wrong routes input to the wrong controller.
sealed interface BindOp {
    val deviceId: Int

    data class BindSatellite(
        override val deviceId: Int,
        val connectionId: String,
        val handle: Int,
        val controllerIndex: Int,
    ) : BindOp

    data class BindBluetooth(
        override val deviceId: Int,
        val connectionId: String,
    ) : BindOp

    data class BindMoonlight(
        override val deviceId: Int,
        val connectionId: String,
        val controllerNumber: Int,
    ) : BindOp

    data class Unbind(
        override val deviceId: Int,
    ) : BindOp

    data class Forget(
        override val deviceId: Int,
    ) : BindOp

    // The departed-id path also drops the hub binding for the slot, so a re-added id re-binds cleanly.
    data class ReleaseHubBinding(
        override val deviceId: Int,
    ) : BindOp
}

// Flat, immutable view of one satellite connection captured once per push so reconcileSlots stays pure.
// Absence of a key means the connection is unknown locally (the old `satellite.get(cid) == null`).
data class SatelliteSlotSnapshot(
    val handle: Int,
    val slots: Map<String, SatelliteConnection.SlotBinding>,
)

// Pure reconciler. Ordering guarantee: every departed-id op (Unbind, Forget for a framework id, then
// ReleaseHubBinding) precedes every present-id bind, so a re-added device id cannot bind onto a
// controller index a stale entry still owns. A present device only emits BindSatellite when its
// session is known with a live handle and its slot is registered, and BindBluetooth only when the
// connection is actually connected now; otherwise it emits Unbind.
// Departed = ids that vanished since the last pass PLUS any numeric binding whose device the
// registry no longer knows: a device that left while the observer was stopped is in neither
// `present` nor `lastBound`, and without the sweep its slot would be re-declared to the satellite
// on every reconnect forever. Non-numeric slot ids (the on-screen controller) are never swept.
// A present pad the window feeds is let go while Dish has no screen in front ([windowOpen] false):
// it has no events to send, and its hub binding stays for the screen's return.
fun reconcileSlots(
    present: Set<Int>,
    lastBound: Set<Int>,
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
    perConnectionSlotInfo: Map<String, SatelliteSlotSnapshot>,
    btConnectedIds: Set<String>,
    moonlightLiveIds: Set<String> = emptySet(),
    moonlightPadNumbers: Map<String, Int> = emptyMap(),
    windowOpen: Boolean = true,
): List<BindOp> {
    val ops = mutableListOf<BindOp>()
    val staleBound = bindings.keys.mapNotNull { it.toIntOrNull() }.filter { it !in present }
    for (id in (lastBound - present) + staleBound) {
        ops += BindOp.Unbind(id)
        // A claimed USB synthetic (negative id) is freed by detachUsbDevice, not forgetPhysicalDevice.
        if (id >= 0) ops += BindOp.Forget(id)
        ops += BindOp.ReleaseHubBinding(id)
    }
    val live =
        LiveLinks(
            summaries = summaries,
            satellites = perConnectionSlotInfo,
            btConnectedIds = btConnectedIds,
            moonlightLiveIds = moonlightLiveIds,
            moonlightPadNumbers = moonlightPadNumbers,
        )
    for (id in present) {
        val canReport = windowOpen || isSyntheticId(id)
        ops += if (canReport) bindOpFor(id, bindings[id.toString()], live) else BindOp.Unbind(id)
    }
    return ops
}

// What is live right now, as reconcileSlots was handed it: the composer's summaries plus each
// manager's own re-checkable state.
private class LiveLinks(
    val summaries: List<ConnectionSummary>,
    val satellites: Map<String, SatelliteSlotSnapshot>,
    val btConnectedIds: Set<String>,
    val moonlightLiveIds: Set<String>,
    val moonlightPadNumbers: Map<String, Int>,
)

// The one op a present device gets: a bind when its connection streams and the manager behind it
// confirms the slot, an unbind otherwise.
private fun bindOpFor(
    id: Int,
    cid: String?,
    live: LiveLinks,
): BindOp {
    val summary = cid?.let { lookup -> live.summaries.firstOrNull { it.id == lookup } }
    val linkStreams = summary?.live == LinkState.Connected || summary?.live == LinkState.Unstable
    if (cid == null || summary == null || !linkStreams) return BindOp.Unbind(id)
    val slotId = id.toString()
    return when (summary.kind) {
        ConnectionKind.SATELLITE -> satelliteBindOp(id, cid, live.satellites[cid]?.let { it to it.slots[slotId] })
        // The summary's Connected is a composer-snapshot read; re-check the registry's live
        // connected state (as the satellite branch re-checks handle/registered) before binding.
        ConnectionKind.BLUETOOTH -> if (cid in live.btConnectedIds) BindOp.BindBluetooth(id, cid) else BindOp.Unbind(id)
        // Same live re-check discipline as the Bluetooth branch: the summary's Connected is
        // a composer-snapshot read, so re-check the manager's live session before binding.
        // The pad number comes with it: one session carries four controllers, and a report
        // that cannot name which one belongs to nobody.
        ConnectionKind.MOONLIGHT -> {
            val pad = live.moonlightPadNumbers[slotId]
            if (cid in live.moonlightLiveIds && pad != null) BindOp.BindMoonlight(id, cid, pad) else BindOp.Unbind(id)
        }
    }
}

// A satellite bind needs a session with a live handle and a slot the satellite has registered.
private fun satelliteBindOp(
    id: Int,
    connectionId: String,
    session: Pair<SatelliteSlotSnapshot, SatelliteConnection.SlotBinding?>?,
): BindOp {
    val (sat, info) = session ?: return BindOp.Unbind(id)
    if (sat.handle < 0 || info == null || !info.registered) return BindOp.Unbind(id)
    return BindOp.BindSatellite(id, connectionId, sat.handle, info.controllerIndex)
}

// The ops reconcileSlots wants applied, paired with the bind-per-device map after applying them, so
// the next pass can tell what is already live on the native side.
data class DedupedBindOps(
    val ops: List<BindOp>,
    val applied: Map<Int, BindOp>,
)

// Drops a satellite/bluetooth bind byte-identical to the one already applied for that device, since
// re-applying it costs a destructive syncSlotBaseline (held inputs flicker to neutral). A changed
// bind (new handle/controller index/connection) still goes through, and unbinds are always kept --
// the native side sends a slot's neutral once, when it lets go, and ignores an unbind after that.
fun dedupeBindOps(
    ops: List<BindOp>,
    lastApplied: Map<Int, BindOp>,
): DedupedBindOps {
    val applied = lastApplied.toMutableMap()
    val out = mutableListOf<BindOp>()
    for (op in ops) {
        when (op) {
            is BindOp.BindSatellite, is BindOp.BindBluetooth, is BindOp.BindMoonlight -> applyBind(op, applied, out)
            is BindOp.Unbind, is BindOp.Forget -> applyUnbind(op, applied, out)
            is BindOp.ReleaseHubBinding -> out += op
        }
    }
    return DedupedBindOps(out, applied)
}

private fun applyBind(
    op: BindOp,
    applied: MutableMap<Int, BindOp>,
    out: MutableList<BindOp>,
) {
    val alreadyApplied = applied[op.deviceId] == op
    if (alreadyApplied) return
    applied[op.deviceId] = op
    out += op
}

private fun applyUnbind(
    op: BindOp,
    applied: MutableMap<Int, BindOp>,
    out: MutableList<BindOp>,
) {
    applied.remove(op.deviceId)
    out += op
}

// Process-scoped (not activity-scoped) so bindings survive MainActivity → GamepadOverlayActivity hand-off.
@Singleton
class PhysicalSlotBindingObserver
    @Inject
    constructor(
        private val registry: PhysicalGamepadRegistry,
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val bt: BluetoothGamepadRegistry,
        private val moonlight: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager,
        private val frameworkLights: FrameworkLightGateway,
        private val native: PhysicalInputNative,
        private val presence: PresenceSource,
        private val scope: CoroutineScope,
    ) : DefaultLifecycleObserver {
        private data class BindingState(
            val devices: Map<Int, PhysicalGamepadRegistry.Device>,
            val bindings: Map<String, String>,
            val summaries: List<ConnectionSummary>,
            val windowOpen: Boolean,
        )

        private var job: Job? = null

        // A push runs on the app scope's threads while a stop runs on the main thread, and a push
        // has no suspension point for a cancel to land on. Both hold [lock]: a push under way
        // finishes before the teardown, and one that reaches the lock after it finds [stopped].
        private val lock = Any()
        private var stopped = false
        private var lastBoundDeviceIds: Set<Int> = emptySet()
        private var lastAppliedBinds: Map<Int, BindOp> = emptyMap()

        override fun onStart(owner: LifecycleOwner) {
            if (job != null) return
            synchronized(lock) { stopped = false }
            job = stream().onEach(::push).launchIn(scope)
        }

        override fun onStop(owner: LifecycleOwner) {
            synchronized(lock) {
                stopped = true
                native.clearAllPhysicalSlots()
                // A framework light bar the app opened is given back here too: physical-slot
                // streaming ends when streaming stops, so a bar left mid-color would
                // otherwise hold the last game color with nothing driving it.
                frameworkLights.releaseAll()
                lastBoundDeviceIds = emptySet()
                lastAppliedBinds = emptyMap()
            }
            job?.cancel()
            job = null
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun stream(): Flow<BindingState> = satellite.connections.flatMapLatest(::bindingStateForConnections)

        // Outer Map only re-emits on session add/remove; slotsTrigger re-pushes when a session's slot flips `registered`.
        private fun bindingStateForConnections(conns: Map<String, SatelliteConnection>): Flow<BindingState> {
            val slotFlows = conns.values.map { it.slots }
            val slotsTrigger: Flow<Unit> =
                if (slotFlows.isEmpty()) flowOf(Unit) else combine(slotFlows) { }
            return combine(
                registry.devices,
                hub.bindings,
                hub.connections,
                presence.state,
                slotsTrigger,
            ) { devs, bindings, summaries, where, _ ->
                BindingState(devs, bindings, summaries, windowOpen = where == DishPresence.ON_SCREEN)
            }
        }

        // Read each live source once into a flat snapshot so reconcileSlots is pure; the resolved
        // ops are then executed against the native/hub side effects exactly as before.
        private fun satelliteSlotSnapshots(connIds: Set<String>): Map<String, SatelliteSlotSnapshot> =
            connIds
                .mapNotNull { cid ->
                    satellite.get(cid)?.let { conn -> cid to SatelliteSlotSnapshot(conn.handle, conn.slots.value) }
                }.toMap()

        private fun moonlightLiveIds(connIds: Set<String>): MutableSet<String> = connIds.filterTo(mutableSetOf()) { isMoonlightLive(it) }

        private fun isMoonlightLive(connId: String): Boolean = moonlight.get(connId)?.state?.value == MoonlightSessionState.Live

        private fun moonlightPadNumbers(liveIds: Set<String>): Map<String, Int> =
            liveIds
                .flatMap { cid ->
                    moonlight
                        .get(cid)
                        ?.pads
                        ?.value
                        .orEmpty()
                        .values
                }.associate { it.slotId to it.number }

        private fun push(state: BindingState) {
            synchronized(lock) {
                if (stopped) return
                val ops = reconcile(state)
                // A satellite re-bind re-runs syncSlotBaseline, which flickers every held input to
                // neutral, and push() fires on every upstream re-emit: see BindOpDedupeTest.
                val deduped = dedupeBindOps(ops, lastAppliedBinds)
                for (op in deduped.ops) execute(op)
                lastAppliedBinds = deduped.applied
                lastBoundDeviceIds = state.devices.keys
            }
        }

        private fun reconcile(state: BindingState): List<BindOp> {
            val referencedConnIds = state.bindings.values.toSet()
            val liveIds = moonlightLiveIds(referencedConnIds)
            return reconcileSlots(
                present = state.devices.keys,
                lastBound = lastBoundDeviceIds,
                bindings = state.bindings,
                summaries = state.summaries,
                perConnectionSlotInfo = satelliteSlotSnapshots(referencedConnIds),
                btConnectedIds = referencedConnIds.filterTo(mutableSetOf()) { bt.isConnected(it) },
                moonlightLiveIds = liveIds,
                moonlightPadNumbers = moonlightPadNumbers(liveIds),
                windowOpen = state.windowOpen,
            )
        }

        private fun execute(op: BindOp) {
            when (op) {
                is BindOp.Unbind -> native.unbindPhysicalSlot(op.deviceId)
                is BindOp.Forget -> native.forgetPhysicalDevice(op.deviceId)
                is BindOp.ReleaseHubBinding -> hub.unbind(op.deviceId.toString())
                is BindOp.BindSatellite ->
                    native.bindPhysicalSlotSatellite(op.deviceId, op.handle, op.controllerIndex)
                is BindOp.BindBluetooth -> native.bindPhysicalSlotBluetooth(op.deviceId, op.connectionId)
                is BindOp.BindMoonlight ->
                    native.bindPhysicalSlotMoonlight(op.deviceId, op.connectionId, op.controllerNumber)
            }
            frameworkLights.follow(op)
        }
    }

// A pad's framework light bar follows its slot: dark while the slot is not streaming (unbound, host
// gone, or the device departed), and once bound, keyed to the host binding it is bound under. Each
// is a no-op for a pad the gateway never lit.
internal fun FrameworkLightGateway.follow(op: BindOp) {
    when (op) {
        is BindOp.BindSatellite -> boundTo(op.deviceId, LightSource(op.connectionId, op.controllerIndex))
        is BindOp.BindBluetooth -> boundTo(op.deviceId, LightSource(op.connectionId, BLUETOOTH_PAD))
        is BindOp.BindMoonlight -> boundTo(op.deviceId, LightSource(op.connectionId, op.controllerNumber))
        is BindOp.Unbind -> release(op.deviceId)
        is BindOp.Forget -> forget(op.deviceId)
        is BindOp.ReleaseHubBinding -> Unit
    }
}

// A Bluetooth connection carries one pad, and its host sends no light bar color.
private const val BLUETOOTH_PAD = 0
