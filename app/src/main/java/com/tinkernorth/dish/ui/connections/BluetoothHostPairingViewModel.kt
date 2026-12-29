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
import com.tinkernorth.dish.composer.BluetoothHostPairingMachine
import com.tinkernorth.dish.composer.BtEnvironment
import com.tinkernorth.dish.composer.BtHostDiscoveryMode
import com.tinkernorth.dish.composer.BtPairingEffect
import com.tinkernorth.dish.composer.BtPairingError
import com.tinkernorth.dish.composer.BtPairingErrorCode
import com.tinkernorth.dish.composer.BtPairingGate
import com.tinkernorth.dish.composer.BtPairingState
import com.tinkernorth.dish.composer.BtPairingStep
import com.tinkernorth.dish.composer.BtPairingTransition
import com.tinkernorth.dish.composer.BtRegistrySlot
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice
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
    val devices: List<ScannedBluetoothDevice> = emptyList(),
    val scanning: Boolean = false,
    val discoverableUntilElapsedMs: Long? = null,
    val discoverabilityExpired: Boolean = false,
    val connectingHostName: String? = null,
    val errorMessage: String? = null,
    val pairingError: BluetoothPairingError? = null,
    val canRetryError: Boolean = false,
) {
    val discoverableRemainingSec: Int
        get() = remainingDiscoverableSeconds(discoverableUntilElapsedMs, SystemClock.elapsedRealtime())
}

/** One-shot Activity events emitted by [BluetoothHostPairingViewModel]. */
sealed interface BluetoothHostPairingEvent {
    data class RequestDiscoverable(
        val durationSec: Int,
    ) : BluetoothHostPairingEvent

    data object RequestEnableBluetooth : BluetoothHostPairingEvent

    data object RequestPermissions : BluetoothHostPairingEvent

    data object OpenAppSettings : BluetoothHostPairingEvent

    data object OpenBluetoothSettings : BluetoothHostPairingEvent
}

internal enum class BluetoothHostRecoveryAction {
    CANCEL_CONNECT,
    RETRY_CONNECTION,
}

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

    fun onSelectDevice(device: ScannedBluetoothDevice)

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

    override fun onSelectDevice(device: ScannedBluetoothDevice) = viewModel.onDeviceClicked(device)

    override fun onRecovery(action: BluetoothHostRecoveryAction) =
        when (action) {
            BluetoothHostRecoveryAction.CANCEL_CONNECT -> viewModel.cancelActivePairing()
            BluetoothHostRecoveryAction.RETRY_CONNECTION -> viewModel.retryLastAttempt()
        }
}

/**
 * ViewModel-scoped host adapting Android Bluetooth observers, timers, and Activity events to the
 * pure [BluetoothHostPairingMachine] state reducer (D-84.1).
 */
