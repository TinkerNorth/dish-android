// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.bluetoothConnectionIdFor
import com.tinkernorth.dish.source.sensor.PhoneMotionAvailability
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val EVENT_BUFFER = 4

// Stage 3 Bluetooth host (design 5H). The phone advertises itself as a gamepad
// to a PC, so this wizard owns a BluetoothGamepadRegistry session rather than a
// claim: it commits the controller type the PC will see (locked per host, since
// re-pairing is the only way to change it), drives the system discoverable +
// passkey prompts from the Activity, and proceeds once the registry reports the
// host link connected. The connectionId handed forward is the registry's stable
// id (bluetoothConnectionIdFor(mac) == "bt:<mac>"), which is also the coordinator's summary id, so
// the configure screen resolves the same host. The input slotId rides in from
// the prior step's extras unchanged.
@HiltViewModel
class SetupBluetoothHostViewModel
    @Inject
    constructor(
        private val registry: BluetoothGamepadRegistry,
        private val permission: BluetoothPermissionStateObserver,
        private val adapterState: BluetoothAdapterStateObserver,
        private val store: ConnectionStore,
        private val hub: ConnectionCoordinator,
        private val capabilityComposer: CapabilityComposer,
        motion: PhoneMotionAvailability,
    ) : ViewModel() {
        // PICK_PC lists known hosts + a "pair new" row; PERMISSION gates on the
        // runtime BLUETOOTH grants; PICK_TYPE locks a type for a brand-new host;
        // ADVERTISING waits out the discoverable + bond handshake.
        enum class Stage { PICK_PC, PERMISSION, PICK_TYPE, ADVERTISING }

        data class HostRow(
            val id: String,
            val name: String,
            val mac: String,
            val profile: GamepadProfile,
        )

        data class State(
            val stage: Stage = Stage.PICK_PC,
            val hosts: List<HostRow> = emptyList(),
            val permissionMissing: Boolean = false,
            val hasGyro: Boolean = false,
            // Set once advertising starts so the screen can name the committed type.
            val advertisingProfile: GamepadProfile? = null,
            val discoverable: Boolean = false,
            val errorMessage: String? = null,
            val advertisingStopped: Boolean = false,
        )

        sealed interface Event {
            // Asks the Activity to fire the system discoverable prompt; the reply
            // routes back through onDiscoverableResult.
            data object RequestDiscoverable : Event

            // Prompts the Activity to ask the user to enable Bluetooth when the adapter is off.
            data object RequestEnableBluetooth : Event

            // The host bonded; the input is already bound, so the wizard finishes to
            // the dashboard. Carries what the success toast needs.
            data class Done(
                val hostName: String,
                val profile: GamepadProfile,
                val bound: Boolean,
            ) : Event

            data class Error(
                val message: String? = null,
                @param:StringRes val messageRes: Int? = null,
            ) : Event
        }

        private val _state = MutableStateFlow(State(hasGyro = motion.hasGyro))
        val state: StateFlow<State> = _state.asStateFlow()

        private val _events = MutableSharedFlow<Event>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<Event> = _events.asSharedFlow()

        // The connId currently driving the registry session (transient until the
        // host bonds, then the registry rewrites it to "bt:<mac>").
        private var activeConnId: String? = null
        private var seenActiveInRegistry = false
        private var pendingNewProfile: GamepadProfile? = null
        private var lastSelectedHost: HostRow? = null
        private var slotId: String = ""
        private var proceeded = false

        // Hosts already on the link when our session starts, so the proceed below
        // fires for the host WE just brought up, not one that was already bonded.
        private var baselineLiveKeys: Set<String> = emptySet()

        init {
            permission.refresh()
            adapterState.refresh()
            combine(
                store.rememberedBtFlow,
                permission.state,
            ) { remembered, perm -> remembered to perm }
                .onEach { (remembered, perm) ->
                    _state.update { current ->
                        current.copy(
                            hosts = remembered.map { it.toRow() },
                            permissionMissing = perm.anyMissing,
                        )
                    }
                }.launchIn(viewModelScope)

            // A registry slot reaching connected for our active session means the PC
            // finished the bond; bind the input and finish.
            registry.states.onEach { onRegistryStates(it) }.launchIn(viewModelScope)
            registry.errors.onEach(::onRegistryError).launchIn(viewModelScope)
        }

        private suspend fun onRegistryError(message: String) {
            if (proceeded || activeConnId == null) return
            stopActive()
            _state.update {
                it.copy(
                    discoverable = false,
                    errorMessage = message,
                    advertisingStopped = true,
                )
            }
            _events.emit(Event.Error(message))
        }

        fun bindArgs(slotId: String) {
            this.slotId = slotId
        }

        // Capability table for a candidate type over THIS Bluetooth host. The BT transport
        // carries only the gamepad, so motion/touchpad/rumble resolve off regardless of type.
        fun capabilityForType(candidateType: Int): SlotCapabilities =
            capabilityComposer.capabilityForCandidate(
                slotId = slotId,
                candidateType = candidateType,
                candidateHostKind = ConnectionKind.BLUETOOTH,
                candidateHostId = null,
            )

        fun inputUnknown(): Boolean = !capabilityComposer.inputFunctionsFor(slotId, direct = null).known

        // Refresh the grant snapshot on every foreground; the OS never broadcasts
        // a revoke, and a grant landed in the Activity launcher needs reflecting.
        fun refresh() {
            permission.refresh()
            adapterState.refresh()
        }

        // Tapping a known host: its type is already locked, so skip the picker and
        // connect straight away without forcing discoverability.
        fun onHostSelected(row: HostRow) {
            if (_state.value.permissionMissing) {
                _state.update { it.copy(stage = Stage.PERMISSION) }
                return
            }
            adapterState.refresh()
            val adapter = adapterState.state.value
            if (adapter != BluetoothAdapterState.ON) {
                emitAdapterBlocked(adapter)
                return
            }
            lastSelectedHost = row
            prepareAdvertising(row.profile, discoverable = true)
            startRegistry(
                connId = bluetoothConnectionIdFor(row.mac),
                profile = row.profile,
                autoConnectMac = row.mac,
            )
        }

        // "Pair a new device": go to the permission gate first if needed, else to
        // the type picker (the type chosen there is locked to the new host).
        fun onPairNewDevice() {
            lastSelectedHost = null
            _state.update {
                it.copy(stage = if (it.permissionMissing) Stage.PERMISSION else Stage.PICK_TYPE)
            }
        }

        // The Activity's permission launcher returned; reflect the grant and, if
        // satisfied, advance to the type picker the user was heading for.
        fun onPermissionResult() {
            permission.refresh()
            if (!_state.value.permissionMissing && _state.value.stage == Stage.PERMISSION) {
                _state.update { it.copy(stage = Stage.PICK_TYPE) }
            }
        }

        // Do not start HID advertising before system discoverability is granted so cancelled
        // prompts never leave a transient bt-pending session spinning in the registry.
        fun onTypeChosen(profile: GamepadProfile) {
            adapterState.refresh()
            val adapter = adapterState.state.value
            if (adapter != BluetoothAdapterState.ON) {
                emitAdapterBlocked(adapter)
                return
            }
            stopActive()
            lastSelectedHost = null
            pendingNewProfile = profile
            prepareAdvertising(profile, discoverable = false)
            viewModelScope.launch { _events.emit(Event.RequestDiscoverable) }
        }

        fun retryAdvertising() {
            val host = lastSelectedHost
            if (host != null) {
                onHostSelected(host)
                return
            }
            val profile = pendingNewProfile ?: _state.value.advertisingProfile ?: return
            onTypeChosen(profile)
        }

        private fun emitAdapterBlocked(adapter: BluetoothAdapterState) {
            if (adapter == BluetoothAdapterState.OFF) {
                viewModelScope.launch { _events.emit(Event.RequestEnableBluetooth) }
            } else {
                viewModelScope.launch { _events.emit(Event.Error(messageRes = R.string.setup_bth_error_unsupported)) }
            }
        }

        private fun prepareAdvertising(
            profile: GamepadProfile,
            discoverable: Boolean,
        ) {
            proceeded = false
            baselineLiveKeys =
                registry.states.value
                    .filterValues { it.connected || it.registered }
                    .keys
            _state.update {
                it.copy(
                    stage = Stage.ADVERTISING,
                    advertisingProfile = profile,
                    discoverable = discoverable,
                    errorMessage = null,
                    advertisingStopped = false,
                )
            }
        }

        private fun startRegistry(
            connId: String,
            profile: GamepadProfile,
            autoConnectMac: String?,
        ) {
            activeConnId = connId
            seenActiveInRegistry = false
            registry.start(connId, profile, autoConnectMac)
        }

        // The Activity reports the system discoverable prompt's outcome. Start HID advertising
        // once discoverability is granted so the PC can connect immediately.
        fun onDiscoverableResult(granted: Boolean) {
            _state.update {
                it.copy(
                    discoverable = granted,
                    errorMessage = null,
                    advertisingStopped = false,
                )
            }
            if (granted && activeConnId == null) {
                val profile = pendingNewProfile ?: _state.value.advertisingProfile ?: return
                pendingNewProfile = null
                startRegistry(pendingId(), profile, autoConnectMac = null)
            }
        }

        private fun onRegistryStates(states: Map<String, BluetoothGamepadRegistry.SlotState>) {
            if (proceeded) return
            val active = activeConnId ?: return
            val connectedEntry = findConnectedRegistryEntry(states, active)
            if (connectedEntry != null) {
                completeConnectedEntry(connectedEntry.key, connectedEntry.value)
            } else {
                handlePendingRegistryState(states[active])
            }
        }

        // The registry re-keys a fresh session from its transient id to "bt:<mac>" on bond, so
        // the match is our key or a newly connected one that was not live when we started.
        private fun findConnectedRegistryEntry(
            states: Map<String, BluetoothGamepadRegistry.SlotState>,
            active: String,
        ): Map.Entry<String, BluetoothGamepadRegistry.SlotState>? =
            states.entries.firstOrNull { it.key == active && it.value.connected }
                ?: states.entries.firstOrNull { it.value.connected && it.key !in baselineLiveKeys }

        private fun completeConnectedEntry(
            connId: String,
            slot: BluetoothGamepadRegistry.SlotState,
        ) {
            val profile = _state.value.advertisingProfile ?: return
            proceeded = true
            activeConnId = connId
            val bound = hub.bind(slotId, connId, typeFor(profile))
            emitDone(slot.connectedName ?: connId, profile, bound)
        }

        private fun handlePendingRegistryState(slot: BluetoothGamepadRegistry.SlotState?) {
            val isInFlight = slot != null && (slot.acquiring || slot.registered || slot.autoReconnecting)
            if (isInFlight) {
                seenActiveInRegistry = true
                return
            }
            val droppedToIdle = slot != null && !slot.connected
            val disappearedAfterStart = seenActiveInRegistry && slot == null
            if (droppedToIdle || disappearedAfterStart) {
                stopActive()
                _state.update { it.copy(discoverable = false, advertisingStopped = true) }
            }
        }

        // True for "back was handled in-flow"; the Activity finishes only when
        // false. Leaving ADVERTISING tears the session down so it doesn't keep
        // advertising behind the user's back.
        fun back(): Boolean =
            when (_state.value.stage) {
                Stage.ADVERTISING -> {
                    val cameFromRememberedHost = lastSelectedHost != null
                    pendingNewProfile = null
                    lastSelectedHost = null
                    stopActive()
                    _state.update {
                        it.copy(
                            stage = if (cameFromRememberedHost) Stage.PICK_PC else Stage.PICK_TYPE,
                            advertisingProfile = null,
                            discoverable = false,
                            errorMessage = null,
                            advertisingStopped = false,
                        )
                    }
                    true
                }
                Stage.PICK_TYPE -> {
                    _state.update {
                        it.copy(stage = if (it.permissionMissing) Stage.PERMISSION else Stage.PICK_PC)
                    }
                    true
                }
                Stage.PERMISSION -> {
                    _state.update { it.copy(stage = Stage.PICK_PC) }
                    true
                }
                Stage.PICK_PC -> false
            }

        private fun stopActive() {
            activeConnId?.let { registry.stop(it) }
            activeConnId = null
            seenActiveInRegistry = false
        }

        // A finished wizard leaves the live session to the dashboard; an abandoned one takes it down.
        override fun onCleared() {
            if (!proceeded) stopActive()
        }

        private fun emitDone(
            hostName: String,
            profile: GamepadProfile,
            bound: Boolean,
        ) {
            viewModelScope.launch { _events.emit(Event.Done(hostName, profile, bound)) }
        }

        private fun typeFor(profile: GamepadProfile): Int =
            if (profile == GamepadProfile.PLAYSTATION) CONTROLLER_TYPE_PLAYSTATION else CONTROLLER_TYPE_XBOX

        private fun RememberedBt.toRow(): HostRow =
            HostRow(
                id = id,
                name = name,
                mac = mac,
                profile = profileOf(profileName),
            )

        private fun pendingId(): String = "bt-pending-${System.currentTimeMillis()}"

        private fun profileOf(profileName: String): GamepadProfile =
            GamepadProfile.entries
                .firstOrNull { it.profileName == profileName || it.name == profileName }
                ?: GamepadProfile.XBOX
    }
