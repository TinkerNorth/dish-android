// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.fakes.FakeSatellitePairingPort
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.SatelliteRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SatellitePairingViewModelTest {
    private val server =
        DiscoveredServer(
            name = "Desk PC",
            ip = "192.168.1.42",
            udpPort = 9876,
            pairPort = 9443,
            httpPort = 9443,
            machineId = "desk-mid",
        )
    private val serverId = satelliteConnectionIdFor(server)

    private class SteppingClock(
        var nowMs: Long = 10_000L,
    ) {
        fun read(): Long = nowMs
    }

    private class ScriptedPins(
        private val pins: List<String>,
    ) {
        private var index = 0

        fun next(): String {
            val value = pins[index.coerceAtMost(pins.lastIndex)]
            index += 1
            return value
        }
    }

    @Test
    fun `openPairing starts Path B countdown and deduplicates repeat calls while window is active`() {
        val port = FakeSatellitePairingPort()
        val clock = SteppingClock(nowMs = 5_000L)
        val pins = ScriptedPins(listOf("1234", "5678"))
        val vm = SatellitePairingViewModel(port, clock::read, pins::next)

        vm.openPairing(server)
        val first = requireNotNull(vm.activePairing.value)
        assertEquals("1234", first.clientPin)
        assertEquals(125_000L, first.expiresAtElapsedMs)
        assertTrue(first.awaitingApproval)
        assertEquals(1, port.requestApprovalCalls.size)

        // Repeat call before expiry is a no-op.
        clock.nowMs = 60_000L
        vm.openPairing(server)
        assertEquals("1234", vm.activePairing.value?.clientPin)
        assertEquals(1, port.requestApprovalCalls.size)

        // Once expired, opening again starts a fresh countdown.
        clock.nowMs = 130_000L
        vm.openPairing(server)
        assertEquals("5678", vm.activePairing.value?.clientPin)
        assertEquals(250_000L, vm.activePairing.value?.expiresAtElapsedMs)
        assertEquals(2, port.requestApprovalCalls.size)
    }

    @Test
    fun `openPairingById resolves via port and returns false when server is unknown`() {
        val port = FakeSatellitePairingPort()
        port.serversById[serverId] = server
        val vm = SatellitePairingViewModel(port, SteppingClock()::read, ScriptedPins(listOf("4242"))::next)

        assertFalse(vm.openPairingById("missing"))
        assertTrue(vm.openPairingById(serverId))
        assertEquals(server, vm.activePairing.value?.server)
    }

    @Test
    fun `submitPin and Path A errors preserve Path B countdown while Path B terminal errors stop it`() {
        val port = FakeSatellitePairingPort()
        val vm = SatellitePairingViewModel(port, SteppingClock(1_000L)::read, ScriptedPins(listOf("4821"))::next)
        vm.openPairing(server)

        vm.submitPin("0000")
        assertTrue(vm.activePairing.value?.submittingPin == true)
        assertEquals(listOf(server to "0000"), port.pairWithPinCalls)

        vm.onPairingError("Wrong PIN", ConnectionError.PairingRefused("Wrong PIN"))
        val afterWrong = requireNotNull(vm.activePairing.value)
        assertFalse(afterWrong.submittingPin)
        assertEquals(1, afterWrong.wrongPinCount)
        assertTrue(afterWrong.awaitingApproval)
        assertEquals(121_000L, afterWrong.expiresAtElapsedMs)

        vm.onPairingError("Declined", ConnectionError.ApprovalDeclined)
        val afterDecline = requireNotNull(vm.activePairing.value)
        assertFalse(afterDecline.awaitingApproval)
        assertNull(afterDecline.expiresAtElapsedMs)
        assertEquals("Declined", afterDecline.errorMessage)
    }

    @Test
    fun `retryApproval mints a fresh distinct PIN and dismiss cancels active pairing`() {
        val port = FakeSatellitePairingPort()
        val clock = SteppingClock(2_000L)
        val vm = SatellitePairingViewModel(port, clock::read, ScriptedPins(listOf("1111", "1111", "9999"))::next)
        vm.openPairing(server)
        val firstPin = requireNotNull(vm.activePairing.value).clientPin

        clock.nowMs = 50_000L
        vm.retryApproval()
        val retried = requireNotNull(vm.activePairing.value)
        assertNotEquals(firstPin, retried.clientPin)
        assertEquals(170_000L, retried.expiresAtElapsedMs)
        assertEquals(2, port.requestApprovalCalls.size)

        vm.dismiss()
        assertNull(vm.activePairing.value)
        assertEquals(listOf(serverId), port.cancelPairingCalls)
    }

    @Test
    fun `dismissIfConnected clears state only when matching satellite reaches Connected`() {
        val port = FakeSatellitePairingPort()
        val vm = SatellitePairingViewModel(port, SteppingClock()::read, ScriptedPins(listOf("2222"))::next)
        vm.openPairing(server)

        val savedUi =
            ConnectionsUiState.Empty.copy(
                satelliteRows =
                    listOf(
                        SatelliteRow.Known(
                            ConnectionSummary(serverId, ConnectionKind.SATELLITE, "Desk", "", LinkState.Saved, emptyList()),
                        ),
                    ),
            )
        vm.dismissIfConnected(savedUi)
        assertEquals(server, vm.activePairing.value?.server)

        val connectedUi =
            ConnectionsUiState.Empty.copy(
                satelliteRows =
                    listOf(
                        SatelliteRow.Known(
                            ConnectionSummary(serverId, ConnectionKind.SATELLITE, "Desk", "", LinkState.Connected, emptyList()),
                        ),
                    ),
            )
        vm.dismissIfConnected(connectedUi)
        assertNull(vm.activePairing.value)
    }
}
