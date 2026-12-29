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

/**
 * Pure, Android-free state machine governing the Bluetooth HID host pairing sheet (D-84.1).
 * Every transition returns the next [BtPairingState] and an ordered list of [BtPairingEffect]s
 * to execute against the Bluetooth registry, scanner, timers, and Activity event channel.
 */
class BluetoothHostPairingMachine(
    private val sdkInt: Int,
    private val idPrefix: String,
    private val pendingPrefix: String,
    private val connectionIdFor: (String) -> String,
) {
    fun openSheet(
        state: BtPairingState,
        env: BtEnvironment,
    ): BtPairingTransition {
        if (sdkInt < SDK_P) return BtPairingTransition(state)
        val cleanup = cleanupEffects(state, stopScanner = true)
        val next =
            BtPairingState(
                open = true,
                step = BtPairingStep.PROFILE_PICKER,
                selectedProfile = GamepadProfile.XBOX,
                gate = resolveBtGate(sdkInt, env),
                permissionPermanentlyDenied = false,
                hostDiscovery = resolveBtDiscoveryMode(sdkInt, env),
            )
        return BtPairingTransition(next, cleanup)
    }

    fun selectProfile(
        state: BtPairingState,
        profile: GamepadProfile,
    ): BtPairingTransition = if (!state.open) BtPairingTransition(state) else BtPairingTransition(state.copy(selectedProfile = profile))

    fun continueToHostPairing(
        state: BtPairingState,
        env: BtEnvironment,
    ): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val gate = resolveBtGate(sdkInt, env)
        val discovery = resolveBtDiscoveryMode(sdkInt, env)
        val updated =
            state.copy(
                step = BtPairingStep.HOST_PAIRING,
                gate = gate,
                hostDiscovery = discovery,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
                discoverabilityExpired = false,
            )
        return syncScannerForStep2(updated)
    }

    fun backToProfileStep(state: BtPairingState): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val effects = cleanupEffects(state, stopScanner = true)
        val cleared =
            clearActiveTracking(state).copy(
                step = BtPairingStep.PROFILE_PICKER,
                discoverableUntilElapsedMs = null,
                discoverabilityExpired = false,
                connectingHostName = null,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
                lastDroppedConnId = null,
                lastAttemptDevice = null,
                scannerStarted = false,
            )
        return BtPairingTransition(cleared, effects)
    }

    fun dismissSheet(state: BtPairingState): BtPairingTransition {
        if (!state.open && state.activeConnId == null && !state.scannerStarted) return BtPairingTransition(state)
        return BtPairingTransition(BtPairingState(), cleanupEffects(state, stopScanner = true))
    }

    fun onRefreshEnvironment(
        state: BtPairingState,
        env: BtEnvironment,
        shouldShowRationale: Boolean,
    ): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val gate = resolveBtGate(sdkInt, env)
        val discovery = resolveBtDiscoveryMode(sdkInt, env)
        val keepDenied = if (!env.anyPermissionMissing) false else state.permissionPermanentlyDenied && !shouldShowRationale
        val updated = state.copy(gate = gate, hostDiscovery = discovery, permissionPermanentlyDenied = keepDenied)
        return if (updated.step == BtPairingStep.HOST_PAIRING) syncScannerForStep2(updated) else BtPairingTransition(updated)
    }

    fun onPermissionResult(
        state: BtPairingState,
        env: BtEnvironment,
        shouldShowRationale: Boolean,
    ): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val gate = resolveBtGate(sdkInt, env)
        val discovery = resolveBtDiscoveryMode(sdkInt, env)
        val permanentlyDenied = env.anyPermissionMissing && sdkInt >= SDK_S && !shouldShowRationale
        val updated = state.copy(gate = gate, hostDiscovery = discovery, permissionPermanentlyDenied = permanentlyDenied)
        return if (updated.step == BtPairingStep.HOST_PAIRING) syncScannerForStep2(updated) else BtPairingTransition(updated)
    }

    fun onGrantPermissionClicked(state: BtPairingState): BtPairingTransition {
        val effect = if (state.permissionPermanentlyDenied) BtPairingEffect.EmitOpenAppSettings else BtPairingEffect.EmitRequestPermissions
        return BtPairingTransition(state, listOf(effect))
    }

    fun onMakeDiscoverableClicked(state: BtPairingState): BtPairingTransition {
        if (!state.open || state.gate != BtPairingGate.READY) return BtPairingTransition(state)
        val updated =
            state.copy(
                lastAttemptDevice = null,
                lastDroppedConnId = null,
                discoverabilityExpired = false,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
            )
        return BtPairingTransition(updated, listOf(BtPairingEffect.EmitRequestDiscoverable(DISCOVERABLE_SECONDS)))
    }

    fun onDiscoverableResult(
        state: BtPairingState,
        granted: Boolean,
        durationSec: Int,
        nowMs: Long,
        elapsedMs: Long,
        connectedKeys: Set<String>,
    ): BtPairingTransition {
        if (!state.open || state.step != BtPairingStep.HOST_PAIRING) return BtPairingTransition(state)
        if (!granted) {
            return BtPairingTransition(
                state.copy(discoverableUntilElapsedMs = null),
                listOf(BtPairingEffect.CancelTimers),
            )
        }
        val effects = mutableListOf<BtPairingEffect>()
        effects += cleanupEffects(state, stopScanner = false)
        val seconds = if (durationSec > 0) durationSec else DISCOVERABLE_SECONDS
        val durationMs = seconds * TICK_MS
        val tempId = "$pendingPrefix$nowMs"
        effects += BtPairingEffect.StartRegistry(tempId, state.selectedProfile, autoConnectMac = null)
        effects += BtPairingEffect.StartDiscoverableCountdown(tempId, durationMs)
        val next =
            clearActiveTracking(state).copy(
                baselineConnectedKeys = connectedKeys,
                lastAttemptDevice = null,
                lastDroppedConnId = null,
                activeConnId = tempId,
                activeMode = BtAttemptMode.DISCOVERABLE,
                discoverableUntilElapsedMs = elapsedMs + durationMs,
                discoverabilityExpired = false,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
            )
        return BtPairingTransition(next, effects)
    }

    fun onDeviceClicked(
        state: BtPairingState,
        device: ScannedBluetoothDevice,
        connectedKeys: Set<String>,
        nowMs: Long,
        createBondSucceeded: () -> Boolean,
    ): BtPairingTransition {
        if (!state.open || state.gate != BtPairingGate.READY) return BtPairingTransition(state)
        val cleanup = cleanupEffects(state, stopScanner = true)
        val base =
            clearActiveTracking(state).copy(
                baselineConnectedKeys = connectedKeys,
                lastDroppedConnId = null,
                lastAttemptDevice = device,
                scannerStarted = false,
            )
        val follow =
            if (device.bonded) {
                startBondedConnect(base, device)
            } else {
                startUnbondedPairing(base, device, nowMs, createBondSucceeded())
            }
        return BtPairingTransition(follow.state, cleanup + follow.effects)
    }

    fun onBondResult(
        state: BtPairingState,
        mac: String,
        bonded: Boolean,
    ): BtPairingTransition {
        if (!state.open || state.activeMode != BtAttemptMode.BOND_THEN_CONNECT) return BtPairingTransition(state)
        val targetMac = state.activeTargetMac ?: return BtPairingTransition(state)
        if (!mac.equals(targetMac, ignoreCase = true)) return BtPairingTransition(state)
        val hostName = state.activeHostName ?: targetMac
        val cleanup = cleanupEffects(state, stopScanner = false)
        val cleared = clearActiveTracking(state)
        return if (bonded) {
            val bondedDevice =
                cleared.devices
                    .firstOrNull { it.mac.equals(targetMac, ignoreCase = true) }
                    ?.copy(bonded = true)
                    ?: ScannedBluetoothDevice(mac = targetMac, name = hostName, bonded = true)
            val started = startBondedConnect(cleared.copy(lastAttemptDevice = bondedDevice), bondedDevice)
            BtPairingTransition(started.state, cleanup + started.effects)
        } else {
            val resumed = resumeScannerIfReady(cleared)
            val errored =
                resumed.state.copy(
                    discoverableUntilElapsedMs = null,
                    connectingHostName = null,
                    errorMessage = null,
                    pairingError = BtPairingError(BtPairingErrorCode.PAIRING_FAILED, hostName),
                    canRetryError = true,
                )
            BtPairingTransition(errored, cleanup + resumed.effects)
        }
    }

    fun onEnvironmentOrScanChanged(
        state: BtPairingState,
        env: BtEnvironment,
        devices: List<ScannedBluetoothDevice>,
        scanning: Boolean,
    ): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val gate = resolveBtGate(sdkInt, env)
        val discovery = resolveBtDiscoveryMode(sdkInt, env)
        var working = state
        val effects = mutableListOf<BtPairingEffect>()
        if (working.step == BtPairingStep.HOST_PAIRING && gate != BtPairingGate.READY) {
            effects += cleanupEffects(working, stopScanner = true)
            working = clearActiveTracking(working).copy(scannerStarted = false)
        } else if (working.step == BtPairingStep.HOST_PAIRING && !working.scannerStarted && working.connectingHostName == null) {
            val synced = syncScannerForStep2(working.copy(gate = gate, hostDiscovery = discovery))
            working = synced.state
            effects += synced.effects
        }
        val next =
            working.copy(
                gate = gate,
                permissionPermanentlyDenied = if (!env.anyPermissionMissing) false else working.permissionPermanentlyDenied,
                hostDiscovery = discovery,
                devices = devices,
                scanning = scanning,
                connectingHostName = if (gate != BtPairingGate.READY) null else working.connectingHostName,
            )
        return BtPairingTransition(next, effects)
    }

    fun onRegistryStates(
        state: BtPairingState,
        slots: Map<String, BtRegistrySlot>,
    ): BtPairingTransition {
        val activeId = if (state.open) state.activeConnId else null
        if (activeId == null) return BtPairingTransition(state)
        return when {
            hasConnectedSlot(slots, activeId, state.baselineConnectedKeys) -> onMatchedConnected(state)
            isSlotInFlight(slots[activeId]) -> BtPairingTransition(state.copy(seenActiveInRegistry = true))
            hasUnexpectedlyDropped(slots[activeId], state.seenActiveInRegistry) -> handleUnexpectedDrop(state, activeId)
            else -> BtPairingTransition(state)
        }
    }

    private fun onMatchedConnected(state: BtPairingState): BtPairingTransition {
        val effects =
            buildList {
                add(BtPairingEffect.CancelTimers)
                if (state.scannerStarted) add(BtPairingEffect.StopScanner)
            }
        return BtPairingTransition(BtPairingState(), effects)
    }

    fun onRegistryError(
        state: BtPairingState,
        message: String,
    ): BtPairingTransition {
        if (!state.open || (state.activeConnId == null && state.lastDroppedConnId == null)) return BtPairingTransition(state)
        val cleanup = cleanupEffects(state, stopScanner = false)
        val resumed = resumeScannerIfReady(clearActiveTracking(state).copy(lastDroppedConnId = null))
        val next =
            resumed.state.copy(
                discoverableUntilElapsedMs = null,
                connectingHostName = null,
                errorMessage = message,
                pairingError = null,
                canRetryError = true,
            )
        return BtPairingTransition(next, cleanup + resumed.effects)
    }

    fun onConnectTimeout(
        state: BtPairingState,
        connId: String,
        error: BtPairingError,
    ): BtPairingTransition {
        if (state.activeConnId != connId) return BtPairingTransition(state)
        val cleanup = cleanupEffects(state, stopScanner = false)
        val resumed = resumeScannerIfReady(clearActiveTracking(state))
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

    fun onDiscoverabilityExpired(
        state: BtPairingState,
        tempId: String,
    ): BtPairingTransition {
        val cleanup = if (state.activeConnId == tempId) cleanupEffects(state, stopScanner = false) else emptyList()
        val base = if (state.activeConnId == tempId) clearActiveTracking(state) else state
        val next = base.copy(discoverableUntilElapsedMs = null, discoverabilityExpired = true)
        return BtPairingTransition(next, cleanup)
    }

    fun cancelActivePairing(state: BtPairingState): BtPairingTransition {
        if (!state.open) return BtPairingTransition(state)
        val cleanup = cleanupEffects(state, stopScanner = false)
        val resumed = resumeScannerIfReady(clearActiveTracking(state).copy(lastDroppedConnId = null))
        val next =
            resumed.state.copy(
                discoverableUntilElapsedMs = null,
                discoverabilityExpired = false,
                connectingHostName = null,
                errorMessage = null,
                pairingError = null,
                canRetryError = false,
            )
        return BtPairingTransition(next, cleanup + resumed.effects)
    }

    private fun startBondedConnect(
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
                BtPairingEffect.StartConnectTimeout(connId, CONNECT_TIMEOUT_MS, error),
            ),
        )
    }

    private fun startUnbondedPairing(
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
                    BtPairingEffect.StartConnectTimeout(tempId, BOND_TIMEOUT_MS, error),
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
        return BtPairingTransition(fallback, resumed.effects + BtPairingEffect.EmitRequestDiscoverable(DISCOVERABLE_SECONDS))
    }

    private fun handleUnexpectedDrop(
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

    companion object {
        const val SDK_P = 28
        const val SDK_S = 31
        const val DISCOVERABLE_SECONDS = 120
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val BOND_TIMEOUT_MS = 30_000L
        const val TICK_MS = 1_000L
    }
}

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

