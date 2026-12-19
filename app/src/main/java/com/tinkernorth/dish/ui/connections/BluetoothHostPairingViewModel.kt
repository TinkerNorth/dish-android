// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.source.bluetooth.BLUETOOTH_ID_PREFIX
import com.tinkernorth.dish.source.bluetooth.BLUETOOTH_PENDING_PREFIX
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.bluetoothConnectionIdFor
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** Steps inside [com.tinkernorth.dish.ui.screens.BluetoothHostSheet]. */
enum class BluetoothHostStep {
    PROFILE_PICKER,
    HOST_PAIRING,
}

/** Prerequisite gate status evaluated before showing Bluetooth host pairing controls. */
enum class BluetoothHostGate {
    UNSUPPORTED,
    ADAPTER_OFF,
    NEEDS_PERMISSION,
    READY,
}

/** Categorized pairing error resolved in Compose against 6-locale string resources. */
enum class BluetoothPairingErrorKind(
    @param:StringRes val messageRes: Int,
) {
    CONNECT_TIMED_OUT(R.string.bt_sheet_connect_timed_out),
    CONNECT_DROPPED(R.string.bt_sheet_connect_dropped),
    PAIRING_FAILED(R.string.bt_sheet_pairing_failed),
    DISCOVERABLE_DROPPED(R.string.bt_sheet_discoverable_dropped),
}

/** Structured pairing error displayed inline with retry support. */
@Immutable
data class BluetoothPairingError(
    val kind: BluetoothPairingErrorKind,
    val hostName: String = "",
)

/** Immutable UI snapshot rendered by [com.tinkernorth.dish.ui.screens.BluetoothHostSheet]. */
@Immutable
data class BluetoothHostSheetUi(
    val open: Boolean = false,
    val step: BluetoothHostStep = BluetoothHostStep.PROFILE_PICKER,
    val selectedProfile: GamepadProfile = GamepadProfile.XBOX,
    val gate: BluetoothHostGate = BluetoothHostGate.READY,
    val permissionPermanentlyDenied: Boolean = false,
    val hostDiscovery: HostDiscovery = HostDiscovery.InApp,
    val devices: List<BluetoothDeviceScanner.Device> = emptyList(),
    val scanning: Boolean = false,
    val discoverableUntilElapsedMs: Long? = null,
    val discoverabilityExpired: Boolean = false,
    val connectingHostName: String? = null,
    val errorMessage: String? = null,
    val pairingError: BluetoothPairingError? = null,
    val canRetryError: Boolean = false,
) {
    /**
     * Compatibility snapshot of remaining seconds derived from [discoverableUntilElapsedMs].
     * UI leaves should observe [discoverableUntilElapsedMs] with a local countdown timer so the
     * host list never recomposes at 1 Hz.
     */
    val discoverableRemainingSec: Int
        get() = remainingDiscoverableSeconds(discoverableUntilElapsedMs, SystemClock.elapsedRealtime())
}

/** One-shot Activity events emitted by [BluetoothHostPairingViewModel]. */
sealed interface BluetoothHostPairingEvent {
    /** Prompts the Android system discoverable consent sheet for [durationSec] seconds. */
    data class RequestDiscoverable(
        val durationSec: Int,
    ) : BluetoothHostPairingEvent

    /** Prompts the user to turn Bluetooth on. */
    data object RequestEnableBluetooth : BluetoothHostPairingEvent

    /** Launches runtime Android 12+ Bluetooth permissions. */
    data object RequestPermissions : BluetoothHostPairingEvent

    /** Navigates to Android App Settings when runtime permissions are permanently denied. */
    data object OpenAppSettings : BluetoothHostPairingEvent

    /** Opens system Bluetooth Settings for pairing on Android 9-11. */
    data object OpenBluetoothSettings : BluetoothHostPairingEvent
}

internal enum class BluetoothHostRecoveryAction {
    CANCEL_CONNECT,
    RETRY_CONNECTION,
}

/**
 * Callbacks dispatched from [com.tinkernorth.dish.ui.screens.BluetoothHostSheet] into
 * [BluetoothHostPairingViewModel].
 */
