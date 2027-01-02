// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice
import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothHostPairingMachinePropertyTest {
    private var nextBondOutcome = true

    private fun nextCreateBondOutcome(): Boolean = nextBondOutcome

    @Test
    fun `pairing machine maintains closed-state cleanup, gate discipline, and dismiss totality across 2500 steps`() {
        val rng = PropGen()
        val seed = rng.initialSeed
        val machine =
            BluetoothHostPairingMachine(
                sdkInt = 34,
                idPrefix = "bt:",
                pendingPrefix = "pending:",
                connectionIdFor = ::btConnIdFor,
            )

        var state = BtPairingState()
        for (step in 0 until 2_500) {
            nextBondOutcome = rng.nextBoolean()
            val transition = stepPairingMachine(machine, state, rng, step, ::nextCreateBondOutcome)
            assertPairingInvariants(state, transition, rng.failureContext(step))
            state = transition.state
        }

        val dismissed = machine.dismissSheet(state)
        assertEquals("seed=$seed final dismiss resets state", BtPairingState(), dismissed.state)
    }
}

private fun stepPairingMachine(
    machine: BluetoothHostPairingMachine,
    state: BtPairingState,
    rng: PropGen,
    step: Int,
    createBondSucceeded: () -> Boolean,
): BtPairingTransition {
    val env =
        BtEnvironment(
            adapterSupported = rng.nextInt(10) != 0,
            adapterOn = rng.nextInt(5) != 0,
            anyPermissionMissing = rng.nextInt(5) == 0,
            scanPermissionMissing = rng.nextInt(5) == 0,
        )
    val macs = listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02", "11:22:33:44:55:66")
    val device = ScannedBluetoothDevice(mac = rng.pick(macs), name = "Host-$step", bonded = rng.nextBoolean())
    val op = rng.nextInt(18)
    rng.record("op=$op")
    return when {
        op < 9 -> stepUiActions(machine, state, env, rng, op)
        op < 14 -> stepDeviceAndRegistry(machine, state, env, device, macs, rng, step, op, createBondSucceeded)
        else -> stepTimeoutsAndErrors(machine, state, step, op)
    }
}

private fun stepUiActions(
    machine: BluetoothHostPairingMachine,
    state: BtPairingState,
    env: BtEnvironment,
    rng: PropGen,
    op: Int,
): BtPairingTransition =
    when (op) {
        0 -> machine.openSheet(state, env)
        1 -> machine.selectProfile(state, rng.pick(GamepadProfile.entries))
        2 -> machine.continueToHostPairing(state, env)
        3 -> machine.backToProfileStep(state)
        4 -> machine.dismissSheet(state)
        5 -> machine.onRefreshEnvironment(state, env, shouldShowRationale = rng.nextBoolean())
        6 -> machine.onPermissionResult(state, env, shouldShowRationale = rng.nextBoolean())
        7 -> machine.onGrantPermissionClicked(state)
        else -> machine.onMakeDiscoverableClicked(state)
    }

private fun stepDeviceAndRegistry(
    machine: BluetoothHostPairingMachine,
    state: BtPairingState,
    env: BtEnvironment,
    device: ScannedBluetoothDevice,
    macs: List<String>,
    rng: PropGen,
    step: Int,
    op: Int,
    createBondSucceeded: () -> Boolean,
): BtPairingTransition =
    when (op) {
        9 ->
            machine.onDiscoverableResult(
                state = state,
                granted = rng.nextBoolean(),
                durationSec = if (rng.nextBoolean()) 60 else 0,
                nowMs = step.toLong() * 100L,
                elapsedMs = step.toLong() * 100L,
                connectedKeys = setOf("bt:existing"),
            )
        10 ->
            machine.onDeviceClicked(
                state = state,
                device = device,
                connectedKeys = setOf("bt:existing"),
                nowMs = step.toLong() * 100L,
                createBondSucceeded = createBondSucceeded,
            )
        11 -> machine.onBondResult(state, rng.pick(macs), bonded = rng.nextBoolean())
        12 -> machine.onEnvironmentOrScanChanged(state, env, listOf(device), scanning = rng.nextBoolean())
        else -> machine.onRegistryStates(state, buildRegistrySlots(state.activeConnId, rng))
    }

private fun buildRegistrySlots(
    activeId: String?,
    rng: PropGen,
): Map<String, BtRegistrySlot> {
    if (activeId == null) return emptyMap()
    return mapOf(
        activeId to
            BtRegistrySlot(
                connected = rng.nextInt(4) == 0,
                acquiring = rng.nextBoolean(),
                registered = rng.nextBoolean(),
                autoReconnecting = rng.nextBoolean(),
            ),
    )
}

private fun stepTimeoutsAndErrors(
    machine: BluetoothHostPairingMachine,
    state: BtPairingState,
    step: Int,
    op: Int,
): BtPairingTransition =
    when (op) {
        14 -> machine.onRegistryError(state, "err-$step")
        15 ->
            machine.onConnectTimeout(
                state,
                state.activeConnId ?: "bt:other",
                BtPairingError(BtPairingErrorCode.CONNECT_TIMED_OUT, "Host"),
            )
        16 -> machine.onDiscoverabilityExpired(state, state.activeConnId ?: "pending:0")
        else -> machine.cancelActivePairing(state)
    }

private fun assertPairingInvariants(
    prev: BtPairingState,
    transition: BtPairingTransition,
    ctx: String,
) {
    val next = transition.state
    if (!next.open) {
        assertNull("$ctx closed activeConnId", next.activeConnId)
        assertFalse("$ctx closed scannerStarted", next.scannerStarted)
        assertNull("$ctx closed connectingHostName", next.connectingHostName)
    }
    if (next.open && next.step == BtPairingStep.PROFILE_PICKER) {
        assertFalse("$ctx step1 no scanner", next.scannerStarted)
    }
    if (next.gate != BtPairingGate.READY) {
        assertFalse("$ctx non-ready no scanner", next.scannerStarted)
    }
    if (prev.open && next == BtPairingState()) {
        assertFalse("$ctx reset implies closed", next.open)
        assertTrue("$ctx reset cancels timers", transition.effects.any { it is BtPairingEffect.CancelTimers })
    }
}

private fun btConnIdFor(mac: String): String = "bt:$mac"
