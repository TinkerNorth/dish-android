// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightPad
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HostTelemetryStoreTest {
    @Test
    fun `satelliteRttMsFromStats extracts rounded p50 milliseconds and ignores empty samples`() {
        assertNull(satelliteRttMsFromStats(DoubleArray(0)))
        assertNull(satelliteRttMsFromStats(DoubleArray(10)))
        assertEquals(4L, satelliteRttMsFromStats(doubleArrayOf(10.0, 0.0, 4200.0, 0.0, 9000.0, 0.0, 0.0, 0.0, 0.0, 0.0)))
        assertEquals(5L, satelliteRttMsFromStats(doubleArrayOf(10.0, 0.0, 4600.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)))
    }

    private class Harness(
        val satState: MutableStateFlow<SatelliteSessionState>,
        val satOccupancy: MutableStateFlow<SatelliteLiveOccupancy?>,
        val satSlots: MutableStateFlow<Map<String, SatelliteConnection.SlotBinding>>,
        val moonState: MutableStateFlow<MoonlightSessionState>,
        val moonPads: MutableStateFlow<Map<String, MoonlightPad>>,
        val controllerRepo: ControllerRepository,
        val store: HostTelemetryStore,
        var moonlightRtt: Long? = 14L,
    )

    private fun buildHarness(
        scope: kotlinx.coroutines.CoroutineScope,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): Harness {
        val satState = MutableStateFlow(SatelliteSessionState.Idle)
        val satOccupancy = MutableStateFlow<SatelliteLiveOccupancy?>(null)
        val initialFacts = SatelliteConnection.SessionFacts(maxControllers = 8, protocolVersion = 5)
        val satFacts = MutableStateFlow<SatelliteConnection.SessionFacts?>(initialFacts)
        val satSlots = MutableStateFlow<Map<String, SatelliteConnection.SlotBinding>>(emptyMap())
        val satConn =
            mockk<SatelliteConnection>(relaxed = true) {
                every { state } returns satState
                every { occupancy } returns satOccupancy
                every { sessionFacts } returns satFacts
                every { slots } returns satSlots
                every { handle } returns 42
            }
        val moonState = MutableStateFlow(MoonlightSessionState.Idle)
        val moonPads = MutableStateFlow<Map<String, MoonlightPad>>(emptyMap())
        val moonConn =
            mockk<MoonlightConnection>(relaxed = true) {
                every { state } returns moonState
                every { pads } returns moonPads
            }
        val satManager =
            mockk<SatelliteConnectionManager>(relaxed = true) {
                every { connections } returns MutableStateFlow(mapOf("sat:1" to satConn))
                every { linkDiagnostics } returns MutableStateFlow(mapOf("sat:1" to SatelliteLinkDiagnostics(retryAtMs = 55_000L)))
            }
        val moonManager =
            mockk<MoonlightConnectionManager>(relaxed = true) {
                every { connections } returns MutableStateFlow(mapOf("moonlight:uid:a" to moonConn))
            }
        val controllerRepo = mockk<ControllerRepository>(relaxed = true)
        every { controllerRepo.readSessionStats(42, any(), isNull()) } answers {
            val out = secondArg<DoubleArray>()
            out[0] = 5.0
            out[2] = 6400.0
            0
        }
        val store =
            HostTelemetryStore(
                satellite = satManager,
                moonlight = moonManager,
                controllerRepo = controllerRepo,
                scope = scope,
                computeDispatcher = dispatcher,
                pollIntervalMs = 1_000L,
            )
        val harness =
            Harness(
                satState = satState,
                satOccupancy = satOccupancy,
                satSlots = satSlots,
                moonState = moonState,
                moonPads = moonPads,
                controllerRepo = controllerRepo,
                store = store,
            )
        every { moonConn.controlRoundTripMs() } answers { harness.moonlightRtt }
        return harness
    }

    @Test
    fun `a refused binding leaves the PC slots to peers until its registration succeeds`() =
        runTest(StandardTestDispatcher()) {
            val h = buildHarness(backgroundScope, StandardTestDispatcher(testScheduler))
            val observed = mutableListOf<HostLiveTelemetry?>()
            backgroundScope.launch { h.store.telemetryFor("sat:1").collect(observed::add) }
            h.satState.value = SatelliteSessionState.Live
            h.satOccupancy.value = SatelliteLiveOccupancy(2, 0, true, false)
            val refused = SatelliteConnection.SlotBinding(0, 0, registered = false, lastApplyResult = "noSlots")
            h.satSlots.value = mapOf("phone" to refused)
            runCurrent()
            assertEquals(0, observed.last()?.ownSlots)
            assertEquals(2, observed.last()?.otherSlots)

            h.satSlots.value = mapOf("phone" to refused.copy(registered = true, lastApplyResult = "ok"))
            h.satOccupancy.value = SatelliteLiveOccupancy(3, 1, true, false)
            runCurrent()
            assertEquals(1, observed.last()?.ownSlots)
            assertEquals(2, observed.last()?.otherSlots)
        }

    @Test
    fun `publishes satellite and moonlight RTT, peer slots, maxSlots, and retryAtMs on demand and stops 5 s after unsubscribe`() =
        runTest(StandardTestDispatcher()) {
            val h = buildHarness(backgroundScope, StandardTestDispatcher(testScheduler))

            // Zero subscribers -> zero polling work.
            advanceTimeBy(10_000L)
            runCurrent()
            verify(exactly = 0) { h.controllerRepo.readSessionStats(any(), any(), any()) }

            val observedSat = mutableListOf<HostLiveTelemetry?>()
            val sub = backgroundScope.launch { h.store.telemetryFor("sat:1").collect(observedSat::add) }
            runCurrent()

            // Subscribed while Idle -> emits retryAtMs + maxSlots, zero native RTT polling.
            assertEquals(
                55_000L,
                h.store.telemetry.value["sat:1"]
                    ?.retryAtMs,
            )
            assertEquals(
                8,
                h.store.telemetry.value["sat:1"]
                    ?.maxSlots,
            )
            assertNull(
                h.store.telemetry.value["sat:1"]
                    ?.rttMs,
            )
            verify(exactly = 0) { h.controllerRepo.readSessionStats(any(), any(), any()) }

            // Going Live starts polling RTT for both Satellite and Moonlight.
            h.satState.value = SatelliteSessionState.Live
            h.satOccupancy.value =
                SatelliteLiveOccupancy(
                    totalActiveControllers = 3,
                    activeBitmap = 0b01,
                    vigemAvailable = true,
                    pointerRefused = false,
                )
            h.moonState.value = MoonlightSessionState.Live
            h.moonPads.value = mapOf("virtual" to MoonlightPad("virtual", 0, 0, 0, 0))
            runCurrent()

            val satLive = h.store.telemetry.value["sat:1"]
            assertEquals(6L, satLive?.rttMs)
            assertEquals(2, satLive?.otherSlots)
            assertEquals(8, satLive?.maxSlots)

            val moonLive = h.store.telemetry.value["moonlight:uid:a"]
            assertEquals(14L, moonLive?.rttMs)
            assertEquals(1, moonLive?.ownSlots)
            assertEquals(4, moonLive?.maxSlots)

            // Next tick picks up updated Moonlight RTT.
            h.moonlightRtt = 19L
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(
                19L,
                h.store.telemetry.value["moonlight:uid:a"]
                    ?.rttMs,
            )

            // Unsubscribe -> stops ticking after 5 s timeout.
            sub.cancel()
            runCurrent()
            advanceTimeBy(5_100L)
            runCurrent()
            io.mockk.clearMocks(h.controllerRepo, answers = false)
            advanceTimeBy(10_000L)
            runCurrent()
            verify(exactly = 0) { h.controllerRepo.readSessionStats(any(), any(), any()) }
        }

    @Test
    fun `publishes satellite ackBackendAvailable and ackActiveControllers across active, idle, and bus crash states`() =
        runTest(StandardTestDispatcher()) {
            val h = buildHarness(backgroundScope, StandardTestDispatcher(testScheduler))
            val sub = backgroundScope.launch { h.store.telemetryFor("sat:1").collect {} }
            h.satState.value = SatelliteSessionState.Live
            runCurrent()

            val preAck = h.store.telemetry.value["sat:1"]
            assertNull(preAck?.ackBackendAvailable)
            assertEquals(0, preAck?.ackActiveControllers)

            h.satOccupancy.value = SatelliteLiveOccupancy(3, 0b01, vigemAvailable = true, pointerRefused = false)
            runCurrent()
            val active = h.store.telemetry.value["sat:1"]
            assertEquals(true, active?.ackBackendAvailable)
            assertEquals(3, active?.ackActiveControllers)

            h.satOccupancy.value = SatelliteLiveOccupancy(0, 0, vigemAvailable = false, pointerRefused = false)
            runCurrent()
            val idle = h.store.telemetry.value["sat:1"]
            assertEquals(false, idle?.ackBackendAvailable)
            assertEquals(0, idle?.ackActiveControllers)

            h.satOccupancy.value = SatelliteLiveOccupancy(1, 0b01, vigemAvailable = false, pointerRefused = false)
            runCurrent()
            val busCrash = h.store.telemetry.value["sat:1"]
            assertEquals(false, busCrash?.ackBackendAvailable)
            assertEquals(1, busCrash?.ackActiveControllers)

            sub.cancel()
        }
}
