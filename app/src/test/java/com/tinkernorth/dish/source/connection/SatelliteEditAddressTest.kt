// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostBackendStatus
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.LoopbackSatellite
import com.tinkernorth.dish.core.net.SatelliteHttpClient
import com.tinkernorth.dish.core.net.loopbackCertificate
import com.tinkernorth.dish.core.net.sha256FingerprintHex
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBtRepository
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.repository.RememberedSatelliteRepository
import com.tinkernorth.dish.repository.RememberedScreenAppsRepository
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.SatelliteAddressUpdateResult
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.SatelliteSharedKeyRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.tls.HeldCertificate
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

    private class RealPinStoreHarness {
        val satellites = linkedMapOf<String, RememberedSatellite>()
        val keys = linkedMapOf<String, String>()
        val pins = SatellitePinRepository(mapBackedPrefs().first)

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

        private val grantPrefs = mapBackedPrefs().first
        val store =
            ConnectionStore(
                satRepo,
                btRepo,
                keyRepo,
                pins,
                RememberedScreenGrantRepository(grantPrefs, Json),
                RememberedScreenAppsRepository(grantPrefs, Json),
            )
    }

    private fun fingerprintOf(held: HeldCertificate): String = sha256FingerprintHex(held.certificate.encoded)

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
        val h = RealPinStoreHarness()
        val satA = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
        val satB = RememberedSatellite("sat:m2", "PC B", "192.168.1.20", 9876, 9443, 9443, machineId = "m2")
        h.satellites[satA.id] = satA
        h.satellites[satB.id] = satB
        h.pins.pin("192.168.1.10", "fp-a")
        h.pins.pin("192.168.1.20", "fp-b")

        val result = h.store.updateSatelliteAddress(satA.id, "192.168.1.20", 9876, 9443, 9443)

        assertEquals(SatelliteAddressUpdateResult.AddressCollision, result)
        assertEquals("192.168.1.10", h.satellites[satA.id]?.ip)
        assertEquals("fp-a", h.pins.pinnedFingerprint("192.168.1.10"))
        assertEquals("fp-b", h.pins.pinnedFingerprint("192.168.1.20"))
    }

    @Test
    fun `ConnectionStore updateSatelliteAddress refuses conflicting target pin without mutating store or pins`() {
        val h = RealPinStoreHarness()
        val satA = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
        h.satellites[satA.id] = satA
        h.pins.pin("192.168.1.10", "fp-a")
        h.pins.pin("192.168.1.30", "fp-other")

        val result = h.store.updateSatelliteAddress(satA.id, "192.168.1.30", 9876, 9443, 9443)

        assertEquals(SatelliteAddressUpdateResult.PinMismatch, result)
        assertEquals("192.168.1.10", h.satellites[satA.id]?.ip)
        assertEquals("fp-other", h.pins.pinnedFingerprint("192.168.1.30"))
        assertEquals("fp-a", h.pins.pinnedFingerprint("192.168.1.10"))
        assertEquals(0, h.pins.drops("192.168.1.10"))
        assertEquals(0, h.pins.drops("192.168.1.30"))
    }

    @Test
    fun `updateRememberedAddress rejects conflicting existing target pin before probing without mutating pins`() =
        runTest {
            val h = RealPinStoreHarness()
            val sat = RememberedSatellite("sat:m1", "PC A", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.satellites[sat.id] = sat
            h.keys[sat.id] = "aa".repeat(32)
            h.pins.pin("192.168.1.10", "fp-old")
            h.pins.pin("192.168.1.99", "fp-other")
            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            val mgr = buildManager(this, h.store, discovery)

            val result = mgr.updateRememberedAddress(sat.id, "192.168.1.99", 9876, 9443, 9443)

            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.IdentityChanged), result)
            assertEquals("192.168.1.10", h.satellites[sat.id]?.ip)
            assertEquals("fp-old", h.pins.pinnedFingerprint("192.168.1.10"))
            assertEquals("fp-other", h.pins.pinnedFingerprint("192.168.1.99"))
            coVerify(exactly = 0) { discovery.probeServerCapabilities(any(), any(), any()) }
            coVerify(exactly = 0) { discovery.serverCapabilities(any(), any()) }
        }

    @Test
    fun `updateRememberedAddress rejects IPv6, non-private IP, and sibling collision before probing`() =
        runTest {
            val h = RealPinStoreHarness()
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
            coVerify(exactly = 0) { discovery.probeServerCapabilities(any(), any(), any()) }
        }

    @Test
    fun `updateRememberedAddress migrates legacy ip-port id, key, pin, and hostFacts, and invokes beforeReconnect`() =
        runTest {
            val h = RealPinStoreHarness()
            val oldServer = DiscoveredServer(name = "Legacy PC", ip = "192.168.1.10", udpPort = 9876, pairPort = 9443, httpPort = 9443)
            val oldId = satelliteConnectionIdFor(oldServer)
            h.satellites[oldId] = RememberedSatellite(oldId, "Legacy PC", "192.168.1.10", 9876, 9443, 9443, machineId = "")
            h.keys[oldId] = "bb".repeat(32)
            h.pins.pin("192.168.1.10", "fp-legacy")

            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            coEvery { discovery.probeServerCapabilities("192.168.1.50", 9444, "fp-legacy") } returns
                HttpReply(200, """{"protocolVersion":5,"maxControllers":16}""", null)
            coEvery { discovery.putSession(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                HttpReply(0, "", null)

            val hostFacts = buildHostFacts()
            hostFacts.features.setFeatures(
                oldId,
                HostFeatureSet.SATELLITE_DEFAULT.copy(
                    protocolVersion = 5,
                    backendStatus = HostBackendStatus(probedUnavailable = true, applyUnavailable = true),
                ),
            )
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
            assertEquals("fp-legacy", h.pins.pinnedFingerprint("192.168.1.50"))
            assertNull(h.pins.pinnedFingerprint("192.168.1.10"))
            assertEquals(listOf(oldId to expectedNewId), retargeted)
            assertEquals(5, hostFacts.features.featuresFor(expectedNewId)?.protocolVersion)
            assertFalse(hostFacts.features.featuresFor(expectedNewId)?.backendUnavailable == true)
            assertNull(hostFacts.features.featuresFor(oldId))
        }

    @Test
    fun `updateRememberedAddress clears stale backend unavailability on same-id address edit`() =
        runTest {
            val h = RealPinStoreHarness()
            val satId = satelliteConnectionIdFor(DiscoveredServer("Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1"))
            h.satellites[satId] = RememberedSatellite(satId, "Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.keys[satId] = "cc".repeat(32)
            h.pins.pin("192.168.1.10", "fp-m1")

            val discovery = mockk<DiscoveryGateway>(relaxed = true)
            coEvery { discovery.probeServerCapabilities("192.168.1.55", 9443, "fp-m1") } returns
                HttpReply(200, VALID_CAPS_BODY, null)
            coEvery { discovery.putSession(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                HttpReply(0, "", null)

            val hostFacts = buildHostFacts()
            hostFacts.features.setFeatures(
                satId,
                HostFeatureSet.SATELLITE_DEFAULT.copy(
                    protocolVersion = 5,
                    backendStatus = HostBackendStatus(probedUnavailable = true, applyUnavailable = true),
                ),
            )
            val mgr = buildManager(this, h.store, discovery, hostFacts)

            val result = mgr.updateRememberedAddress(satId, "192.168.1.55", 9876, 9443, 9443)

            assertEquals(ManualSatelliteConnectResult.Connected(satId), result)
            assertEquals(5, hostFacts.features.featuresFor(satId)?.protocolVersion)
            assertFalse(hostFacts.features.featuresFor(satId)?.backendUnavailable == true)
        }

    // ── Real SatellitePinRepository + Real TofuTrustManager + Real TLS loopback handshakes ──

    @Test
    fun `real TLS edit address rejects different-cert satellite at newIp with IdentityChanged without mutating pins or store`() =
        runTest {
            val h = RealPinStoreHarness()
            val pairedCert = loopbackCertificate()
            val impostorCert = loopbackCertificate()
            val oldPin = fingerprintOf(pairedCert)
            val satId = satelliteConnectionIdFor(DiscoveredServer("Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1"))
            val sat = RememberedSatellite(satId, "Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.satellites[sat.id] = sat
            h.keys[sat.id] = "aa".repeat(32)
            h.pins.pin("192.168.1.10", oldPin)

            val http = SatelliteHttpClient(h.pins)
            val gateway = DiscoveryGateway(mockk(relaxed = true), http, Dispatchers.IO)
            val mgr = buildManager(this, h.store, gateway, ioDispatcher = Dispatchers.IO)

            LoopbackSatellite(impostorCert, body = VALID_CAPS_BODY).use { impostor ->
                val result =
                    mgr.updateRememberedAddress(
                        connectionId = sat.id,
                        host = LoopbackSatellite.ADDRESS,
                        udpPort = 9876,
                        httpPort = impostor.port,
                        pairPort = impostor.port,
                    )

                assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.IdentityChanged), result)
                assertTrue("impostor must never receive HTTP request", impostor.requestLines.isEmpty())
                assertEquals("192.168.1.10", h.satellites[sat.id]?.ip)
                assertEquals(oldPin, h.pins.pinnedFingerprint("192.168.1.10"))
                assertNull(h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))
                assertEquals(0, h.pins.drops(LoopbackSatellite.ADDRESS))
                assertEquals(0, h.pins.drops("192.168.1.10"))
            }
        }

    @Test
    fun `real TLS non-satellite HTTPS 404 probe does not poison DroppedPins and subsequent real satellite succeeds`() =
        runTest {
            val h = RealPinStoreHarness()
            val webCert = loopbackCertificate()
            val satCert = loopbackCertificate()
            val satPin = fingerprintOf(satCert)
            // Unpinned satellite moving onto an IP that first serves a non-Satellite HTTPS 404,
            // then hosts a real Satellite: zero DroppedPins poisoning on the failed probe.
            val satId = satelliteConnectionIdFor(DiscoveredServer("Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1"))
            val sat = RememberedSatellite(satId, "Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.satellites[sat.id] = sat

            val http = SatelliteHttpClient(h.pins)
            val gateway = DiscoveryGateway(mockk(relaxed = true), http, Dispatchers.IO)
            val mgr = buildManager(this, h.store, gateway, ioDispatcher = Dispatchers.IO)

            LoopbackSatellite(webCert, body = "<html>404</html>", statusLine = "HTTP/1.1 404 Not Found").use { notSat ->
                val failed =
                    mgr.updateRememberedAddress(
                        connectionId = sat.id,
                        host = LoopbackSatellite.ADDRESS,
                        udpPort = 9876,
                        httpPort = notSat.port,
                        pairPort = notSat.port,
                    )

                assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), failed)
                assertEquals("192.168.1.10", h.satellites[sat.id]?.ip)
                assertNull(h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))
                assertEquals(0, h.pins.drops(LoopbackSatellite.ADDRESS))
            }

            // Now pin the paired cert on oldIp and probe a 404 presenting the same cert, followed
            // by the real Satellite presenting that same cert: still zero DroppedPins poisoning.
            h.pins.pin("192.168.1.10", satPin)
            h.keys[sat.id] = "cc".repeat(32)

            LoopbackSatellite(satCert, body = "<html>404</html>", statusLine = "HTTP/1.1 404 Not Found").use { wrongPort ->
                val failed =
                    mgr.updateRememberedAddress(
                        connectionId = sat.id,
                        host = LoopbackSatellite.ADDRESS,
                        udpPort = 9876,
                        httpPort = wrongPort.port,
                        pairPort = wrongPort.port,
                    )

                assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), failed)
                assertNull(h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))
                assertEquals(0, h.pins.drops(LoopbackSatellite.ADDRESS))
            }

            LoopbackSatellite(satCert, body = VALID_CAPS_BODY).use { realSat ->
                val ok =
                    mgr.updateRememberedAddress(
                        connectionId = sat.id,
                        host = LoopbackSatellite.ADDRESS,
                        udpPort = 9876,
                        httpPort = realSat.port,
                        pairPort = realSat.port,
                    )

                assertEquals(ManualSatelliteConnectResult.Connected(sat.id), ok)
                assertEquals(LoopbackSatellite.ADDRESS, h.satellites[sat.id]?.ip)
                assertEquals(satPin, h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))
                assertNull(h.pins.pinnedFingerprint("192.168.1.10"))
                assertEquals(200, http.getServerCapabilities(LoopbackSatellite.ADDRESS, realSat.port).status)
            }
        }

    @Test
    fun `real TLS paired satellite moving to a previously-forgotten IP succeeds when presenting oldPin`() =
        runTest {
            val h = RealPinStoreHarness()
            val oldForgottenCert = loopbackCertificate()
            val pairedCert = loopbackCertificate()
            val pairedPin = fingerprintOf(pairedCert)

            // Target IP previously held another host whose pin was forgotten (leaving DroppedPins).
            h.pins.pin(LoopbackSatellite.ADDRESS, fingerprintOf(oldForgottenCert))
            h.pins.forget(LoopbackSatellite.ADDRESS)
            assertEquals(1, h.pins.drops(LoopbackSatellite.ADDRESS))
            assertNull(h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))

            val satId = satelliteConnectionIdFor(DiscoveredServer("Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1"))
            val sat = RememberedSatellite(satId, "Den PC", "192.168.1.10", 9876, 9443, 9443, machineId = "m1")
            h.satellites[sat.id] = sat
            h.keys[sat.id] = "dd".repeat(32)
            h.pins.pin("192.168.1.10", pairedPin)

            val http = SatelliteHttpClient(h.pins)
            val gateway = DiscoveryGateway(mockk(relaxed = true), http, Dispatchers.IO)
            val mgr = buildManager(this, h.store, gateway, ioDispatcher = Dispatchers.IO)

            LoopbackSatellite(pairedCert, body = VALID_CAPS_BODY).use { movedSat ->
                val result =
                    mgr.updateRememberedAddress(
                        connectionId = sat.id,
                        host = LoopbackSatellite.ADDRESS,
                        udpPort = 9876,
                        httpPort = movedSat.port,
                        pairPort = movedSat.port,
                    )

                assertEquals(ManualSatelliteConnectResult.Connected(sat.id), result)
                assertEquals(LoopbackSatellite.ADDRESS, h.satellites[sat.id]?.ip)
                assertEquals(pairedPin, h.pins.pinnedFingerprint(LoopbackSatellite.ADDRESS))
                assertNull(h.pins.pinnedFingerprint("192.168.1.10"))
                // Standard LAST_PIN request now succeeds because pin(newIp, oldPin) overrides stale dropped[newIp].
                assertEquals(200, http.getServerCapabilities(LoopbackSatellite.ADDRESS, movedSat.port).status)
            }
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
        ioDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScope.testScheduler),
    ): SatelliteConnectionManager {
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
            ioDispatcher = ioDispatcher,
            capabilityProvider = Provider { composer },
            hostFacts = hostFacts,
        )
    }

    private companion object {
        const val VALID_CAPS_BODY = """{"protocolVersion":5,"maxControllers":16}"""
    }
}