@Stable
internal interface BluetoothHostSheetActions {
    fun onSelectProfile(profile: GamepadProfile)

    fun onContinue()

    fun onBackStep()

    fun onDismiss()

    fun onGrantPermission()

    fun onTurnOnBluetooth()

    fun onOpenBluetoothSettings()

    fun onMakeDiscoverable()

    fun onSelectDevice(device: BluetoothDeviceScanner.Device)

    fun onRecovery(action: BluetoothHostRecoveryAction)
}

internal fun bluetoothHostSheetActions(viewModel: BluetoothHostPairingViewModel): BluetoothHostSheetActions =
    ViewModelBluetoothHostSheetActions(viewModel)

private class ViewModelBluetoothHostSheetActions(
    private val viewModel: BluetoothHostPairingViewModel,
) : BluetoothHostSheetActions {
    override fun onSelectProfile(profile: GamepadProfile) = viewModel.selectProfile(profile)

    override fun onContinue() = viewModel.continueToHostPairing()

    override fun onBackStep() = viewModel.backToProfileStep()

    override fun onDismiss() = viewModel.dismissSheet()

    override fun onGrantPermission() = viewModel.onGrantPermissionClicked()

    override fun onTurnOnBluetooth() = viewModel.onTurnOnBluetoothClicked()

    override fun onOpenBluetoothSettings() = viewModel.onOpenBluetoothSettingsClicked()

    override fun onMakeDiscoverable() = viewModel.onMakeDiscoverableClicked()

    override fun onSelectDevice(device: BluetoothDeviceScanner.Device) = viewModel.onDeviceClicked(device)

    override fun onRecovery(action: BluetoothHostRecoveryAction) =
        when (action) {
            BluetoothHostRecoveryAction.CANCEL_CONNECT -> viewModel.cancelActivePairing()
            BluetoothHostRecoveryAction.RETRY_CONNECTION -> viewModel.retryLastAttempt()
        }
}

/**
 * ViewModel-scoped state machine driving [com.tinkernorth.dish.ui.screens.BluetoothHostSheet] (D-84.1).
 * Keeps pairing state safe across configuration changes, defers `btRegistry.start` until Step 2
 * action, allows direct bonded-host connections without forcing discoverability, and stops any
 * transient HID registration on cancel, back, swipe-dismiss, or 120 s discoverability timeout.
 */
