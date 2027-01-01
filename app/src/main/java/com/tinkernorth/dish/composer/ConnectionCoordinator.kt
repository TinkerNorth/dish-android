// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.ConnectIntent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SlotBindingStore
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class ConnectionKind { SATELLITE, BLUETOOTH, MOONLIGHT }

enum class LinkState { Found, Stale, Saved, Ready, Connecting, Connected, Unstable }

data class ConnectionSummary(
    val id: String,
    val kind: ConnectionKind,
    val label: String,
    val detail: String,
    val live: LinkState,
    val boundSlotIds: List<String>,
    val btProfile: String? = null,
    val satelliteControllerTypes: Map<String, Int> = emptyMap(),
    // The person closed this link (Stop, or Disconnect): nothing reconnects it until it is asked for
    // again (a satellite by the person, a Bluetooth host by its next start), so no pad bound to it is
    // waiting for it.
    val closedByThePerson: Boolean = false,
    private val unregisteredSlotIds: Set<String> = emptySet(),
    // True when this device holds pairing credentials (or received an explicit PC refusal keeping
    // the row in Paired for repair). False for an unpaired / backup-restored remembered PC that
    // belongs in Found on network until paired.
    val holdsPairing: Boolean = true,
) {
    val registeredSlotIds: List<String> = if (unregisteredSlotIds.isEmpty()) boundSlotIds else boundSlotIds - unregisteredSlotIds
}

@Singleton
class SlotBindingStores
    @Inject
    constructor(
        val bindings: SlotBindingStore,
        val types: ControllerTypeStore,
        val lightBar: LightBarEnabledStore,
    )

