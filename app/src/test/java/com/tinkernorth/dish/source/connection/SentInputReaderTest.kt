// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightPad
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SentInputReaderTest {
    private val hub = mockk<ConnectionCoordinator>()
    private val satellite = mockk<SatelliteConnectionManager>()
    private val bt = mockk<BluetoothGamepadRegistry>()
    private val moonlight = mockk<MoonlightConnectionManager>()
    private val controllers = mockk<ControllerRepository>()
    private val reader = SentInputReader(hub, satellite, bt, moonlight, controllers)

    private fun host(
        id: String,
        kind: ConnectionKind,
    ) = ConnectionSummary(id = id, kind = kind, label = id, detail = "", live = LinkState.Connected, boundSlotIds = emptyList())

    // Stubbed outside a mockk block, where get(...) would resolve to MockK's own dynamic call.
    @Before
    fun setUp() {
        every { hub.bindings } returns
            MutableStateFlow(mapOf(SATELLITE_SLOT to PC, BLUETOOTH_SLOT to CONSOLE, MOONLIGHT_SLOT to SUNSHINE, ORPHAN_SLOT to GONE))
        every { hub.summary(PC) } returns host(PC, ConnectionKind.SATELLITE)
        every { hub.summary(CONSOLE) } returns host(CONSOLE, ConnectionKind.BLUETOOTH)
        every { hub.summary(SUNSHINE) } returns host(SUNSHINE, ConnectionKind.MOONLIGHT)
        every { hub.summary(GONE) } returns null
        every { satellite.get(any()) } returns null
        every { moonlight.get(any()) } returns null
    }

    @Test
    fun `a satellite slot's count is its controller's on its session`() {
        val session =
            mockk<SatelliteConnection> {
                every { handle } returns HANDLE
                every { slots } returns
                    MutableStateFlow(
                        mapOf(
                            SATELLITE_SLOT to SatelliteConnection.SlotBinding(CONTROLLER, controllerType = 0, registered = true),
                        ),
                    )
            }
        every { satellite.get(PC) } returns session
        every { controllers.getSlotSendCount(HANDLE, CONTROLLER) } returns 41L

        assertEquals(mapOf(SATELLITE_SLOT to 41L), reader.countsFor(setOf(SATELLITE_SLOT)))
    }

    @Test
    fun `a satellite slot with no session yet has sent nothing`() {
        assertEquals(mapOf(SATELLITE_SLOT to 0L), reader.countsFor(setOf(SATELLITE_SLOT)))
    }

    @Test
    fun `a satellite slot its session has not registered has sent nothing`() {
        val session =
            mockk<SatelliteConnection> {
                every { handle } returns HANDLE
                every { slots } returns MutableStateFlow(emptyMap())
            }
        every { satellite.get(PC) } returns session

        assertEquals(mapOf(SATELLITE_SLOT to 0L), reader.countsFor(setOf(SATELLITE_SLOT)))
    }

    @Test
    fun `a Bluetooth slot's count is its host's, which carries one pad`() {
        every { bt.reportsSent(CONSOLE) } returns 7L

        assertEquals(mapOf(BLUETOOTH_SLOT to 7L), reader.countsFor(setOf(BLUETOOTH_SLOT)))
    }

    @Test
    fun `a Moonlight slot's count is its pad's on the session`() {
        val session =
            mockk<MoonlightConnection> {
                every { padFor(MOONLIGHT_SLOT) } returns mockk<MoonlightPad> { every { number } returns PAD_NUMBER }
                every { reportsSentFor(PAD_NUMBER) } returns 19L
            }
        every { moonlight.get(SUNSHINE) } returns session

        assertEquals(mapOf(MOONLIGHT_SLOT to 19L), reader.countsFor(setOf(MOONLIGHT_SLOT)))
    }

    @Test
    fun `a Moonlight slot whose pad was never announced has sent nothing`() {
        val session = mockk<MoonlightConnection> { every { padFor(MOONLIGHT_SLOT) } returns null }
        every { moonlight.get(SUNSHINE) } returns session

        assertEquals(mapOf(MOONLIGHT_SLOT to 0L), reader.countsFor(setOf(MOONLIGHT_SLOT)))
    }

    @Test
    fun `a slot bound to a host Dish no longer lists has sent nothing`() {
        assertEquals(mapOf(ORPHAN_SLOT to 0L), reader.countsFor(setOf(ORPHAN_SLOT)))
    }

    @Test
    fun `an unbound slot has sent nothing`() {
        assertEquals(mapOf(UNBOUND_SLOT to 0L), reader.countsFor(setOf(UNBOUND_SLOT)))
    }

    @Test
    fun `every slot asked about gets an answer of its own`() {
        every { bt.reportsSent(CONSOLE) } returns 7L

        assertEquals(mapOf(BLUETOOTH_SLOT to 7L, UNBOUND_SLOT to 0L), reader.countsFor(setOf(BLUETOOTH_SLOT, UNBOUND_SLOT)))
    }

    @Test
    fun `a count that rose since the last look is input that went out`() {
        assertTrue(hasSentInputSince(mapOf(SATELLITE_SLOT to 4L), mapOf(SATELLITE_SLOT to 5L)))
    }

    @Test
    fun `counts that stand still are no input`() {
        assertFalse(hasSentInputSince(mapOf(SATELLITE_SLOT to 5L), mapOf(SATELLITE_SLOT to 5L)))
    }

    @Test
    fun `a slot seen for the first time is no input until it sends again`() {
        assertFalse(hasSentInputSince(emptyMap(), mapOf(SATELLITE_SLOT to 5L)))
    }

    private companion object {
        const val PC = "sat:pc"
        const val CONSOLE = "bt:console"
        const val SUNSHINE = "moonlight:host"
        const val GONE = "sat:gone"
        const val SATELLITE_SLOT = "-1000"
        const val BLUETOOTH_SLOT = "-1001"
        const val MOONLIGHT_SLOT = "-1002"
        const val ORPHAN_SLOT = "-1003"
        const val UNBOUND_SLOT = "-1004"
        const val HANDLE = 9
        const val CONTROLLER = 2
        const val PAD_NUMBER = 1
    }
}