@HiltViewModel
class BluetoothHostPairingViewModel
    internal constructor(
        private val btRegistry: BluetoothGamepadRegistry,
        private val btScanner: BluetoothDeviceScanner,
        private val btAdapterState: BluetoothAdapterStateObserver,
        private val btPermissionState: BluetoothPermissionStateObserver,
        private val sdkInt: Int,
        private val nowMs: () -> Long,
        private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    ) : ViewModel() {
        @Inject
        constructor(
            btRegistry: BluetoothGamepadRegistry,
            btScanner: BluetoothDeviceScanner,
            btAdapterState: BluetoothAdapterStateObserver,
            btPermissionState: BluetoothPermissionStateObserver,
        ) : this(
            btRegistry = btRegistry,
            btScanner = btScanner,
            btAdapterState = btAdapterState,
            btPermissionState = btPermissionState,
            sdkInt = Build.VERSION.SDK_INT,
            nowMs = System::currentTimeMillis,
            elapsedMs = SystemClock::elapsedRealtime,
        )

        private enum class PairingAttemptMode {
            DIRECT_CONNECT,
            BOND_THEN_CONNECT,
            DISCOVERABLE,
        }

        private val _ui = MutableStateFlow(BluetoothHostSheetUi())
        val ui: StateFlow<BluetoothHostSheetUi> = _ui.asStateFlow()

        private val _events = MutableSharedFlow<BluetoothHostPairingEvent>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<BluetoothHostPairingEvent> = _events.asSharedFlow()

        private var activePairingConnId: String? = null
        private var activePairingMode: PairingAttemptMode? = null
        private var activePairingTargetMac: String? = null
        private var activePairingHostName: String? = null
        private var seenActiveInRegistry = false
        private var lastDroppedConnId: String? = null
        private var lastAttemptDevice: BluetoothDeviceScanner.Device? = null
        private var baselineConnectedKeys: Set<String> = emptySet()
        private var discoverabilityJob: Job? = null
        private var connectTimeoutJob: Job? = null
        private var scannerStarted = false

        init {
            combine(
                btAdapterState.state,
                btPermissionState.state,
                btScanner.state,
            ) { adapter, perm, scan ->
                Triple(adapter, perm, scan)
            }.onEach { (adapter, perm, scan) ->
                onEnvironmentOrScanChanged(adapter, perm, scan)
            }.launchIn(viewModelScope)

            btScanner.bondEvents
                .onEach { event -> onBondEvent(event) }
                .launchIn(viewModelScope)

            btRegistry.states
                .onEach { states -> onRegistryStates(states) }
                .launchIn(viewModelScope)

            btRegistry.errors
                .onEach { message -> onRegistryError(message) }
                .launchIn(viewModelScope)
        }

        internal fun openSheet() {
            if (sdkInt < Build.VERSION_CODES.P) return
            cleanupActiveSession(stopScanner = true)
            lastDroppedConnId = null
            lastAttemptDevice = null
            btAdapterState.refresh()
            btPermissionState.refresh()
            val adapter = btAdapterState.state.value
            val perm = btPermissionState.state.value
            _ui.value =
                BluetoothHostSheetUi(
                    open = true,
                    step = BluetoothHostStep.PROFILE_PICKER,
                    selectedProfile = GamepadProfile.XBOX,
                    gate = resolveGate(adapter, perm),
                    permissionPermanentlyDenied = false,
                    hostDiscovery = hostDiscoveryFor(sdkInt, perm),
                )
        }

        internal fun selectProfile(profile: GamepadProfile) {
            if (!_ui.value.open) return
            _ui.update { it.copy(selectedProfile = profile) }
        }

        internal fun continueToHostPairing() {
            if (!_ui.value.open) return
            btAdapterState.refresh()
            btPermissionState.refresh()
            val adapter = btAdapterState.state.value
            val perm = btPermissionState.state.value
            val gate = resolveGate(adapter, perm)
            val discovery = hostDiscoveryFor(sdkInt, perm)
            _ui.update {
                it.copy(
                    step = BluetoothHostStep.HOST_PAIRING,
                    gate = gate,
                    hostDiscovery = discovery,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                    discoverabilityExpired = false,
                )
            }
            syncScannerForStep2(gate, discovery)
        }

        internal fun backToProfileStep() {
            if (!_ui.value.open) return
            cleanupActiveSession(stopScanner = true)
            lastDroppedConnId = null
            lastAttemptDevice = null
            _ui.update {
                it.copy(
                    step = BluetoothHostStep.PROFILE_PICKER,
                    discoverableUntilElapsedMs = null,
                    discoverabilityExpired = false,
                    connectingHostName = null,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            }
        }

        internal fun dismissSheet() {
            if (!_ui.value.open && activePairingConnId == null && !scannerStarted) return
            cleanupActiveSession(stopScanner = true)
            lastDroppedConnId = null
            lastAttemptDevice = null
            _ui.value = BluetoothHostSheetUi()
        }

        internal fun refreshEnvironment(shouldShowPermissionRationale: Boolean) {
            btAdapterState.refresh()
            btPermissionState.refresh()
            val perm = btPermissionState.state.value
            val adapter = btAdapterState.state.value
            val gate = resolveGate(adapter, perm)
            val discovery = hostDiscoveryFor(sdkInt, perm)
            _ui.update { cur ->
                if (!cur.open) return@update cur
                val keepDenied =
                    if (!perm.anyMissing) false else cur.permissionPermanentlyDenied && !shouldShowPermissionRationale
                cur.copy(
                    gate = gate,
                    hostDiscovery = discovery,
                    permissionPermanentlyDenied = keepDenied,
                )
            }
            if (_ui.value.open && _ui.value.step == BluetoothHostStep.HOST_PAIRING) {
                syncScannerForStep2(gate, discovery)
            }
        }

        internal fun onPermissionResult(shouldShowRationale: Boolean) {
            btPermissionState.refresh()
            val perm = btPermissionState.state.value
            val adapter = btAdapterState.state.value
            val gate = resolveGate(adapter, perm)
            val discovery = hostDiscoveryFor(sdkInt, perm)
            val permanentlyDenied = perm.anyMissing && sdkInt >= Build.VERSION_CODES.S && !shouldShowRationale
            _ui.update { cur ->
                if (!cur.open) return@update cur
                cur.copy(
                    gate = gate,
                    hostDiscovery = discovery,
                    permissionPermanentlyDenied = permanentlyDenied,
                )
            }
            if (_ui.value.open && _ui.value.step == BluetoothHostStep.HOST_PAIRING) {
                syncScannerForStep2(gate, discovery)
            }
        }

        internal fun onGrantPermissionClicked() {
            if (_ui.value.permissionPermanentlyDenied) {
                viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.OpenAppSettings) }
            } else {
                viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.RequestPermissions) }
            }
        }

        internal fun onTurnOnBluetoothClicked() {
            viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.RequestEnableBluetooth) }
        }

        internal fun onOpenBluetoothSettingsClicked() {
            viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.OpenBluetoothSettings) }
        }

        internal fun onMakeDiscoverableClicked() {
            val state = _ui.value
            if (!state.open || state.gate != BluetoothHostGate.READY) return
            lastAttemptDevice = null
            lastDroppedConnId = null
            _ui.update {
                it.copy(
                    discoverabilityExpired = false,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            }
            viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.RequestDiscoverable(DISCOVERABLE_SECONDS)) }
        }

        internal fun onDiscoverableResult(
            granted: Boolean,
            durationSec: Int = DISCOVERABLE_SECONDS,
        ) {
            val state = _ui.value
            if (!state.open || state.step != BluetoothHostStep.HOST_PAIRING) return
            if (!granted) {
                discoverabilityJob?.cancel()
                discoverabilityJob = null
                _ui.update { it.copy(discoverableUntilElapsedMs = null) }
                return
            }
            cleanupActiveSession(stopScanner = false)
            snapshotConnectedBaseline()
            lastAttemptDevice = null
            lastDroppedConnId = null
            val seconds = if (durationSec > 0) durationSec else DISCOVERABLE_SECONDS
            val tempId = "$BLUETOOTH_PENDING_PREFIX${nowMs()}"
            activePairingConnId = tempId
            activePairingMode = PairingAttemptMode.DISCOVERABLE
            activePairingTargetMac = null
            activePairingHostName = null
            seenActiveInRegistry = false
            btRegistry.start(tempId, state.selectedProfile, autoConnectMac = null)
            startDiscoverabilityCountdown(tempId, seconds)
        }

        internal fun onDeviceClicked(device: BluetoothDeviceScanner.Device) {
            val state = _ui.value
            if (!state.open || state.gate != BluetoothHostGate.READY) return
            cleanupActiveSession(stopScanner = true)
            snapshotConnectedBaseline()
            lastDroppedConnId = null
            lastAttemptDevice = device
            if (device.bonded) {
                startBondedConnect(device, state.selectedProfile)
            } else {
                startUnbondedPairing(device, state.selectedProfile)
            }
        }

        internal fun cancelActivePairing() {
            val state = _ui.value
            if (!state.open) return
            cleanupActiveSession(stopScanner = false)
            lastDroppedConnId = null
            resumeScannerIfReady()
            _ui.update {
                it.copy(
                    discoverableUntilElapsedMs = null,
                    discoverabilityExpired = false,
                    connectingHostName = null,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            }
        }

        internal fun retryLastAttempt() {
            val state = _ui.value
            if (!state.open || state.gate != BluetoothHostGate.READY) return
            val priorDevice = lastAttemptDevice
            if (priorDevice != null) {
                onDeviceClicked(priorDevice)
            } else {
                onMakeDiscoverableClicked()
            }
        }

        override fun onCleared() {
            cleanupActiveSession(stopScanner = true)
        }

        private fun startBondedConnect(
            device: BluetoothDeviceScanner.Device,
            profile: GamepadProfile,
        ) {
            val connId = bluetoothConnectionIdFor(device.mac)
            val hostLabel = deviceLabel(device)
            activePairingConnId = connId
            activePairingMode = PairingAttemptMode.DIRECT_CONNECT
            activePairingTargetMac = device.mac
            activePairingHostName = hostLabel
            seenActiveInRegistry = false
            _ui.update {
                it.copy(
                    discoverableUntilElapsedMs = null,
                    discoverabilityExpired = false,
                    connectingHostName = hostLabel,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            }
            btRegistry.start(connId, profile, autoConnectMac = device.mac)
            startTimeout(
                connId = connId,
                timeoutMs = CONNECT_TIMEOUT_MS,
                error = BluetoothPairingError(BluetoothPairingErrorKind.CONNECT_TIMED_OUT, hostLabel),
            )
        }

        private fun startUnbondedPairing(
            device: BluetoothDeviceScanner.Device,
            profile: GamepadProfile,
        ) {
            val hostLabel = deviceLabel(device)
            if (btScanner.createBond(device.mac)) {
                val tempId = "$BLUETOOTH_PENDING_PREFIX${nowMs()}"
                activePairingConnId = tempId
                activePairingMode = PairingAttemptMode.BOND_THEN_CONNECT
                activePairingTargetMac = device.mac
                activePairingHostName = hostLabel
                seenActiveInRegistry = false
                _ui.update {
                    it.copy(
                        discoverableUntilElapsedMs = null,
                        discoverabilityExpired = false,
                        connectingHostName = hostLabel,
                        errorMessage = null,
                        pairingError = null,
                        canRetryError = false,
                    )
                }
                btRegistry.start(tempId, profile, autoConnectMac = null)
                startTimeout(
                    connId = tempId,
                    timeoutMs = BOND_TIMEOUT_MS,
                    error = BluetoothPairingError(BluetoothPairingErrorKind.PAIRING_FAILED, hostLabel),
                )
            } else {
                // Outbound bond could not start; fall back cleanly to discoverable advertising wait
                // without passing an unbonded MAC into HID connectToHost.
                resumeScannerIfReady()
                _ui.update {
                    it.copy(
                        discoverableUntilElapsedMs = null,
                        discoverabilityExpired = false,
                        connectingHostName = null,
                        errorMessage = null,
                        pairingError = null,
                        canRetryError = false,
                    )
                }
                viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.RequestDiscoverable(DISCOVERABLE_SECONDS)) }
            }
        }

        private fun onBondEvent(event: BluetoothDeviceScanner.BondEvent) {
            val current = _ui.value
            if (!current.open || activePairingMode != PairingAttemptMode.BOND_THEN_CONNECT) return
            val targetMac = activePairingTargetMac ?: return
            if (!event.mac.equals(targetMac, ignoreCase = true)) return
            val hostName = activePairingHostName ?: targetMac
            when (event) {
                is BluetoothDeviceScanner.BondEvent.Bonded -> {
                    val bondedDevice =
                        current.devices
                            .firstOrNull { it.mac.equals(targetMac, ignoreCase = true) }
                            ?.copy(bonded = true)
                            ?: BluetoothDeviceScanner.Device(mac = targetMac, name = hostName, bonded = true)
                    lastAttemptDevice = bondedDevice
                    cleanupActiveSession(stopScanner = false)
                    startBondedConnect(bondedDevice, current.selectedProfile)
                }
                is BluetoothDeviceScanner.BondEvent.Failed -> {
                    cleanupActiveSession(stopScanner = false)
                    resumeScannerIfReady()
                    _ui.update {
                        it.copy(
                            discoverableUntilElapsedMs = null,
                            connectingHostName = null,
                            errorMessage = null,
                            pairingError = BluetoothPairingError(BluetoothPairingErrorKind.PAIRING_FAILED, hostName),
                            canRetryError = true,
                        )
                    }
                }
            }
        }

        private fun onEnvironmentOrScanChanged(
            adapter: BluetoothAdapterState,
            perm: BluetoothPermissionState,
            scan: BluetoothDeviceScanner.State,
        ) {
            val current = _ui.value
            if (!current.open) return
            val gate = resolveGate(adapter, perm)
            val discovery = hostDiscoveryFor(sdkInt, perm)
            if (current.step == BluetoothHostStep.HOST_PAIRING && gate != BluetoothHostGate.READY) {
                cleanupActiveSession(stopScanner = true)
            } else if (current.step == BluetoothHostStep.HOST_PAIRING && !scannerStarted && current.connectingHostName == null) {
                syncScannerForStep2(gate, discovery)
            }
            _ui.update {
                it.copy(
                    gate = gate,
                    permissionPermanentlyDenied = if (!perm.anyMissing) false else it.permissionPermanentlyDenied,
                    hostDiscovery = discovery,
                    devices = scan.devices,
                    scanning = scan.scanning,
                    connectingHostName = if (gate != BluetoothHostGate.READY) null else it.connectingHostName,
                )
            }
        }

        private fun onRegistryStates(states: Map<String, BluetoothGamepadRegistry.SlotState>) {
            val current = _ui.value
            if (!current.open) return
            val activeId = activePairingConnId ?: return
            val matchedConnected =
                states[activeId]?.connected == true ||
                    states.entries.any { (id, slot) -> slot.connected && id !in baselineConnectedKeys }
            if (matchedConnected) {
                cancelActiveJobs()
                clearTracking()
                lastDroppedConnId = null
                lastAttemptDevice = null
                stopScannerIfStarted()
                _ui.value = BluetoothHostSheetUi()
                return
            }
            val slot = states[activeId]
            val isInFlight = slot != null && (slot.acquiring || slot.registered || slot.autoReconnecting)
            if (isInFlight) {
                seenActiveInRegistry = true
                return
            }
            val droppedToIdle = slot != null && !slot.connected
            val disappearedAfterStart = seenActiveInRegistry && slot == null
            if (droppedToIdle || disappearedAfterStart) {
                handleSessionDroppedUnexpectedly(activeId)
            }
        }

        private fun handleSessionDroppedUnexpectedly(droppedId: String) {
            val mode = activePairingMode
            val targetName = activePairingHostName ?: droppedId.removePrefix(BLUETOOTH_ID_PREFIX)
            cleanupActiveSession(stopScanner = false)
            lastDroppedConnId = droppedId
            resumeScannerIfReady()
            val error =
                if (mode == PairingAttemptMode.DISCOVERABLE) {
                    BluetoothPairingError(BluetoothPairingErrorKind.DISCOVERABLE_DROPPED)
                } else {
                    BluetoothPairingError(BluetoothPairingErrorKind.CONNECT_DROPPED, targetName)
                }
            _ui.update {
                it.copy(
                    discoverableUntilElapsedMs = null,
                    connectingHostName = null,
                    errorMessage = null,
                    pairingError = error,
                    canRetryError = true,
                )
            }
        }

        private fun onRegistryError(message: String) {
            val current = _ui.value
            if (!current.open || (activePairingConnId == null && lastDroppedConnId == null)) return
            cleanupActiveSession(stopScanner = false)
            lastDroppedConnId = null
            resumeScannerIfReady()
            _ui.update {
                it.copy(
                    discoverableUntilElapsedMs = null,
                    connectingHostName = null,
                    errorMessage = message,
                    pairingError = null,
                    canRetryError = true,
                )
            }
        }

        private fun startTimeout(
            connId: String,
            timeoutMs: Long,
            error: BluetoothPairingError,
        ) {
            connectTimeoutJob?.cancel()
            connectTimeoutJob =
                viewModelScope.launch {
                    delay(timeoutMs)
                    if (activePairingConnId != connId) return@launch
                    cleanupActiveSession(stopScanner = false)
                    resumeScannerIfReady()
                    _ui.update {
                        it.copy(
                            discoverableUntilElapsedMs = null,
                            connectingHostName = null,
                            errorMessage = null,
                            pairingError = error,
                            canRetryError = true,
                        )
                    }
                }
        }

        private fun startDiscoverabilityCountdown(
            tempId: String,
            durationSec: Int,
        ) {
            discoverabilityJob?.cancel()
            val durationMs = durationSec * TICK_MS
            val deadlineMs = elapsedMs() + durationMs
            _ui.update {
                it.copy(
                    discoverableUntilElapsedMs = deadlineMs,
                    discoverabilityExpired = false,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            }
            discoverabilityJob =
                viewModelScope.launch {
                    delay(durationMs)
                    if (activePairingConnId == tempId) {
                        cleanupActiveSession(stopScanner = false)
                    }
                    _ui.update {
                        it.copy(
                            discoverableUntilElapsedMs = null,
                            discoverabilityExpired = true,
                        )
                    }
                }
        }

        private fun resumeScannerIfReady() {
            val current = _ui.value
            if (!current.open || current.step != BluetoothHostStep.HOST_PAIRING || scannerStarted) return
            syncScannerForStep2(current.gate, current.hostDiscovery)
        }

        private fun syncScannerForStep2(
            gate: BluetoothHostGate,
            discovery: HostDiscovery,
        ) {
            if (gate != BluetoothHostGate.READY) {
                stopScannerIfStarted()
                return
            }
            scannerStarted = true
            btScanner.start(canScan = discovery.scansInApp)
        }

        private fun stopScannerIfStarted() {
            if (!scannerStarted) return
            scannerStarted = false
            btScanner.stop()
        }

        private fun cleanupActiveSession(stopScanner: Boolean) {
            cancelActiveJobs()
            if (stopScanner) stopScannerIfStarted()
            val connId = activePairingConnId
            clearTracking()
            if (connId != null) {
                btRegistry.stop(connId)
            }
        }

        private fun cancelActiveJobs() {
            discoverabilityJob?.cancel()
            discoverabilityJob = null
            connectTimeoutJob?.cancel()
            connectTimeoutJob = null
        }

        private fun clearTracking() {
            activePairingConnId = null
            activePairingMode = null
            activePairingTargetMac = null
            activePairingHostName = null
            seenActiveInRegistry = false
        }

        private fun deviceLabel(device: BluetoothDeviceScanner.Device): String = device.name?.takeIf { it.isNotBlank() } ?: device.mac

        private fun snapshotConnectedBaseline() {
            val currentStates = btRegistry.states.value
            baselineConnectedKeys = currentStates.filterValues { it.connected }.keys
        }

        private fun resolveGate(
            adapter: BluetoothAdapterState,
            perm: BluetoothPermissionState,
        ): BluetoothHostGate =
            when {
                sdkInt < Build.VERSION_CODES.P || adapter == BluetoothAdapterState.UNSUPPORTED ->
                    BluetoothHostGate.UNSUPPORTED
                sdkInt >= Build.VERSION_CODES.S && perm.anyMissing ->
                    BluetoothHostGate.NEEDS_PERMISSION
                adapter == BluetoothAdapterState.OFF ->
                    BluetoothHostGate.ADAPTER_OFF
                else -> BluetoothHostGate.READY
            }

        private companion object {
            const val EVENT_BUFFER = 4
            const val DISCOVERABLE_SECONDS = 120
            const val CONNECT_TIMEOUT_MS = 15_000L
            const val BOND_TIMEOUT_MS = 30_000L
            const val TICK_MS = 1_000L
        }
    }

internal fun remainingDiscoverableSeconds(
    deadlineElapsedMs: Long?,
    nowElapsedMs: Long,
): Int {
    val target = deadlineElapsedMs ?: return 0
    val remainingMs = target - nowElapsedMs
    if (remainingMs <= 0L) return 0
    return ((remainingMs + DISCOVERABLE_ROUND_MS) / DISCOVERABLE_MS_PER_SEC).toInt().coerceAtLeast(1)
}

private const val DISCOVERABLE_MS_PER_SEC = 1_000L
private const val DISCOVERABLE_ROUND_MS = 999L
