// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice

enum class BtPairingStep {
    PROFILE_PICKER,
    HOST_PAIRING,
}

enum class BtPairingGate {
    UNSUPPORTED,
    ADAPTER_OFF,
    NEEDS_PERMISSION,
    READY,
}

enum class BtPairingErrorCode {
    CONNECT_TIMED_OUT,
    CONNECT_DROPPED,
    PAIRING_FAILED,
    DISCOVERABLE_DROPPED,
}

data class BtPairingError(
    val code: BtPairingErrorCode,
    val hostName: String = "",
)

enum class BtAttemptMode {
    DIRECT_CONNECT,
    BOND_THEN_CONNECT,
    DISCOVERABLE,
}

enum class BtHostDiscoveryMode(
    val scansInApp: Boolean,
) {
    IN_APP(scansInApp = true),
    NEEDS_NEARBY_PERMISSION(scansInApp = false),
    SYSTEM_SETTINGS(scansInApp = false),
}

data class BtEnvironment(
    val adapterSupported: Boolean,
    val adapterOn: Boolean,
    val anyPermissionMissing: Boolean,
    val scanPermissionMissing: Boolean,
)

data class BtRegistrySlot(
    val connected: Boolean,
    val acquiring: Boolean,
    val registered: Boolean,
    val autoReconnecting: Boolean,
)

data class BtPairingState(
    val open: Boolean = false,
    val step: BtPairingStep = BtPairingStep.PROFILE_PICKER,
    val selectedProfile: GamepadProfile = GamepadProfile.XBOX,
    val gate: BtPairingGate = BtPairingGate.READY,
    val permissionPermanentlyDenied: Boolean = false,
    val hostDiscovery: BtHostDiscoveryMode = BtHostDiscoveryMode.IN_APP,
    val devices: List<ScannedBluetoothDevice> = emptyList(),
    val scanning: Boolean = false,
    val discoverableUntilElapsedMs: Long? = null,
    val discoverabilityExpired: Boolean = false,
    val connectingHostName: String? = null,
    val errorMessage: String? = null,
    val pairingError: BtPairingError? = null,
    val canRetryError: Boolean = false,
    val activeConnId: String? = null,
    val activeMode: BtAttemptMode? = null,
    val activeTargetMac: String? = null,
    val activeHostName: String? = null,
    val seenActiveInRegistry: Boolean = false,
    val lastDroppedConnId: String? = null,
    val lastAttemptDevice: ScannedBluetoothDevice? = null,
    val baselineConnectedKeys: Set<String> = emptySet(),
    val scannerStarted: Boolean = false,
)

sealed interface BtPairingEffect {
    data class StartRegistry(
        val connId: String,
        val profile: GamepadProfile,
        val autoConnectMac: String?,
    ) : BtPairingEffect

    data class StopRegistry(
        val connId: String,
    ) : BtPairingEffect

    data class StartScanner(
        val canScan: Boolean,
    ) : BtPairingEffect

    data object StopScanner : BtPairingEffect

    data class StartConnectTimeout(
        val connId: String,
        val timeoutMs: Long,
        val error: BtPairingError,
    ) : BtPairingEffect

    data class StartDiscoverableCountdown(
        val connId: String,
        val durationMs: Long,
    ) : BtPairingEffect

    data object CancelTimers : BtPairingEffect

    data class EmitRequestDiscoverable(
        val durationSec: Int,
    ) : BtPairingEffect

    data object EmitRequestPermissions : BtPairingEffect

    data object EmitOpenAppSettings : BtPairingEffect
}

data class BtPairingTransition(
    val state: BtPairingState,
    val effects: List<BtPairingEffect> = emptyList(),
)

internal fun resolveBtGate(
    sdkInt: Int,
    env: BtEnvironment,
): BtPairingGate =
    when {
        sdkInt < BluetoothHostPairingMachine.SDK_P || !env.adapterSupported -> BtPairingGate.UNSUPPORTED
        sdkInt >= BluetoothHostPairingMachine.SDK_S && env.anyPermissionMissing -> BtPairingGate.NEEDS_PERMISSION
        !env.adapterOn -> BtPairingGate.ADAPTER_OFF
        else -> BtPairingGate.READY
    }

internal fun resolveBtDiscoveryMode(
    sdkInt: Int,
    env: BtEnvironment,
): BtHostDiscoveryMode =
    when {
        sdkInt < BluetoothHostPairingMachine.SDK_S -> BtHostDiscoveryMode.SYSTEM_SETTINGS
        env.scanPermissionMissing -> BtHostDiscoveryMode.NEEDS_NEARBY_PERMISSION
        else -> BtHostDiscoveryMode.IN_APP
    }