@Singleton
class ConnectionCoordinator
    @Inject
    constructor(
        private val satellite: SatelliteConnectionManager,
        private val bt: BluetoothGamepadRegistry,
        private val moonlight: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager,
        private val store: ConnectionStore,
        private val slotStores: SlotBindingStores,
        private val hostFacts: SatelliteHostFacts,
        private val composer: ConnectionsComposer,
        private val gamepadRegistry: PhysicalGamepadRegistry,
        private val appArtRepository: AppArtRepository?,
    ) : BindingOrchestratorPort {
        internal constructor(
            satellite: SatelliteConnectionManager,
            bt: BluetoothGamepadRegistry,
            moonlight: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager,
            store: ConnectionStore,
            bindingStore: SlotBindingStore,
            typeStore: ControllerTypeStore,
            hostFacts: SatelliteHostFacts,
            composer: ConnectionsComposer,
            gamepadRegistry: PhysicalGamepadRegistry,
        ) : this(
            satellite = satellite,
            bt = bt,
            moonlight = moonlight,
            store = store,
            slotStores = SlotBindingStores(bindingStore, typeStore, LightBarEnabledStore(null)),
            hostFacts = hostFacts,
            composer = composer,
            gamepadRegistry = gamepadRegistry,
            appArtRepository = null,
        )

        private val bindingStore: SlotBindingStore get() = slotStores.bindings
        private val typeStore: ControllerTypeStore get() = slotStores.types
        private val lightBarStore: LightBarEnabledStore get() = slotStores.lightBar

        override val bindings: StateFlow<Map<String, String>> = bindingStore.state
        override val satTypes: StateFlow<Map<Pair<String, String>, Int>> = typeStore.state

        // The live Moonlight sessions by host id; each one's pads are what its host was told about.
        val moonlightSessions: StateFlow<Map<String, MoonlightConnection>> get() = moonlight.connections

        val connections: StateFlow<List<ConnectionSummary>> = composer.state

        fun summary(id: String): ConnectionSummary? {
            val list = connections.value
            for (i in list.indices) {
                val item = list[i]
                if (item.id == id) return item
            }
            return null
        }

        // A bindable slot is a logical slot (non-numeric ids like the on-screen
        // controller) or a device the registry currently knows. Binding an id
        // the registry already dropped (e.g. a framework id superseded by a
        // USB-direct synthetic) would register a zombie pad that streams
        // nothing yet occupies a satellite slot.
        private fun slotExists(slotId: String): Boolean {
            val deviceId = slotId.toIntOrNull() ?: return true
            return gamepadRegistry.devices.value.containsKey(deviceId)
        }

        /**
         * Record the intent to bind [slotId] to [connectionId] with its FINAL type.
         * SlotTopologyController converges every satellite connection to the stores, so
         * this writes intent only. The type is written BEFORE the binding: the topology
         * composer must never observe a binding without its type (a transient default
         * would churn the wire). Returns false for a slot the registry no longer knows.
         */
        override fun bind(
            slotId: String,
            connectionId: String,
            controllerType: Int,
        ): Boolean {
            if (!slotExists(slotId)) return false
            // A binding cannot be allowed to outlive its destination; rememberInterest
            // carries the reasoning.
            if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) moonlight.rememberInterest(connectionId)
            val priorConnId = bindingStore.connectionFor(slotId)
            rememberBinding(slotId, priorConnId, connectionId, controllerType)

            // Android HID Device profile allows only one active host; release prior slot first.
            val isBt = store.rememberedBt().any { it.id == connectionId }
            if (isBt) {
                val priorSlot =
                    bindingStore.slotsFor(connectionId).firstOrNull { it != slotId }
                if (priorSlot != null) bindingStore.unbind(priorSlot)
            } else {
                typeStore.setType(connectionId, slotId, controllerType)
            }

            bindingStore.bind(slotId, connectionId)

            if (priorConnId != null && priorConnId != connectionId) {
                typeStore.clear(priorConnId, slotId)
            }
            return true
        }

        override fun unbind(slotId: String) {
            val connId = bindingStore.connectionFor(slotId) ?: return
            // A departed pad has no descriptor here (the registry dropped it before the observer
            // released the slot), so only the user's unbind reaches the memory.
            if (connId.startsWith(MoonlightHost.ID_PREFIX)) descriptorOf(slotId)?.let(moonlight::forgetBinding)
            bindingStore.unbind(slotId)
            typeStore.clear(connId, slotId)
        }

        fun forgetConnection(connectionId: String) {
            bindingStore.slotsFor(connectionId).toList().forEach(::unbind)
            typeStore.clearConnection(connectionId)
            hostFacts.features.clearConnection(connectionId)
            hostFacts.runtime.clearConnection(connectionId)
            appArtRepository?.evictHost(connectionId)
            when {
                connectionId.startsWith(MoonlightHost.ID_PREFIX) ->
                    moonlight.forget(connectionId)
                isBluetoothSessionId(connectionId) || store.rememberedBt().any { it.id == connectionId } -> {
                    bt.stop(connectionId)
                    bt.clearStale(connectionId)
                    store.forgetBt(connectionId)
                }
                else -> satellite.forget(connectionId)
            }
        }

        fun retargetConnectionBindings(
            fromConnectionId: String,
            toConnectionId: String,
        ) {
            if (fromConnectionId == toConnectionId) return
            val slots = bindingStore.slotsFor(fromConnectionId).toList()
            for (slotId in slots) {
                val type = typeStore.typeFor(fromConnectionId, slotId)
                if (type != null) typeStore.setType(toConnectionId, slotId, type)
                bindingStore.bind(slotId, toConnectionId)
                if (type != null) typeStore.clear(fromConnectionId, slotId)
            }
        }

        // The binding re-keys in ONE store emission, so the topology diff reads it as a
        // same-type remove+add pair and renames the connection slot in place (index kept,
        // no server-side unplug/replug).
        fun migrateSlotBinding(
            fromSlotId: String,
            toSlotId: String,
        ) {
            if (fromSlotId == toSlotId) return
            lightBarStore.migrate(fromSlotId, toSlotId)
            val connId = bindingStore.connectionFor(fromSlotId) ?: return
            val type = typeStore.typeFor(connId, fromSlotId)
            if (type != null) typeStore.setType(connId, toSlotId, type)
            bindingStore.migrate(fromSlotId, toSlotId)
            if (type != null) typeStore.clear(connId, fromSlotId)
        }

        /**
         * USB-direct claim replaced a framework device with [syntheticSlotId].
         * The user's type choice travels with it: a bound twin migrates whole
         * (binding + type), an unbound claim adopts the type remembered for the
         * twin, Xbox only when there has never been a choice to preserve.
         */
        fun bindClaimedSynthetic(
            twinSlotId: String?,
            syntheticSlotId: String,
        ) {
            if (twinSlotId != null) {
                lightBarStore.migrate(twinSlotId, syntheticSlotId)
                if (bindingStore.connectionFor(twinSlotId) != null) {
                    migrateSlotBinding(twinSlotId, syntheticSlotId)
                    return
                }
            }
            val target =
                connections.value.singleOrNull {
                    it.kind == ConnectionKind.SATELLITE && it.live == LinkState.Connected
                }
            if (target != null) {
                val rememberedType =
                    twinSlotId?.let { typeStore.typeFor(target.id, it) } ?: CONTROLLER_TYPE_XBOX
                bind(syntheticSlotId, target.id, rememberedType)
            }
        }

        fun setSatelliteControllerType(
            connectionId: String,
            slotId: String,
            type: Int,
        ) {
            if (typeStore.typeFor(connectionId, slotId) == type) return
            typeStore.setType(connectionId, slotId, type)
            rememberBinding(slotId, connectionId, connectionId, type)
        }

        // Written before the binding store emits and dropped before an unbind emits: a restore
        // derived from the emission (MoonlightBindingRestoreController) must not race the change.
        private fun rememberBinding(
            slotId: String,
            priorConnId: String?,
            connectionId: String,
            controllerType: Int,
        ) {
            val descriptor = descriptorOf(slotId) ?: return
            when {
                connectionId.startsWith(MoonlightHost.ID_PREFIX) ->
                    moonlight.rememberBinding(descriptor, connectionId, controllerType)
                priorConnId?.startsWith(MoonlightHost.ID_PREFIX) == true -> moonlight.forgetBinding(descriptor)
            }
        }

        private fun descriptorOf(slotId: String): String? {
            val deviceId = slotId.toIntOrNull() ?: return null
            return gamepadRegistry.devices.value[deviceId]
                ?.descriptor
                ?.takeIf { it.isNotEmpty() }
        }

        fun boundConnection(slotId: String): ConnectionSummary? =
            bindingStore.connectionFor(slotId)?.let { id ->
                connections.value.firstOrNull { it.id == id }
            }

        // A person's Reconnect, for the host they asked about: their own connect for a satellite, which
        // lifts the hold Stop or Disconnect put on it, and a new session for a Bluetooth host. Every
        // other host reconnects as Dish does by itself.
        override fun reconnectForThePerson(connectionId: String?) {
            store.remembered().firstOrNull { it.id == connectionId }?.let { asked ->
                satellite.connect(asked.toDiscovered(), ConnectIntent.USER_INITIATED)
            }
            store.rememberedBt().firstOrNull { it.id == connectionId }?.let { asked -> bt.tryAutoReconnect(asked.id) }
            autoReconnectAll()
        }

        fun autoReconnectAll() {
            for (remembered in store.remembered()) {
                if (store.satelliteSharedKey(remembered.id).isNullOrEmpty()) continue
                val existing = satellite.get(remembered.id)
                if (existing?.state?.value != SatelliteSessionState.Live) {
                    satellite.connect(remembered.toDiscovered(), ConnectIntent.AUTO_RECONNECT)
                }
            }
            val btHosts = store.rememberedBt()
            // `autoReconnecting` guards an in-flight acquire from being torn down and restarted.
            if (btHosts.none {
                    val s = bt.state(it.id)
                    s.connected || s.registered || s.autoReconnecting
                }
            ) {
                btHosts.firstOrNull()?.let { bt.tryAutoReconnect(it.id) }
            }
        }
    }
