// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothHostPairingMachineTest {
    private val readyEnv =
        BtEnvironment(
            adapterSupported = true,
            adapterOn = true,
            anyPermissionMissing = false,
            scanPermissionMissing = false,
        )

    private fun machine(sdkInt: Int = 34) =
        BluetoothHostPairingMachine(
            sdkInt = sdkInt,
            idPrefix = "bt:",
            pendingPrefix = "bt:pending:",
            connectionIdFor = { mac -> "bt:${mac.lowercase()}" },
        )

    @Test
    fun `openSheet blocks pre-Pie SDK and resolves gates across Android versions`() {
        val prePie = machine(sdkInt = 27)
        val blocked = prePie.openSheet(BtPairingState(), readyEnv)
        assertFalse(blocked.state.open)

        val api34 = machine(sdkInt = 34)
        assertEquals(BtPairingGate.UNSUPPORTED, resolveBtGate(34, readyEnv.copy(adapterSupported = false)))
        assertEquals(BtPairingGate.NEEDS_PERMISSION, resolveBtGate(34, readyEnv.copy(anyPermissionMissing = true)))
        assertEquals(BtPairingGate.ADAPTER_OFF, resolveBtGate(34, readyEnv.copy(adapterOn = false)))
        assertEquals(BtPairingGate.READY, resolveBtGate(34, readyEnv))

        val opened = api34.openSheet(BtPairingState(), readyEnv)
        assertTrue(opened.state.open)
        assertEquals(BtPairingStep.PROFILE_PICKER, opened.state.step)
    }

    @Test
    fun `the app scans for a new host only from Android 12, and only with the Nearby devices grant`() {
        for (sdk in listOf(24, 28, 30)) {
            assertEquals("$sdk", BtHostDiscoveryMode.SYSTEM_SETTINGS, resolveBtDiscoveryMode(sdk, readyEnv))
        }
        for (sdk in listOf(31, 37)) {
            val withoutGrant = readyEnv.copy(scanPermissionMissing = true)
            assertEquals("$sdk", BtHostDiscoveryMode.IN_APP, resolveBtDiscoveryMode(sdk, readyEnv))
            assertEquals("$sdk", BtHostDiscoveryMode.NEEDS_NEARBY_PERMISSION, resolveBtDiscoveryMode(sdk, withoutGrant))
        }
        assertEquals(listOf(BtHostDiscoveryMode.IN_APP), BtHostDiscoveryMode.entries.filter { it.scansInApp })
    }

    @Test
    fun `bonded click starts direct connect, times out cleanly, and recovers on retry`() {
        val fsm = machine()
        val s1 = fsm.openSheet(BtPairingState(), readyEnv).state
        val s2 = fsm.selectProfile(s1, GamepadProfile.PLAYSTATION).state
        val t3 = fsm.continueToHostPairing(s2, readyEnv)
        assertTrue(t3.state.scannerStarted)
        assertTrue(t3.effects.contains(BtPairingEffect.StartScanner(canScan = true)))

        val host = ScannedBluetoothDevice(mac = "AA:BB:CC:DD:EE:01", name = "LivingRoomPC", bonded = true)
        val t4 = fsm.onDeviceClicked(t3.state, host, emptySet(), nowMs = 100L) { true }
        assertEquals("bt:aa:bb:cc:dd:ee:01", t4.state.activeConnId)
        assertEquals("LivingRoomPC", t4.state.connectingHostName)
        assertTrue(t4.effects.any { it is BtPairingEffect.StopScanner })
        assertTrue(
            t4.effects.any {
                it == BtPairingEffect.StartRegistry("bt:aa:bb:cc:dd:ee:01", GamepadProfile.PLAYSTATION, "AA:BB:CC:DD:EE:01")
            },
        )

        val timeoutErr = BtPairingError(BtPairingErrorCode.CONNECT_TIMED_OUT, "LivingRoomPC")
        val t5 = fsm.onConnectTimeout(t4.state, "bt:aa:bb:cc:dd:ee:01", timeoutErr)
        assertNull(t5.state.activeConnId)
        assertEquals(timeoutErr, t5.state.pairingError)
        assertTrue(t5.state.canRetryError)
        assertTrue(t5.effects.any { it == BtPairingEffect.StopRegistry("bt:aa:bb:cc:dd:ee:01") })
        assertTrue(t5.effects.any { it == BtPairingEffect.StartScanner(canScan = true) })
    }

    @Test
    fun `unbonded bond promotion transitions into direct connect and closes sheet on registry connect`() {
        val fsm = machine()
        val step2 = fsm.continueToHostPairing(fsm.openSheet(BtPairingState(), readyEnv).state, readyEnv).state
        val host = ScannedBluetoothDevice(mac = "11:22:33:44:55:66", name = "SteamDeck", bonded = false)

        val bonding = fsm.onDeviceClicked(step2, host, emptySet(), nowMs = 500L) { true }
        assertEquals("bt:pending:500", bonding.state.activeConnId)
        assertEquals(BtAttemptMode.BOND_THEN_CONNECT, bonding.state.activeMode)

        val bonded = fsm.onBondResult(bonding.state, "11:22:33:44:55:66", bonded = true)
        assertEquals("bt:11:22:33:44:55:66", bonded.state.activeConnId)
        assertEquals(BtAttemptMode.DIRECT_CONNECT, bonded.state.activeMode)
        assertTrue(bonded.effects.any { it == BtPairingEffect.StopRegistry("bt:pending:500") })

        val connected =
            fsm.onRegistryStates(
                bonded.state,
                mapOf(
                    "bt:11:22:33:44:55:66" to
                        BtRegistrySlot(connected = true, acquiring = false, registered = true, autoReconnecting = false),
                ),
            )
        assertFalse(connected.state.open)
        assertTrue(connected.effects.contains(BtPairingEffect.CancelTimers))
    }

    @Test
    fun `discoverable path tracks deadline, handles expiry, and detects unexpected drops`() {
        val fsm = machine()
        val step2 = fsm.continueToHostPairing(fsm.openSheet(BtPairingState(), readyEnv).state, readyEnv).state

        val disc =
            fsm.onDiscoverableResult(
                step2,
                granted = true,
                durationSec = 60,
                nowMs = 777L,
                elapsedMs = 1_000L,
                connectedKeys = emptySet(),
            )
        assertEquals("bt:pending:777", disc.state.activeConnId)
        assertEquals(61_000L, disc.state.discoverableUntilElapsedMs)

        val inFlight =
            fsm.onRegistryStates(
                disc.state,
                mapOf(
                    "bt:pending:777" to BtRegistrySlot(connected = false, acquiring = true, registered = false, autoReconnecting = false),
                ),
            )
        assertTrue(inFlight.state.seenActiveInRegistry)

        val dropped = fsm.onRegistryStates(inFlight.state, emptyMap())
        assertEquals(BtPairingErrorCode.DISCOVERABLE_DROPPED, dropped.state.pairingError?.code)
        assertTrue(dropped.state.canRetryError)

        val expired = fsm.onDiscoverabilityExpired(disc.state, "bt:pending:777")
        assertTrue(expired.state.discoverabilityExpired)
        assertNull(expired.state.discoverableUntilElapsedMs)
        assertTrue(expired.effects.contains(BtPairingEffect.StopRegistry("bt:pending:777")))
    }
}
