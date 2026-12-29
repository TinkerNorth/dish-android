// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.sha256FingerprintHex
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A satellite's pin is filed under its address, the one key a Forget drops and an address change
// moves. Over a real TLS handshake with a satellite on loopback.
class SatelliteAddressPinTest {
    private val held = loopbackCertificate()
    private val satellite = LoopbackSatellite(held)
    private val pins = SatellitePinRepository(mapBackedPrefs().first)
    private val gateway = DiscoveryGateway(mockk(relaxed = true), SatelliteHttpClient(pins), Dispatchers.IO)
    private val server =
        DiscoveredServer(
            name = "Pc",
            ip = LoopbackSatellite.ADDRESS,
            udpPort = UDP_PORT,
            httpPort = satellite.port,
            machineId = "m1",
        )

    @After
    fun close() {
        satellite.close()
    }

    @Test
    fun `a capabilities read files the satellite's pin under its address, never under its id`() =
        runTest {
            val capabilities =
                SatelliteCapabilitiesRepository(
                    gateway,
                    Json { ignoreUnknownKeys = true },
                    SatelliteHostFeaturesStore(),
                    SatelliteHostRuntimeStore(),
                )

            capabilities.refresh(server, satelliteConnectionIdFor(server))

            assertEquals(listOf("GET /api/server/capabilities HTTP/1.1"), satellite.requestLines)
            assertEquals(sha256FingerprintHex(held.certificate.encoded), pins.pinnedFingerprint(server.ip))
            assertNull(pins.pinnedFingerprint(satelliteConnectionIdFor(server)))
        }

    private companion object {
        const val UDP_PORT = 9876
    }
}
