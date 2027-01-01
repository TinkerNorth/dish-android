// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import app.cash.turbine.test
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnection.SlotBinding
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightPad
import com.tinkernorth.dish.source.system.DishPresence
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PhysicalReachabilityTest {
    private fun device(id: Int) = PhysicalGamepadRegistry.Device(id, "Pad-$id")

    private fun summary(
        id: String,
        live: LinkState = LinkState.Connected,
        kind: ConnectionKind = ConnectionKind.SATELLITE,
    ) = ConnectionSummary(
        id = id,
        kind = kind,
        label = id,
        detail = "",
        live = live,
        boundSlotIds = emptyList(),
    )

    private fun slot(registered: Boolean) = SlotBinding(controllerIndex = 0, controllerType = 0, registered = registered)

    private fun connection(slots: StateFlow<Map<String, SlotBinding>>): SatelliteConnection {
        val conn = mockk<SatelliteConnection>()
        every { conn.slots } returns slots
        return conn
    }

    private fun pad() = MoonlightPad(slotId = "9", number = 0, emulatedType = XBOX, capabilities = 3, supportedButtons = 0xFFFF)

    private fun moonlightConnection(pads: StateFlow<Map<String, MoonlightPad>>): MoonlightConnection {
        val conn = mockk<MoonlightConnection>()
        every { conn.pads } returns pads
        every { conn.padFor("9") } answers { pads.value["9"] }
        return conn
    }

    private fun satelliteSinkFor(
        slotId: String,
        bindings: Map<String, String>,
        summariesById: Map<String, ConnectionSummary>,
        connections: Map<String, SatelliteConnection>,
    ): SatelliteConnection? = telemetrySinkFor(slotId, bindings, summariesById, connections) as? SatelliteConnection

    @Test
    fun `satelliteSinkFor returns the connection for a bound, connected, registered slot`() {
        val conn = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
        assertSame(
            conn,
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "c"),
                summariesById = mapOf("c" to summary("c")),
                connections = mapOf("c" to conn),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null for an unbound pad`() {
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = emptyMap(),
                summariesById = mapOf("c" to summary("c")),
                connections = emptyMap(),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null for a Bluetooth-bound pad, no motion or battery channel`() {
        val conn = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "c"),
                summariesById = mapOf("c" to summary("c", kind = ConnectionKind.BLUETOOTH)),
                connections = mapOf("c" to conn),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null for a moonlight-bound pad`() {
        // A satellite connection under the same id with the slot registered: only the summary's
        // kind keeps it from being taken for the Moonlight pad's sink.
        val sameIdSatellite = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "m"),
                summariesById = mapOf("m" to summary("m", kind = ConnectionKind.MOONLIGHT)),
                connections = mapOf("m" to sameIdSatellite),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null while the satellite is still CONNECTING`() {
        val conn = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "c"),
                summariesById = mapOf("c" to summary("c", live = LinkState.Connecting)),
                connections = mapOf("c" to conn),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null until the slot has registered`() {
        val conn = connection(MutableStateFlow(mapOf("9" to slot(registered = false))))
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "c"),
                summariesById = mapOf("c" to summary("c")),
                connections = mapOf("c" to conn),
            ),
        )
    }

    @Test
    fun `satelliteSinkFor is null when the connection object is gone`() {
        assertNull(
            satelliteSinkFor(
                slotId = "9",
                bindings = mapOf("9" to "c"),
                summariesById = mapOf("c" to summary("c")),
                connections = emptyMap(),
            ),
        )
    }

    @Test
    fun `reachableSinks keeps only the reachable pads`() {
        val reachableConn = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
        val resolved =
            reachableSinks(
                deviceIds = setOf(9, 11),
                bindings = mapOf("9" to "c"),
                summaries = listOf(summary("c")),
                connections = mapOf("c" to reachableConn),
            )
        assertEquals(mapOf("9" to reachableConn), resolved)
    }

    @Test
    fun `on screen every pad is able to report`() {
        assertEquals(setOf(9, DIRECT_PAD), padsAbleToReport(setOf(9, DIRECT_PAD), DishPresence.ON_SCREEN))
    }

    @Test
    fun `in a tile only a Direct pad is able to report`() {
        assertEquals(setOf(DIRECT_PAD), padsAbleToReport(setOf(9, DIRECT_PAD), DishPresence.TILE))
    }

    @Test
    fun `off screen only a Direct pad is able to report`() {
        assertEquals(setOf(DIRECT_PAD), padsAbleToReport(setOf(9, DIRECT_PAD), DishPresence.OFF_SCREEN))
    }

    @Test
    fun `reachableSlots drops a pad the window feeds while Dish is a tile and brings it back with the screen`() =
        runTest {
            val conn = connection(MutableStateFlow(mapOf("9" to slot(registered = true))))
            val devices = MutableStateFlow(mapOf(9 to device(9)))
            val bindings = MutableStateFlow(mapOf("9" to "c"))
            val summaries = MutableStateFlow(listOf(summary("c")))
            val connections = MutableStateFlow(mapOf("c" to conn))
            val presence = MutableStateFlow(DishPresence.ON_SCREEN)

            reachableSlots(devices, bindings, summaries, connections, presence = presence)
                .test {
                    assertEquals(mapOf("9" to conn), awaitItem())

                    presence.value = DishPresence.TILE
                    assertEquals(emptyMap<String, SatelliteConnection>(), awaitItem())

                    presence.value = DishPresence.ON_SCREEN
                    assertEquals(mapOf("9" to conn), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
        }

    @Test
    fun `reachableSlots re-emits when a slot flips registered with no other change`() =
        runTest {
            val slots = MutableStateFlow(mapOf("9" to slot(registered = false)))
            val conn = connection(slots)
            val devices = MutableStateFlow(mapOf(9 to device(9)))
            val bindings = MutableStateFlow(mapOf("9" to "c"))
            val summaries = MutableStateFlow(listOf(summary("c")))
            val connections = MutableStateFlow(mapOf("c" to conn))

            reachableSlots(devices, bindings, summaries, connections)
                .test {
                    assertEquals(emptyMap<String, SatelliteConnection>(), awaitItem())

                    slots.value = mapOf("9" to slot(registered = true))

                    assertEquals(mapOf("9" to conn), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
        }

    @Test
    fun `reachableSlots drops a pad when its satellite disconnects`() =
        runTest {
            val slots = MutableStateFlow(mapOf("9" to slot(registered = true)))
            val conn = connection(slots)
            val devices = MutableStateFlow(mapOf(9 to device(9)))
            val bindings = MutableStateFlow(mapOf("9" to "c"))
            val summaries = MutableStateFlow(listOf(summary("c")))
            val connections = MutableStateFlow(mapOf("c" to conn))

            reachableSlots(devices, bindings, summaries, connections)
                .test {
                    assertEquals(mapOf("9" to conn), awaitItem())
                    summaries.value = listOf(summary("c", live = LinkState.Connecting))
                    assertEquals(emptyMap<String, SatelliteConnection>(), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
        }

    @Test
    fun `reachableSlots emits an empty map and does not hang when there are no connections`() =
        runTest {
            // Empty connections must still emit; bare combine over zero flows would stall.
            val devices = MutableStateFlow(mapOf(9 to device(9)))
            val bindings = MutableStateFlow<Map<String, String>>(emptyMap())
            val summaries = MutableStateFlow<List<ConnectionSummary>>(emptyList())
            val connections = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())

            reachableSlots(devices, bindings, summaries, connections)
                .test {
                    assertEquals(emptyMap<String, SatelliteConnection>(), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
        }

    @Test
    fun `reachableSlots re-emits when a moonlight pad is announced with no other change`() =
        runTest {
            val pads = MutableStateFlow<Map<String, MoonlightPad>>(emptyMap())
            val conn = moonlightConnection(pads)
            val devices = MutableStateFlow(mapOf(9 to device(9)))
            val bindings = MutableStateFlow(mapOf("9" to "m"))
            val summaries = MutableStateFlow(listOf(summary("m", kind = ConnectionKind.MOONLIGHT)))
            val moonlightConnections = MutableStateFlow(mapOf("m" to conn))

            reachableSlots(devices, bindings, summaries, flowOf(emptyMap()), moonlightConnections)
                .test {
                    assertEquals(emptyMap<String, MoonlightConnection>(), awaitItem())

                    pads.value = mapOf("9" to pad())

                    assertEquals(mapOf("9" to conn), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
        }

    @Test
    fun `telemetrySinkFor resolves a moonlight-bound slot to its live connection`() {
        val conn = moonlightConnection(MutableStateFlow(mapOf("9" to pad())))
        assertSame(
            conn,
            telemetrySinkFor(
                slotId = "9",
                bindings = mapOf("9" to "m"),
                summariesById = mapOf("m" to summary("m", kind = ConnectionKind.MOONLIGHT)),
                connections = emptyMap(),
                moonlightConnections = mapOf("m" to conn),
            ),
        )
    }

    @Test
    fun `telemetrySinkFor is null for a moonlight slot whose pad was never announced`() {
        val conn = moonlightConnection(MutableStateFlow(emptyMap()))
        assertNull(
            telemetrySinkFor(
                slotId = "9",
                bindings = mapOf("9" to "m"),
                summariesById = mapOf("m" to summary("m", kind = ConnectionKind.MOONLIGHT)),
                connections = emptyMap(),
                moonlightConnections = mapOf("m" to conn),
            ),
        )
    }

    @Test
    fun `telemetrySinkFor is null for a moonlight link that is not connected`() {
        val conn = moonlightConnection(MutableStateFlow(mapOf("9" to pad())))
        assertNull(
            telemetrySinkFor(
                slotId = "9",
                bindings = mapOf("9" to "m"),
                summariesById = mapOf("m" to summary("m", kind = ConnectionKind.MOONLIGHT, live = LinkState.Connecting)),
                connections = emptyMap(),
                moonlightConnections = mapOf("m" to conn),
            ),
        )
    }

    @Test
    fun `telemetrySinkFor never yields a telemetry lane for a bluetooth binding`() {
        assertNull(
            telemetrySinkFor(
                slotId = "9",
                bindings = mapOf("9" to "b"),
                summariesById = mapOf("b" to summary("b", kind = ConnectionKind.BLUETOOTH)),
                connections = emptyMap(),
                moonlightConnections = emptyMap(),
            ),
        )
    }

    private companion object {
        const val DIRECT_PAD = -1000
    }
}
