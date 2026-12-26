// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.repository.RememberedSatellite
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteDiscoveryWakeRetryTest : SatelliteConnectionManagerFixture() {
    private val midServer = server.copy(machineId = "m1")
    private val midId = satelliteConnectionIdFor(midServer)

    private val okSessionBody =
        """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
            """"epoch":1,"protocolVersion":6,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}"""

    @Test
    fun `discovery wakes a paired PC waiting out retry backoff immediately`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            every { store.remembered() } returns
                listOf(
                    RememberedSatellite(
                        id = midId,
                        name = midServer.name,
                        ip = midServer.ip,
                        udpPort = midServer.udpPort,
                        pairPort = midServer.pairPort,
                        httpPort = midServer.httpPort,
                        machineId = midServer.machineId,
                    ),
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns unreachable()

            // First auto-reconnect fails -> 1 s backoff, second fails -> 2 s backoff, third -> 4 s.
            mgr.connect(midServer, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceTimeBy(1_000 + 2_000 + 100)
            coVerify(exactly = 3) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
            assertEquals(SatelliteSessionState.Idle, mgr.get(midId)?.state?.value)

            // PC wakes up and answers discovery while 4 s backoff still has ~3.9 s left.
            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(midServer)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok(okSessionBody)

            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()

            // Reconnected immediately without waiting out the remaining backoff.
            assertEquals(SatelliteSessionState.Live, mgr.get(midId)?.state?.value)
            coVerify(exactly = 4) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `discovery never wakes a PC the person disconnected`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns unreachable()

            mgr.connect(midServer, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.runCurrent()
            mgr.disconnect(midId)

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(midServer)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok(okSessionBody)

            mgr.sweepDiscoveryOnce()
            scope.testScheduler.advanceTimeBy(120_000)

            assertEquals(SatelliteSessionState.Idle, mgr.get(midId)?.state?.value)
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `discovery never wakes a stale PC whose key was rejected`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(401, """{"error":"unauthorized","code":"NOT_PAIRED"}""")

            mgr.connect(midServer, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.runCurrent()

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(midServer)
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.advanceTimeBy(120_000)

            assertEquals(SatelliteSessionState.Idle, mgr.get(midId)?.state?.value)
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }
}
