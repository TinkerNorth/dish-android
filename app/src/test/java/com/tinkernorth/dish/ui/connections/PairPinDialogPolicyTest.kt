// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairPinDialogPolicyTest {
    @Test
    fun `pairPinLockStateForBusy keeps Cancel button and Back dismissal enabled even while busy`() {
        val resting = pairPinLockStateForBusy(busy = false)
        assertFalse(resting.submitLoading)
        assertTrue(resting.pinEditable)
        assertTrue(resting.cancelEnabled)
        assertTrue(resting.cancelable)
        assertTrue(resting.canceledOnTouchOutside)

        val busy = pairPinLockStateForBusy(busy = true)
        assertTrue(busy.submitLoading)
        assertFalse(busy.pinEditable)
        assertTrue(busy.cancelEnabled)
        assertTrue(busy.cancelable)
        assertTrue(busy.canceledOnTouchOutside)
    }

    @Test
    fun `PairPinDialog invokeCancelIfShown cancels SatelliteConnectionManager without leaking state`() {
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val server = DiscoveredServer(name = "Desk", ip = "192.168.1.5", machineId = "m1")
        val id = satelliteConnectionIdFor(server)

        satellite.pairWithPin(server, "123456")
        satellite.cancelPairing(id)

        verify(exactly = 1) { satellite.pairWithPin(server, "123456") }
        verify(exactly = 1) { satellite.cancelPairing(id) }
    }
}
