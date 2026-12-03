// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.jni.ControllerRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class HeartbeatReaderTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val hub = mockk<ConnectionCoordinator>()
    private val satellite = mockk<SatelliteConnectionManager>()
    private val controllers = mockk<ControllerRepository>()
    private val reader = HeartbeatReader(hub, satellite, controllers, json)

    private fun session(handle: Int) = mockk<SatelliteConnection> { every { this@mockk.handle } returns handle }

    // Stubbed outside a mockk block, where get(...) would resolve to MockK's own dynamic call.
    @Before
    fun setUp() {
        every { hub.bindings } returns
            MutableStateFlow(mapOf(FIRST_SLOT to PC, SECOND_SLOT to PC, CONSOLE_SLOT to CONSOLE, DEN_SLOT to DEN))
        every { satellite.get(any()) } returns null
    }

    @Test
    fun `the native statistics give the checks sent and answered`() {
        assertEquals(HeartbeatCount(HANDLE, sent = 42, answered = 40), heartbeatCountOf(json, HANDLE, STATS))
    }

    @Test
    fun `a session that is gone answers with nothing, which is no count`() {
        assertNull(heartbeatCountOf(json, HANDLE, ""))
    }

    @Test
    fun `statistics without the tallies are no count`() {
        assertNull(heartbeatCountOf(json, HANDLE, """{"rtt_us":{"samples":0}}"""))
    }

    @Test
    fun `a satellite link's count is its session's, named by the session it was read from`() {
        every { satellite.get(PC) } returns session(HANDLE)
        every { controllers.sessionStatsJson(HANDLE) } returns STATS

        assertEquals(mapOf(PC to HeartbeatCount(HANDLE, sent = 42, answered = 40)), reader.countsFor(setOf(FIRST_SLOT)))
    }

    @Test
    fun `two slots on one link are one count`() {
        every { satellite.get(PC) } returns session(HANDLE)
        every { controllers.sessionStatsJson(HANDLE) } returns STATS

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
        every { controllers.sessionStatsJson(CLOSED_HANDLE) } returns ""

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
        const val STATS = """{"rtt_recent_us":[],"rtt_us":{"samples":0},"pings":42,"acks":40,"missed":1}"""
    }
}