internal class BtPairingAttemptBuilder(
    private val idPrefix: String,
    private val pendingPrefix: String,
    private val connectionIdFor: (String) -> String,
) {
    fun startBondedConnect(
        state: BtPairingState,
        device: ScannedBluetoothDevice,
    ): BtPairingTransition {
        val connId = connectionIdFor(device.mac)
        val hostLabel = btDeviceLabel(device)
        val next =
            state.copy(
                activeConnId = connId,
                activeMode = BtAttemptMode.DIRECT_CONNECT,
                activeTargetMac = device.mac,
                activeHostName = hostLabel,
                seenActiveInRegistry = false,
                discoverableUntilElapsedMs = null,
                discoverabilityExpired = false,
                connectingHostName = hostLabel,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
            )
        val error = BtPairingError(BtPairingErrorCode.CONNECT_TIMED_OUT, hostLabel)
        return BtPairingTransition(
            next,
            listOf(
                BtPairingEffect.StartRegistry(connId, state.selectedProfile, autoConnectMac = device.mac),
                BtPairingEffect.StartConnectTimeout(connId, BluetoothHostPairingMachine.CONNECT_TIMEOUT_MS, error),
            ),
        )
    }

    fun startUnbondedPairing(
        state: BtPairingState,
        device: ScannedBluetoothDevice,
        nowMs: Long,
        bondStarted: Boolean,
    ): BtPairingTransition {
        val hostLabel = btDeviceLabel(device)
        if (bondStarted) {
            val tempId = "$pendingPrefix$nowMs"
            val next =
                state.copy(
                    activeConnId = tempId,
                    activeMode = BtAttemptMode.BOND_THEN_CONNECT,
                    activeTargetMac = device.mac,
                    activeHostName = hostLabel,
                    seenActiveInRegistry = false,
                    discoverableUntilElapsedMs = null,
                    discoverabilityExpired = false,
                    connectingHostName = hostLabel,
                    errorMessage = null,
                    pairingError = null,
                    canRetryError = false,
                )
            val error = BtPairingError(BtPairingErrorCode.PAIRING_FAILED, hostLabel)
            return BtPairingTransition(
                next,
                listOf(
                    BtPairingEffect.StartRegistry(tempId, state.selectedProfile, autoConnectMac = null),
                    BtPairingEffect.StartConnectTimeout(tempId, BluetoothHostPairingMachine.BOND_TIMEOUT_MS, error),
                ),
            )
        }
        val resumed = resumeScannerIfReady(state)
        val fallback =
            resumed.state.copy(
                discoverableUntilElapsedMs = null,
                discoverabilityExpired = false,
                connectingHostName = null,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
            )
        return BtPairingTransition(
            fallback,
            resumed.effects + BtPairingEffect.EmitRequestDiscoverable(BluetoothHostPairingMachine.DISCOVERABLE_SECONDS),
        )
    }

    fun handleUnexpectedDrop(
        state: BtPairingState,
        droppedId: String,
    ): BtPairingTransition {
        val mode = state.activeMode
        val targetName = state.activeHostName ?: droppedId.removePrefix(idPrefix)
        val cleanup = cleanupEffects(state, stopScanner = false)
        val resumed = resumeScannerIfReady(clearActiveTracking(state).copy(lastDroppedConnId = droppedId))
        val error =
            if (mode == BtAttemptMode.DISCOVERABLE) {
                BtPairingError(BtPairingErrorCode.DISCOVERABLE_DROPPED)
            } else {
                BtPairingError(BtPairingErrorCode.CONNECT_DROPPED, targetName)
            }
        val next =
            resumed.state.copy(
                discoverableUntilElapsedMs = null,
                connectingHostName = null,
                errorMessage = null,
                pairingError = error,
                canRetryError = true,
            )
        return BtPairingTransition(next, cleanup + resumed.effects)
    }
}

internal fun syncScannerForStep2(state: BtPairingState): BtPairingTransition {
    if (state.gate != BtPairingGate.READY) {
        val effects = if (state.scannerStarted) listOf(BtPairingEffect.StopScanner) else emptyList()
        return BtPairingTransition(state.copy(scannerStarted = false), effects)
    }
    return BtPairingTransition(
        state.copy(scannerStarted = true),
        listOf(BtPairingEffect.StartScanner(canScan = state.hostDiscovery.scansInApp)),
    )
}

internal fun resumeScannerIfReady(state: BtPairingState): BtPairingTransition {
    if (!state.open || state.step != BtPairingStep.HOST_PAIRING || state.scannerStarted) return BtPairingTransition(state)
    return syncScannerForStep2(state)
}

internal fun cleanupEffects(
    state: BtPairingState,
    stopScanner: Boolean,
): List<BtPairingEffect> =
    buildList {
        add(BtPairingEffect.CancelTimers)
        if (stopScanner && state.scannerStarted) add(BtPairingEffect.StopScanner)
        state.activeConnId?.let { add(BtPairingEffect.StopRegistry(it)) }
    }

internal fun clearActiveTracking(state: BtPairingState): BtPairingState =
    state.copy(
        activeConnId = null,
        activeMode = null,
        activeTargetMac = null,
        activeHostName = null,
        seenActiveInRegistry = false,
    )

private fun btDeviceLabel(device: ScannedBluetoothDevice): String = device.name?.takeIf { it.isNotBlank() } ?: device.mac