private fun syncScannerForStep2(state: BtPairingState): BtPairingTransition {
    if (state.gate != BtPairingGate.READY) {
        val effects = if (state.scannerStarted) listOf(BtPairingEffect.StopScanner) else emptyList()
        return BtPairingTransition(state.copy(scannerStarted = false), effects)
    }
    return BtPairingTransition(
        state.copy(scannerStarted = true),
        listOf(BtPairingEffect.StartScanner(canScan = state.hostDiscovery.scansInApp)),
    )
}

private fun resumeScannerIfReady(state: BtPairingState): BtPairingTransition {
    if (!state.open || state.step != BtPairingStep.HOST_PAIRING || state.scannerStarted) return BtPairingTransition(state)
    return syncScannerForStep2(state)
}

private fun cleanupEffects(
    state: BtPairingState,
    stopScanner: Boolean,
): List<BtPairingEffect> =
    buildList {
        add(BtPairingEffect.CancelTimers)
        if (stopScanner && state.scannerStarted) add(BtPairingEffect.StopScanner)
        state.activeConnId?.let { add(BtPairingEffect.StopRegistry(it)) }
    }

private fun clearActiveTracking(state: BtPairingState): BtPairingState =
    state.copy(
        activeConnId = null,
        activeMode = null,
        activeTargetMac = null,
        activeHostName = null,
        seenActiveInRegistry = false,
    )

private fun btDeviceLabel(device: ScannedBluetoothDevice): String = device.name?.takeIf { it.isNotBlank() } ?: device.mac

private fun hasConnectedSlot(
    slots: Map<String, BtRegistrySlot>,
    activeId: String,
    baselineConnectedKeys: Set<String>,
): Boolean =
    slots[activeId]?.connected == true ||
        slots.entries.any { (id, slot) -> slot.connected && id !in baselineConnectedKeys }

private fun isSlotInFlight(slot: BtRegistrySlot?): Boolean = slot != null && (slot.acquiring || slot.registered || slot.autoReconnecting)

private fun hasUnexpectedlyDropped(
    slot: BtRegistrySlot?,
    seenActive: Boolean,
): Boolean = (slot != null && !slot.connected) || (seenActive && slot == null)
