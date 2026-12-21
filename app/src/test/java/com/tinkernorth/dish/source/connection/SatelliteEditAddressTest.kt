// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBtRepository
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.repository.RememberedSatelliteRepository
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.SatelliteSharedKeyRepository
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteEditAddressTest {
    private val json = Json { ignoreUnknownKeys = true }

    private class FakeStoreHarness {
        val satellites = linkedMapOf<String, RememberedSatellite>()
        val keys = linkedMapOf<String, String>()
        val pins = linkedMapOf<String, String>()

        private val satRepo =
            mockk<RememberedSatelliteRepository>(relaxed = true).also { repo ->
                every { repo.all() } answers { satellites.values.toList() }
                every { repo.get(any()) } answers { satellites[firstArg()] }
                every { repo.put(any()) } answers {
                    val row = firstArg<RememberedSatellite>()
                    satellites[row.id] = row
                }
                every { repo.remove(any()) } answers { satellites.remove(firstArg<String>()) }
                every { repo.entries } returns MutableStateFlow(emptyList())
            }
        private val btRepo =
            mockk<RememberedBtRepository>(relaxed = true).also { repo ->
                every { repo.entries } returns MutableStateFlow(emptyList())
            }
        private val keyRepo =
            mockk<SatelliteSharedKeyRepository>(relaxed = true).also { repo ->
                every { repo.get(any()) } answers { keys[firstArg()] }
                every { repo.put(any(), any()) } answers { keys[firstArg()] = secondArg() }
                every { repo.remove(any()) } answers { keys.remove(firstArg<String>()) }
            }
        private val pinRepo =
            mockk<SatellitePinRepository>(relaxed = true).also { repo ->
                every { repo.pinnedFingerprint(any()) } answers { pins[firstArg()] }
                every { repo.pin(any(), any()) } answers { pins[firstArg()] = secondArg() }
                every { repo.forget(any()) } answers { pins.remove(firstArg<String>()) }
            }

        val store = ConnectionStore(satRepo, btRepo, keyRepo, pinRepo)
    }

    @Test
    fun `isValidSatelliteCapabilitiesReply rejects empty JSON, random JSON, and HTML 404 while accepting real caps`() {
        assertFalse(isValidSatelliteCapabilitiesReply(HttpReply(200, "{}", null), json))
        assertFalse(isValidSatelliteCapabilitiesReply(HttpReply(200, """{"status":"ok"}""", null), json))
        assertFalse(isValidSatelliteCapabilitiesReply(HttpReply(404, "<html>404 Not Found</html>", null), json))
        assertFalse(isValidSatelliteCapabilitiesReply(HttpReply(200, """{"protocolVersion":5}""", null, pinMismatch = true), json))
        assertTrue(isValidSatelliteCapabilitiesReply(HttpReply(200, """{"protocolVersion":5,"maxControllers":16}""", null), json))
    }

    @Test
    fun `isValidSatelliteCatalogReply requires non-empty controllerTypes`() {
        assertFalse(isValidSatelliteCatalogReply(HttpReply(200, "{}", null), json))
        assertFalse(isValidSatelliteCatalogReply(HttpReply(200, """{"controllerTypes":[]}""", null), json))
        assertTrue(
            isValidSatelliteCatalogReply(
                HttpReply(200, """{"controllerTypes":[{"id":0,"slug":"xbox360","name":"Xbox 360"}]}""", null),
                json,
            ),
        )
    }

    @Test
    fun `ConnectionStore updateSatelliteAddress rejects sibling collision without touching store or pins`() {
        val h = FakeStoreHarness()
        val satA = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
        val satB = RememberedSatellite("sat:m2", "PC B", "192.168.1.20", 9876, 9443, 9443, machineId = "m2")
        h.satellites[satA.id] = satA
        h.satellites[satB.id] = satB
        h.pins["192.168.1.10"] = "fp-a"
        h.pins["192.168.1.20"] = "fp-b"

        val updated = h.store.updateSatelliteAddress(satA.id, "192.168.1.20", 9876, 9443, 9443)

        assertNull(updated)
        assertEquals("192.168.1.10", h.satellites[satA.id]?.ip)
        assertEquals("fp-a", h.pins["192.168.1.10"])
        assertEquals("fp-b", h.pins["192.168.1.20"])
    }

    @Test
    fun `ConnectionStore updateSatelliteAddress preserves conflicting target pin and oldIp pin when pins differ`() {
        val h = FakeStoreHarness()
        val satA = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
        h.satellites[satA.id] = satA
        h.pins["192.168.1.10"] = "fp-a"
        h.pins["192.168.1.30"] = "fp-other"

        val updated = h.store.updateSatelliteAddress(satA.id, "192.168.1.30", 9876, 9443, 9443)

        assertNotNull(updated)
        assertEquals("fp-other", h.pins["192.168.1.30"])
        assertEquals("fp-a", h.pins["192.168.1.10"])
    }

    @Test
    fun `updateRememberedAddress rejects HTML 404 and empty JSON probes and cleans stray probe pin without touching old pin`() =
        runTest {
            val h = FakeStoreHarness()
            val sat = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.satellites[sat.id] = sat
            h.keys[sat.id] = "aa".repeat(32)
            h.pins["192.168.1.10"] = "fp-old"
            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            coEvery { discovery.serverCapabilities("192.168.1.99", 9443) } answers {
                h.pins["192.168.1.99"] = "fp-stray-web"
                HttpReply(200, "{}", null)
            }
            val mgr = buildManager(this, h.store, discovery)

            val emptyResult = mgr.updateRememberedAddress(sat.id, "192.168.1.99", 9876, 9443, 9443)
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), emptyResult)
            assertEquals("192.168.1.10", h.satellites[sat.id]?.ip)
            assertEquals("fp-old", h.pins["192.168.1.10"])
            assertNull(h.pins["192.168.1.99"])

            coEvery { discovery.serverCapabilities("192.168.1.98", 9443) } returns HttpReply(404, "<html>404</html>", null)
            coEvery { discovery.catalog("192.168.1.98", 9443, any(), any()) } returns HttpReply(404, "<html>404</html>", null)
            val htmlResult = mgr.updateRememberedAddress(sat.id, "192.168.1.98", 9876, 9443, 9443)
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), htmlResult)
            assertEquals("192.168.1.10", h.satellites[sat.id]?.ip)
        }

    @Test
    fun `updateRememberedAddress rejects IPv6, non-private IP, and sibling collision before probing`() =
        runTest {
            val h = FakeStoreHarness()
            val satA = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            val satB = RememberedSatellite("sat:m2", "PC B", "192.168.1.20", 9876, 9443, 9443, machineId = "m2")
            h.satellites[satA.id] = satA
            h.satellites[satB.id] = satB
            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            val mgr = buildManager(this, h.store, discovery)

            assertEquals(
                ManualSatelliteConnectResult.Failed(ConnectionError.Ipv6Unsupported),
                mgr.updateRememberedAddress(satA.id, "fd00::1", 9876, 9443, 9443),
            )
            assertEquals(
                ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable),
                mgr.updateRememberedAddress(satA.id, "8.8.8.8", 9876, 9443, 9443),
            )
            assertEquals(
                ManualSatelliteConnectResult.Failed(ConnectionError.AddressAlreadyInUse),
                mgr.updateRememberedAddress(satA.id, "192.168.1.20", 9876, 9443, 9443),
            )
            coVerify(exactly = 0) { discovery.serverCapabilities(any(), any()) }
        }

    @Test
    fun `updateRememberedAddress migrates legacy ip-port id, key, pin, and hostFacts, and invokes beforeReconnect`() =
        runTest {
            val h = FakeStoreHarness()
            val oldServer = DiscoveredServer(name = "Legacy PC", ip = "192.168.1.10", udpPort = 9876, pairPort = 9443, httpPort = 9443)
            val oldId = satelliteConnectionIdFor(oldServer)
            h.satellites[oldId] = RememberedSatellite(oldId, "Legacy PC", "192.168.1.10", 9876, 9443, 9443, machineId = "")
            h.keys[oldId] = "bb".repeat(32)
            h.pins["192.168.1.10"] = "fp-legacy"

            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            coEvery { discovery.serverCapabilities("192.168.1.50", 9444) } returns
                HttpReply(200, """{"protocolVersion":5,"maxControllers":16}""", null)
            coEvery { discovery.putSession(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                HttpReply(0, "", null)

            val hostFacts = buildHostFacts()
            hostFacts.features.noteProtocolVersion(oldId, 5)
            val mgr = buildManager(this, h.store, discovery, hostFacts)
            val retargeted = mutableListOf<Pair<String, String>>()

            val result =
                mgr.updateRememberedAddress(
                    connectionId = oldId,
                    host = "192.168.1.50",
                    udpPort = 9877,
                    httpPort = 9444,
                    pairPort = 9444,
                    beforeReconnect = { from, to -> retargeted += from to to },
                )

            val expectedNewId =
                satelliteConnectionIdFor(
                    DiscoveredServer("Legacy PC", "192.168.1.50", udpPort = 9877, pairPort = 9444, httpPort = 9444),
                )
            assertEquals(ManualSatelliteConnectResult.Connected(expectedNewId), result)
            assertNull(h.satellites[oldId])
            assertNotNull(h.satellites[expectedNewId])
            assertNull(h.keys[oldId])
            assertEquals("bb".repeat(32), h.keys[expectedNewId])
            assertEquals("fp-legacy", h.pins["192.168.1.50"])
            assertNull(h.pins["192.168.1.10"])
            assertEquals(listOf(oldId to expectedNewId), retargeted)
            assertEquals(5, hostFacts.features.featuresFor(expectedNewId)?.protocolVersion)
            assertNull(hostFacts.features.featuresFor(oldId))
        }

    private fun buildHostFacts(): SatelliteHostFacts =
        SatelliteHostFacts(
            features = SatelliteHostFeaturesStore(),
            runtime = SatelliteHostRuntimeStore(),
            motionBackend = SatelliteMotionBackendStatusStore(),
            catalog = mockk<SatelliteCatalogRepository>(relaxed = true),
            capabilities = mockk<SatelliteCapabilitiesRepository>(relaxed = true),
        )

    private fun buildManager(
        testScope: TestScope,
        store: ConnectionStore,
        discovery: DiscoveryGateway,
        hostFacts: SatelliteHostFacts = buildHostFacts(),
    ): SatelliteConnectionManager {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        val context = mockk<Context>(relaxed = true)
        val composer =
            mockk<CapabilityComposer>(relaxed = true).apply {
                every { wireProjection } returns MutableStateFlow(emptyMap())
            }
        return SatelliteConnectionManager(
            context = context,
            scope = testScope.backgroundScope,
            discoveryRepo = discovery,
            controllerRepo = mockk<ControllerRepository>(relaxed = true),
            store = store,
            json = json,
            ioDispatcher = dispatcher,
            capabilityProvider = Provider { composer },
            hostFacts = hostFacts,
        )
    }
}