@HiltViewModel
class BluetoothHostPairingViewModel
    internal constructor(
        private val btRegistry: BluetoothGamepadRegistry,
        private val btScanner: BluetoothDeviceScanner,
        private val btAdapterState: BluetoothAdapterStateObserver,
        private val btPermissionState: BluetoothPermissionStateObserver,
        sdkInt: Int,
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

        private val machine =
            BluetoothHostPairingMachine(
                sdkInt = sdkInt,
                idPrefix = BLUETOOTH_ID_PREFIX,
                pendingPrefix = BLUETOOTH_PENDING_PREFIX,
                connectionIdFor = ::bluetoothConnectionIdFor,
            )

        private var fsmState = BtPairingState()

        private val _ui = MutableStateFlow(BluetoothHostSheetUi())
        val ui: StateFlow<BluetoothHostSheetUi> = _ui.asStateFlow()

        private val _events = MutableSharedFlow<BluetoothHostPairingEvent>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<BluetoothHostPairingEvent> = _events.asSharedFlow()

        private var discoverabilityJob: Job? = null
        private var connectTimeoutJob: Job? = null

        init {
            combine(btAdapterState.state, btPermissionState.state, btScanner.state, ::Triple)
                .onEach { (adapter, perm, scan) ->
                    applyTransition(machine.onEnvironmentOrScanChanged(fsmState, envOf(adapter, perm), scan.devices, scan.scanning))
                }.launchIn(viewModelScope)

            btScanner.bondEvents
                .onEach(::onBondEvent)
                .launchIn(viewModelScope)

            btRegistry.states
                .onEach(::onRegistryStates)
                .launchIn(viewModelScope)

            btRegistry.errors
                .onEach { message -> applyTransition(machine.onRegistryError(fsmState, message)) }
                .launchIn(viewModelScope)
        }

        internal fun openSheet() {
            btAdapterState.refresh()
            btPermissionState.refresh()
            applyTransition(machine.openSheet(fsmState, currentEnv()))
        }

        internal fun selectProfile(profile: GamepadProfile) = applyTransition(machine.selectProfile(fsmState, profile))

        internal fun continueToHostPairing() {
            btAdapterState.refresh()
            btPermissionState.refresh()
            applyTransition(machine.continueToHostPairing(fsmState, currentEnv()))
        }

        internal fun backToProfileStep() = applyTransition(machine.backToProfileStep(fsmState))

        internal fun dismissSheet() = applyTransition(machine.dismissSheet(fsmState))

        internal fun refreshEnvironment(shouldShowPermissionRationale: Boolean) {
            btAdapterState.refresh()
            btPermissionState.refresh()
            applyTransition(machine.onRefreshEnvironment(fsmState, currentEnv(), shouldShowPermissionRationale))
        }

        internal fun onPermissionResult(shouldShowRationale: Boolean) {
            btPermissionState.refresh()
            applyTransition(machine.onPermissionResult(fsmState, currentEnv(), shouldShowRationale))
        }

        internal fun onGrantPermissionClicked() = applyTransition(machine.onGrantPermissionClicked(fsmState))

        internal fun onTurnOnBluetoothClicked() {
            viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.RequestEnableBluetooth) }
        }

        internal fun onOpenBluetoothSettingsClicked() {
            viewModelScope.launch { _events.emit(BluetoothHostPairingEvent.OpenBluetoothSettings) }
        }

        internal fun onMakeDiscoverableClicked() = applyTransition(machine.onMakeDiscoverableClicked(fsmState))

        internal fun onDiscoverableResult(
            granted: Boolean,
            durationSec: Int = BluetoothHostPairingMachine.DISCOVERABLE_SECONDS,
        ) {
            applyTransition(
                machine.onDiscoverableResult(
                    state = fsmState,
                    granted = granted,
                    durationSec = durationSec,
                    nowMs = nowMs(),
                    elapsedMs = elapsedMs(),
                    connectedKeys = connectedBaselineKeys(),
                ),
            )
        }

        internal fun onDeviceClicked(device: ScannedBluetoothDevice) {
            applyTransition(
                machine.onDeviceClicked(
                    state = fsmState,
                    device = device,
                    connectedKeys = connectedBaselineKeys(),
                    nowMs = nowMs(),
                    createBondSucceeded = { btScanner.createBond(device.mac) },
                ),
            )
        }

        internal fun cancelActivePairing() = applyTransition(machine.cancelActivePairing(fsmState))

        internal fun retryLastAttempt() {
            if (!fsmState.open || fsmState.gate != BtPairingGate.READY) return
            val priorDevice = fsmState.lastAttemptDevice
            if (priorDevice != null) onDeviceClicked(priorDevice) else onMakeDiscoverableClicked()
        }

        override fun onCleared() {
            applyTransition(machine.dismissSheet(fsmState))
        }

        private fun onBondEvent(event: BluetoothDeviceScanner.BondEvent) {
            val bonded = event is BluetoothDeviceScanner.BondEvent.Bonded
            applyTransition(machine.onBondResult(fsmState, event.mac, bonded))
        }

        private fun onRegistryStates(states: Map<String, BluetoothGamepadRegistry.SlotState>) {
            val mapped =
                states.mapValues { (_, slot) ->
                    BtRegistrySlot(
                        connected = slot.connected,
                        acquiring = slot.acquiring,
                        registered = slot.registered,
                        autoReconnecting = slot.autoReconnecting,
                    )
                }
            applyTransition(machine.onRegistryStates(fsmState, mapped))
        }

        private fun applyTransition(transition: BtPairingTransition) {
            fsmState = transition.state
            _ui.value = transition.state.toUi()
            transition.effects.forEach(::executeEffect)
        }

        private fun executeEffect(effect: BtPairingEffect) {
            when (effect) {
                is BtPairingEffect.StartRegistry -> btRegistry.start(effect.connId, effect.profile, autoConnectMac = effect.autoConnectMac)
                is BtPairingEffect.StopRegistry -> btRegistry.stop(effect.connId)
                is BtPairingEffect.StartScanner -> btScanner.start(canScan = effect.canScan)
                BtPairingEffect.StopScanner -> btScanner.stop()
                BtPairingEffect.CancelTimers -> cancelTimers()
                is BtPairingEffect.StartConnectTimeout -> startConnectTimeout(effect)
                is BtPairingEffect.StartDiscoverableCountdown -> startDiscoverableCountdown(effect)
                is BtPairingEffect.EmitRequestDiscoverable -> emitEvent(BluetoothHostPairingEvent.RequestDiscoverable(effect.durationSec))
                BtPairingEffect.EmitRequestPermissions -> emitEvent(BluetoothHostPairingEvent.RequestPermissions)
                BtPairingEffect.EmitOpenAppSettings -> emitEvent(BluetoothHostPairingEvent.OpenAppSettings)
            }
        }

        private fun emitEvent(event: BluetoothHostPairingEvent) {
            viewModelScope.launch { _events.emit(event) }
        }

        private fun cancelTimers() {
            discoverabilityJob?.cancel()
            discoverabilityJob = null
            connectTimeoutJob?.cancel()
            connectTimeoutJob = null
        }

        private fun startConnectTimeout(effect: BtPairingEffect.StartConnectTimeout) {
            connectTimeoutJob?.cancel()
            connectTimeoutJob =
                viewModelScope.launch {
                    delay(effect.timeoutMs)
                    applyTransition(machine.onConnectTimeout(fsmState, effect.connId, effect.error))
                }
        }

        private fun startDiscoverableCountdown(effect: BtPairingEffect.StartDiscoverableCountdown) {
            discoverabilityJob?.cancel()
            discoverabilityJob =
                viewModelScope.launch {
                    delay(effect.durationMs)
                    applyTransition(machine.onDiscoverabilityExpired(fsmState, effect.connId))
                }
        }

        private fun currentEnv(): BtEnvironment = envOf(btAdapterState.state.value, btPermissionState.state.value)

        private fun envOf(
            adapter: BluetoothAdapterState,
            perm: BluetoothPermissionState,
        ): BtEnvironment =
            BtEnvironment(
                adapterSupported = adapter != BluetoothAdapterState.UNSUPPORTED,
                adapterOn = adapter == BluetoothAdapterState.ON,
                anyPermissionMissing = perm.anyMissing,
                scanPermissionMissing = perm.scanMissing,
            )

        private fun connectedBaselineKeys(): Set<String> =
            btRegistry.states.value
                .filterValues { it.connected }
                .keys

        private companion object {
            const val EVENT_BUFFER = 4
        }
    }

