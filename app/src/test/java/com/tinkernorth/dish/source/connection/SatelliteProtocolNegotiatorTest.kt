// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SatelliteProtocolNegotiatorTest {
    private val gateway: DiscoveryGateway = mockk(relaxed = true)
    private val json = Json { ignoreUnknownKeys = true }
    private val featuresStore = SatelliteHostFeaturesStore()
    private val hostFacts =
        SatelliteHostFacts(
            features = featuresStore,
            runtime = SatelliteHostRuntimeStore(),
            motionBackend = SatelliteMotionBackendStatusStore(),
            catalog = mockk<SatelliteCatalogRepository>(relaxed = true),
            capabilities = mockk<SatelliteCapabilitiesRepository>(relaxed = true),
        )
    private val identity: SatelliteDeviceIdentity =
        mockk {
            every { deviceId } returns "dev-1"
            every { deviceName } returns "Pixel"
        }
    private val negotiator = SatelliteProtocolNegotiator(gateway, json, hostFacts, identity)
    private val server = DiscoveredServer(name = "Desk", ip = "10.0.0.5", udpPort = 9876, pairPort = 9443, httpPort = 9443)

    @Test
    fun `noteNegotiated lowers monotonically and ignores higher sibling writes until forget`() {
        negotiator.noteNegotiated("sat-1", 4)
        assertEquals(4, featuresStore.featuresFor("sat-1")?.protocolVersion)

        negotiator.noteNegotiated("sat-1", 5)
        assertEquals(4, featuresStore.featuresFor("sat-1")?.protocolVersion)

        negotiator.noteNegotiated("sat-1", 3)
        assertEquals(3, featuresStore.featuresFor("sat-1")?.protocolVersion)

        negotiator.forget("sat-1")
        negotiator.noteNegotiated("sat-1", 5)
        assertEquals(5, featuresStore.featuresFor("sat-1")?.protocolVersion)
    }

    @Test
    fun `protocolRetryVersion requires strictly lower supported version than offered`() {
        assertEquals(4, negotiator.protocolRetryVersion("""{"supported":4}""", speak = DISH_PROTOCOL_CURRENT))
        assertNull(negotiator.protocolRetryVersion("""{"supported":$DISH_PROTOCOL_CURRENT}""", speak = DISH_PROTOCOL_CURRENT))
        assertNull(negotiator.protocolRetryVersion("""{"supported":${DISH_PROTOCOL_CURRENT + 1}}""", speak = DISH_PROTOCOL_CURRENT))
    }

    @Test
    fun `putSession 409 echoing supported equal to offered does not retry redundantly`() =
        runTest {
            val conn = mockk<SatelliteConnection>(relaxed = true)
            every { conn.wantsMouseControl(any()) } returns false
            coEvery {
                gateway.putSession(any(), any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            } returns HttpReply(409, """{"error":"protocol version unsupported","supported":$DISH_PROTOCOL_CURRENT}""", null)

            val put = negotiator.putSession("sat-1", conn, server, "proof", emptyList())

            assertEquals(409, put?.reply?.status)
            coVerify(exactly = 1) {
                gateway.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `putSession evaluates wantsMouseControl against the offered version before adoption`() =
        runTest {
            val conn = SatelliteConnection("sat-1", server, this, mockk(relaxed = true))
            coEvery {
                gateway.putSession(any(), any(), any(), any(), any(), any(), eq(true), eq(DISH_PROTOCOL_SESSION_POINTER))
            } returns HttpReply(409, """{"error":"protocol version unsupported","supported":4}""", null)
            coEvery {
                gateway.putSession(any(), any(), any(), any(), any(), any(), eq(false), eq(4))
            } returns HttpReply(200, """{"connectionId":"conn-1","token":"00000001","sessionSalt":"0011223344556677","epoch":1}""", null)

            val put = negotiator.putSession("sat-1", conn, server, "proof", emptyList())

            assertEquals(200, put?.reply?.status)
            assertEquals(4, put?.speak)
            coVerify(exactly = 1) {
                gateway.putSession(any(), any(), any(), any(), any(), any(), eq(true), eq(DISH_PROTOCOL_SESSION_POINTER))
            }
            coVerify(exactly = 1) {
                gateway.putSession(any(), any(), any(), any(), any(), any(), eq(false), eq(4))
            }
        }
}
