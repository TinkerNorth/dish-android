// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.jni.ControllerRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class HeartbeatReaderTest {
    private val hub = mockk<ConnectionCoordinator>()
    private val satellite = mockk<SatelliteConnectionManager>()
    private val controllers = mockk<ControllerRepository>()
    private val reader = HeartbeatReader(hub, satellite, controllers)

    private fun session(handle: Int) = mockk<SatelliteConnection> { every { this@mockk.handle } returns handle }

    private fun stubStats(
        handle: Int,
        pings: Double,
        acks: Double,
    ) {
        every { controllers.readSessionStats(handle, any(), isNull()) } answers {
            val out = secondArg<DoubleArray>()
            out[7] = pings
            out[8] = acks
            out[9] = 1.0
            0
        }
    }

    // Stubbed outside a mockk block, where get(...) would resolve to MockK's own dynamic call.
    @Before
    fun setUp() {
        every { hub.bindings } returns
            MutableStateFlow(mapOf(FIRST_SLOT to PC, SECOND_SLOT to PC, CONSOLE_SLOT to CONSOLE, DEN_SLOT to DEN))
        every { satellite.get(any()) } returns null
    }

    @Test
    fun `the native statistics give the checks sent and answered`() {
        val summary =
            DoubleArray(10).also {
                it[7] = 42.0
                it[8] = 40.0
            }
        assertEquals(HeartbeatCount(HANDLE, sent = 42, answered = 40), heartbeatCountFromStats(HANDLE, summary))
    }

    @Test
    fun `a short stats array is no count`() {
        assertNull(heartbeatCountFromStats(HANDLE, DoubleArray(3)))
    }

    @Test
    fun `a satellite link's count is its session's, named by the session it was read from`() {
        every { satellite.get(PC) } returns session(HANDLE)
        stubStats(HANDLE, pings = 42.0, acks = 40.0)

        assertEquals(mapOf(PC to HeartbeatCount(HANDLE, sent = 42, answered = 40)), reader.countsFor(setOf(FIRST_SLOT)))
    }

    @Test
    fun `two slots on one link are one count`() {
        every { satellite.get(PC) } returns session(HANDLE)
        stubStats(HANDLE, pings = 42.0, acks = 40.0)

        assertEquals(setOf(PC), reader.countsFor(setOf(FIRST_SLOT, SECOND_SLOT)).keys)
    }

    @Test
    fun `a host that is not a satellite has no heartbeat of Dish's to count`() {
        assertEquals(emptyMap<String, HeartbeatCount>(), reader.countsFor(setOf(CONSOLE_SLOT)))
    }

    @Test
    fun `a slot bound to nothing is no link`() {
        assertEquals(emptyMap<String, HeartbeatCount>(), reader.countsFor(setOf(UNBOUND_SLOT)))
    }

    @Test
    fun `a link whose session has closed is left out`() {
        every { satellite.get(DEN) } returns session(CLOSED_HANDLE)
        every { controllers.readSessionStats(CLOSED_HANDLE, any(), isNull()) } returns -1

        assertEquals(emptyMap<String, HeartbeatCount>(), reader.countsFor(setOf(DEN_SLOT)))
    }

    private companion object {
        const val PC = "sat:pc"
        const val DEN = "sat:den"
        const val CONSOLE = "bt:console"
        const val FIRST_SLOT = "-1000"
        const val SECOND_SLOT = "-1001"
        const val CONSOLE_SLOT = "-1002"
        const val DEN_SLOT = "-1003"
        const val UNBOUND_SLOT = "-1004"
        const val HANDLE = 3
        const val CLOSED_HANDLE = -1
    }
}
