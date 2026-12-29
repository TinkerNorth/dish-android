// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.net.LoopbackSatellite
import com.tinkernorth.dish.core.net.SatelliteHttpClient
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.loopbackCertificate
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private const val PC = "satellite:m1"

class SatelliteScreenApiTest {
    private val satellite = LoopbackSatellite(loopbackCertificate(), body = """{"epoch":9,"audio":{"route":"picture"}}""")
    private val gateway =
        DiscoveryGateway(mockk(relaxed = true), SatelliteHttpClient(SatellitePinRepository(mapBackedPrefs().first)), Dispatchers.IO)
    private val server = DiscoveredServer(name = "Pc", ip = LoopbackSatellite.ADDRESS, udpPort = 9876, httpPort = satellite.port)
    private val satellites =
        mockk<SatelliteConnectionManager> {
            every { peerFor(PC) } returns SatellitePeer(server, "dev-1", "proof-1", ByteArray(32))
            every { peerFor("satellite:gone") } returns null
            justRun { onScreenCredentialsRejected(any(), any()) }
        }
    private val api = SatelliteScreenApi(satellites, gateway, Json { ignoreUnknownKeys = true })

    @After
    fun close() = satellite.close()

    @Test
    fun `each route goes out with the session's proof and the person's language`() =
        runTest {
            assertEquals(ScreenAnswer.Ok(ScreenState(epoch = 9)), api.read(PC))
            assertEquals(ScreenAnswer.Ok(ScreenState(epoch = 9)), api.write(PC, ScreenWriteDto(video = "none")))
            assertEquals(ScreenAnswer.Ok(ScreenState(epoch = 9)), api.closeApp(PC, "steamBigPicture"))
            assertEquals(ScreenAnswer.Ok(ScreenState(epoch = 9)), api.closeApp(PC, "a b/../c?d"))
            assertTrue(api.castTargets(PC) is ScreenAnswer.Ok)

            assertEquals(
                listOf(
                    "GET /api/screen HTTP/1.1",
                    "POST /api/screen HTTP/1.1",
                    "DELETE /api/screen/apps/steamBigPicture HTTP/1.1",
                    "DELETE /api/screen/apps/a%20b%2F..%2Fc%3Fd HTTP/1.1",
                    "GET /api/screen/targets HTTP/1.1",
                ),
                satellite.requestLines,
            )
            for (request in satellite.requests) {
                assertTrue(request, "X-Device-Id: dev-1" in request && "X-Hmac-Proof: proof-1" in request)
                assertTrue(request, "Accept-Language: ${Locale.getDefault().toLanguageTag()}" in request)
            }
            assertTrue(satellite.requests[1].endsWith("""{"video":"none"}"""))
        }

    @Test
    fun `a PC with no live session is unreachable, and nothing is sent`() =
        runTest {
            assertEquals(ScreenAnswer.Unreachable, api.read("satellite:gone"))
            assertEquals(emptyList<String>(), satellite.requestLines)
        }

    @Test
    fun `terminal 401 NOT_PAIRED or BAD_PROOF notifies SatelliteConnectionManager to drop the key`() =
        runTest {
            val rejected =
                LoopbackSatellite(
                    loopbackCertificate(),
                    statusLine = "HTTP/1.1 401 Unauthorized",
                    body = """{"error":"unauthorized","code":"NOT_PAIRED"}""",
                )
            try {
                val rejectedGateway =
                    DiscoveryGateway(
                        mockk(relaxed = true),
                        SatelliteHttpClient(SatellitePinRepository(mapBackedPrefs().first)),
                        Dispatchers.IO,
                    )
                val rejectedApi = SatelliteScreenApi(satellites, rejectedGateway, Json { ignoreUnknownKeys = true })
                val rejectedServer =
                    DiscoveredServer(name = "Pc", ip = LoopbackSatellite.ADDRESS, udpPort = 9876, httpPort = rejected.port)
                every { satellites.peerFor("satellite:unpaired") } returns
                    SatellitePeer(rejectedServer, "dev-1", "proof-stale", ByteArray(32))

                assertEquals(ScreenAnswer.Refused(401), rejectedApi.read("satellite:unpaired"))
                verify(exactly = 1) { satellites.onScreenCredentialsRejected("satellite:unpaired", "proof-stale") }
            } finally {
                rejected.close()
            }
        }
}