private fun BtPairingState.toUi(): BluetoothHostSheetUi =
    BluetoothHostSheetUi(
        open = open,
        step = if (step == BtPairingStep.HOST_PAIRING) BluetoothHostStep.HOST_PAIRING else BluetoothHostStep.PROFILE_PICKER,
        selectedProfile = selectedProfile,
        gate =
            when (gate) {
                BtPairingGate.UNSUPPORTED -> BluetoothHostGate.UNSUPPORTED
                BtPairingGate.ADAPTER_OFF -> BluetoothHostGate.ADAPTER_OFF
                BtPairingGate.NEEDS_PERMISSION -> BluetoothHostGate.NEEDS_PERMISSION
                BtPairingGate.READY -> BluetoothHostGate.READY
            },
        permissionPermanentlyDenied = permissionPermanentlyDenied,
        hostDiscovery =
            when (hostDiscovery) {
                BtHostDiscoveryMode.IN_APP -> HostDiscovery.InApp
                BtHostDiscoveryMode.NEEDS_NEARBY_PERMISSION -> HostDiscovery.NeedsNearbyPermission
                BtHostDiscoveryMode.SYSTEM_SETTINGS -> HostDiscovery.SystemSettings
            },
        devices = devices,
        scanning = scanning,
        discoverableUntilElapsedMs = discoverableUntilElapsedMs,
        discoverabilityExpired = discoverabilityExpired,
        connectingHostName = connectingHostName,
        errorMessage = errorMessage,
        pairingError = pairingError?.toUiError(),
        canRetryError = canRetryError,
    )

private fun BtPairingError.toUiError(): BluetoothPairingError =
    BluetoothPairingError(
        kind =
            when (code) {
                BtPairingErrorCode.CONNECT_TIMED_OUT -> BluetoothPairingErrorKind.CONNECT_TIMED_OUT
                BtPairingErrorCode.CONNECT_DROPPED -> BluetoothPairingErrorKind.CONNECT_DROPPED
                BtPairingErrorCode.PAIRING_FAILED -> BluetoothPairingErrorKind.PAIRING_FAILED
                BtPairingErrorCode.DISCOVERABLE_DROPPED -> BluetoothPairingErrorKind.DISCOVERABLE_DROPPED
            },
        hostName = hostName,
    )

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
