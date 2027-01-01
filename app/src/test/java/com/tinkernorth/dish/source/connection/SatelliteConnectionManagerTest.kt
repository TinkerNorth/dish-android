// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.packHeartbeatAck
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.deriveSessionKey
import com.tinkernorth.dish.core.net.hmacProof
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.system.isGranted
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteConnectionManagerTest : SatelliteConnectionManagerFixture() {
    @Test
    fun `pair returning empty string surfaces server-unreachable error not PairingRequired`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "expected unreachable Error, got: $events",
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.ServerUnreachable },
            )
            assertTrue(events.none { it is ConnectionEvent.PairingRequired })
            assertEquals(SatelliteSessionState.Idle, mgr.get(serverId)?.state?.value)
        }

    @Test
    fun `pair throwing exception surfaces server-unreachable error`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } throws
                RuntimeException("ECONNREFUSED")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.any { it is ConnectionEvent.Error && it.error == ConnectionError.ServerUnreachable })
        }

    @Test
    fun `pair returning ok=false with reachable server emits PairingRequired`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns
                ok("""{"ok":false,"error":"PIN required"}""")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            assertTrue("expected PairingRequired, got: $events", events.any { it is ConnectionEvent.PairingRequired })
        }

    @Test
    fun `pairWithPin returning empty string surfaces unreachable error rather than retrying`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), "1234") } returns ok("")

            mgr.pairWithPin(server, "1234")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.any { it is ConnectionEvent.Error && it.error == ConnectionError.ServerUnreachable })
        }

    @Test
    fun `pairWithPin returning ok=false surfaces server's error message`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), "0000") } returns
                ok("""{"ok":false,"error":"Invalid PIN"}""")

            mgr.pairWithPin(server, "0000")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.any { it is ConnectionEvent.Error && it.error == ConnectionError.PairingRefused("Invalid PIN") })
        }

    @Test
    fun `pairWithPin returning ok=false without a reason reads as a plain pairing failure`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), "0000") } returns ok("""{"ok":false}""")

            mgr.pairWithPin(server, "0000")
            scope.testScheduler.advanceUntilIdle()

            assertEquals(listOf(ConnectionEvent.Error(ConnectionError.PairingFailed)), events)
        }

    @Test
    fun `pair 409 from an older satellite tells the user to update Satellite`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns
                reply(409, """{"error":"protocol version unsupported"}""")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertEquals(listOf(ConnectionEvent.Error(ConnectionError.SatelliteUpdateRequired)), events)
        }

    @Test
    fun `connect skips pair when a pairing key is already stored`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            coVerify(exactly = 0) { discoveryRepo.pair(any(), any(), any(), any(), any()) }
            coVerify { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `session PUT carries the hmac proof and the full descriptor set`() =
        runMgrTest { mgr, _ ->
            val keyHex = "aa".repeat(32)
            every { store.satelliteSharedKey(serverId) } returns keyHex
            var sentProof: String? = null
            var sentDescriptors: String? = null
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                sentProof = arg(4)
                sentDescriptors = arg(5)
                ok("")
            }

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            val expectedProof =
                com.tinkernorth.dish.core.net.hmacProof(
                    com.tinkernorth.dish.core.net
                        .hexToBytes(keyHex),
                    "test-device-id",
                )
            assertEquals(expectedProof, sentProof)
            assertEquals("[]", sentDescriptors) // no slots declared yet
        }

    @Test
    fun `successful session PUT derives a per-session key for the UDP channel`() =
        runMgrTest { mgr, _ ->
            val keyHex = "aa".repeat(32)
            every { store.satelliteSharedKey(serverId) } returns keyHex
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"maxControllers":16,"protocolVersion":2,"controllers":[],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            val keySlot = io.mockk.slot<ByteArray>()
            every { controllerRepo.setConnectionParams(5, any(), capture(keySlot), any()) } returns Unit

            mgr.connect(server)
            // NOT advanceUntilIdle: the session is Live here, and its
            // self-rescheduling heartbeat poll makes "idle" unreachable.
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)
            val pairingKey =
                com.tinkernorth.dish.core.net
                    .hexToBytes(keyHex)
            val expected =
                com.tinkernorth.dish.core.net.deriveSessionKey(
                    pairingKey,
                    com.tinkernorth.dish.core.net
                        .hexToBytes("0102030405060708"),
                    com.tinkernorth.dish.core.net
                        .hexToBytes("00000001"),
                )
            assertTrue(
                "UDP must be keyed with the HKDF session key, never the pairing key",
                expected.contentEquals(keySlot.captured) && !pairingKey.contentEquals(keySlot.captured),
            )
        }

    @Test
    fun `a coded 401 is terminal - key dropped, row stale, no retry loop`() =
        runMgrTest { mgr, events ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(401, """{"error":"unauthorized","code":"NOT_PAIRED"}""")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()

            verify { store.forgetSatelliteSharedKey(serverId) }
            assertTrue(serverId in mgr.staleSatelliteIds.value)
            assertEquals(SatelliteSessionState.Idle, mgr.get(serverId)?.state?.value)
            // Terminal: exactly one PUT, no scheduled retry hammering the same dead key.
            coVerify(exactly = 1) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
            assertTrue(events.none { it is ConnectionEvent.PairingRequired })
        }

    @Test
    fun `transport failure on a silent intent schedules a bounded backoff retry`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceTimeBy(1100) // past the 1s first backoff
            scope.testScheduler.runCurrent()

            coVerify(atLeast = 2) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `transport failure on a user tap does NOT schedule a silent retry`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceTimeBy(70_000)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `disconnect on unknown id is a no-op`() {
        val mgr = manager()
        mgr.disconnect("satellite:does-not-exist:0")
    }

    @Test
    fun `forget removes the connection from the live map`() =
        runMgrTest { mgr, _ ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("")
            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()
            assertTrue(mgr.connections.value.containsKey(serverId))

            mgr.forget(serverId)

            assertNull(mgr.connections.value[serverId])
        }

    @Test
    fun `connect is idempotent while a session is already in CONNECTING`() =
        runMgrTest { mgr, _ ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } coAnswers {
                awaitCancellation()
            }

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            mgr.connect(server)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) { discoveryRepo.pair(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `AUTO_RECONNECT does not emit error when session PUT returns empty`() =
        runMgrTest { mgr, events ->
            stubStoredKey()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceTimeBy(500)
            scope.testScheduler.runCurrent()

            assertTrue(
                "auto-reconnect must not emit a ConnectionEvent.Error on unreachable: $events",
                events.none { it is ConnectionEvent.Error },
            )
            assertEquals(SatelliteSessionState.Idle, mgr.get(serverId)?.state?.value)
        }

    @Test
    fun `AUTO_RECONNECT does not emit error when pair throws`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } throws
                RuntimeException("ECONNREFUSED")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.none { it is ConnectionEvent.Error })
        }

    @Test
    fun `USER_INITIATED still emits error on unreachable (back-compat)`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "user-initiated MUST emit Error so the tap result is visible: $events",
                events.any { it is ConnectionEvent.Error },
            )
        }

    @Test
    fun `default intent is USER_INITIATED so single-arg call sites stay loud`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.any { it is ConnectionEvent.Error })
        }

    @Test
    fun `AUTO_RECONNECT is refused before any handshake when local network access is missing`() =
        runMgrTest { mgr, _ ->
            mockkStatic("com.tinkernorth.dish.source.system.LocalNetworkAccessKt")
            every { isGranted(any(), any()) } returns false
            try {
                mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
                scope.testScheduler.advanceUntilIdle()

                coVerify(exactly = 0) { discoveryRepo.pair(any(), any(), any(), any(), any()) }
                verify(exactly = 0) { controllerRepo.openSocket(any(), any()) }
                assertNull(mgr.get(serverId))
            } finally {
                unmockkStatic("com.tinkernorth.dish.source.system.LocalNetworkAccessKt")
            }
        }

    @Test
    fun `AUTO_RECONNECT does not dial or mark Stale when no key is stored`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns
                ok("""{"ok":false,"error":"PIN required"}""")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()

            coVerify(exactly = 0) { discoveryRepo.pair(any(), any(), any(), any(), any()) }
            assertTrue(
                "stale set must NOT contain an unpaired / backup-restored host that was never refused",
                serverId !in mgr.staleSatelliteIds.value,
            )
            assertTrue(events.none { it is ConnectionEvent.PairingRequired })
        }

    @Test
    fun `USER_INITIATED with pair-rejected still emits PairingRequired (not Stale)`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns
                ok("""{"ok":false,"error":"PIN required"}""")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.any { it is ConnectionEvent.PairingRequired })
            assertTrue(
                "stale set must NOT include user-initiated tap targets",
                serverId !in mgr.staleSatelliteIds.value,
            )
        }

    @Test
    fun `pairWithPin success clears Stale marker`() =
        runMgrTest { mgr, _ ->
            stubStoredKey()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(401, """{"error":"unauthorized","code":"NOT_PAIRED"}""")
            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()
            assertTrue(serverId in mgr.staleSatelliteIds.value)

            coEvery { discoveryRepo.pair(any(), any(), any(), any(), "1234") } returns
                ok("""{"ok":true,"sharedKey":"${"bb".repeat(32)}"}""")
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")
            every { store.satelliteSharedKey(serverId) } returns "bb".repeat(32)

            mgr.pairWithPin(server, "1234")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "stale should clear on successful PIN handshake",
                serverId !in mgr.staleSatelliteIds.value,
            )
        }

    @Test
    fun `forget self-unpairs on the satellite before dropping the key`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")
            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            mgr.forget(serverId)
            scope.testScheduler.advanceUntilIdle()

            coVerify { discoveryRepo.unpair(any(), any(), "test-device-id", any()) }
            verify { store.forgetSatellite(serverId, server.ip) }
            assertNull(mgr.connections.value[serverId])
        }

    @Test
    fun `forget drops the pin where the pairing reached a satellite it never remembered`() =
        runMgrTest { mgr, _ ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("""{"ok":false,"error":"bad PIN"}""")
            mgr.pairWithPin(server, "9999")
            scope.testScheduler.advanceUntilIdle()

            mgr.forget(serverId)

            verify { store.forgetSatellite(serverId, server.ip) }
        }

    @Test
    fun `forget clears Stale marker`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(401, """{"error":"unauthorized","code":"NOT_PAIRED"}""")
            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()
            assertTrue(serverId in mgr.staleSatelliteIds.value)
            verify { store.markSatelliteRefused(serverId) }

            mgr.forget(serverId)

            assertTrue(serverId !in mgr.staleSatelliteIds.value)
        }

    @Test
    fun `auto-reconnect skips a backup-restored host with no key and never marks it stale`() =
        runMgrTest { mgr, events ->
            every { store.satelliteSharedKey(serverId) } returns null

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()

            coVerify(exactly = 0) { discoveryRepo.pair(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
            verify(exactly = 0) { store.markSatelliteRefused(any()) }
            assertTrue(serverId !in mgr.staleSatelliteIds.value)
            assertTrue(events.isEmpty())
        }

    @Test
    fun `explicit PC refusal persists in ConnectionStore across manager restart`() =
        runTest(scope.testScheduler) {
            every { store.refusedSatelliteIdsFlow } returns kotlinx.coroutines.flow.MutableStateFlow(setOf(serverId))
            val restarted = manager()
            assertTrue(serverId in restarted.staleSatelliteIds.value)
        }

    @Test
    fun `events flow does not replay prior errors to a new subscriber`() =
        runTest(scope.testScheduler) {
            val mgr = manager()
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns ok("")
            val firstEvents = mutableListOf<ConnectionEvent>()
            val firstCollector = scope.launch { mgr.events.collect { firstEvents += it } }
            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()
            firstCollector.cancel()
            assertTrue("first subscriber should have received the error", firstEvents.isNotEmpty())

            val secondEvents = mutableListOf<ConnectionEvent>()
            val secondCollector = scope.launch { mgr.events.collect { secondEvents += it } }
            scope.testScheduler.advanceUntilIdle()
            secondCollector.cancel()
            assertTrue(
                "second subscriber must see no replayed events: $secondEvents",
                secondEvents.isEmpty(),
            )
        }

    @Test
    fun `forget cancels an in-flight reverse-pairing poll`() =
        runMgrTest { mgr, _ ->
            // Pair accepts the request (no immediate key), then status stays pending.
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any(), any()) } returns
                ok("""{"status":"pending"}""")
            var pollCount = 0
            coEvery { discoveryRepo.pairStatus(any(), any(), any()) } coAnswers {
                pollCount++
                ok("""{"status":"pending"}""")
            }

            mgr.requestApproval(server, "4242")
            // Let a couple of poll rounds run so we know the loop is live before we forget.
            scope.testScheduler.advanceTimeBy(5000)
            scope.testScheduler.runCurrent()
            assertTrue("poll should have run at least once before forget", pollCount > 0)

            mgr.forget(serverId)
            val afterForget = pollCount
            // Advance well past the 2-minute timeout: a leaked poll would keep calling pairStatus.
            scope.testScheduler.advanceUntilIdle()

            assertEquals("no pairStatus calls after forget", afterForget, pollCount)
            coVerify(exactly = 0) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
            verify(exactly = 0) { controllerRepo.openSocket(any(), any()) }
        }

    @Test
    fun `disconnect cancels an in-flight reverse-pairing poll`() =
        runMgrTest { mgr, _ ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any(), any()) } returns
                ok("""{"status":"pending"}""")
            var pollCount = 0
            coEvery { discoveryRepo.pairStatus(any(), any(), any()) } coAnswers {
                pollCount++
                ok("""{"status":"pending"}""")
            }

            mgr.requestApproval(server, "4242")
            scope.testScheduler.advanceTimeBy(5000)
            scope.testScheduler.runCurrent()
            assertTrue("poll should have run at least once before disconnect", pollCount > 0)

            mgr.disconnect(serverId)
            val afterDisconnect = pollCount
            scope.testScheduler.advanceUntilIdle()

            assertEquals("no pairStatus calls after disconnect", afterDisconnect, pollCount)
            coVerify(exactly = 0) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
            verify(exactly = 0) { controllerRepo.openSocket(any(), any()) }
        }

    @Test
    fun `malformed (non-hex) server token degrades gracefully without crashing`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            // Auth-shape OK (connectionId + token present) but the token is non-hex,
            // so hexToBytes throws. The session must fail closed, not crash the coroutine.
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("""{"connectionId":"c1","token":"zzzz","sessionSalt":"0102030405060708"}""")

            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()

            assertEquals(SatelliteSessionState.Idle, mgr.get(serverId)?.state?.value)
            verify(exactly = 0) { controllerRepo.openSocket(any(), any()) }
        }

    @Test
    fun `connect to a public ip is refused before any socket is opened`() =
        runMgrTest { mgr, _ ->
            val publicServer = server.copy(ip = "8.8.8.8")
            val publicId = satelliteConnectionIdFor(publicServer)
            // Stored key routes both straight to openSession (the IP choke point).
            every { store.satelliteSharedKey(publicId) } returns "aa".repeat(32)
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) } returns ok("")

            mgr.connect(publicServer)
            scope.testScheduler.advanceUntilIdle()

            // Public address: rejected before contacting the host or opening a socket.
            coVerify(exactly = 0) { discoveryRepo.putSession("8.8.8.8", any(), any(), any(), any(), any(), any()) }
            verify(exactly = 0) { controllerRepo.openSocket("8.8.8.8", any()) }
            assertEquals(SatelliteSessionState.Idle, mgr.get(publicId)?.state?.value)

            // Private address: passes the guard and proceeds to the connect call.
            mgr.connect(server)
            scope.testScheduler.advanceUntilIdle()
            coVerify(exactly = 1) { discoveryRepo.putSession("10.0.0.5", any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `benign epoch drift reconciles by adopting the epoch, no session re-PUT`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"epoch":2,"controller":{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}}""",
                )
            coEvery { discoveryRepo.getSession(any(), any(), any(), any(), any()) } returns
                ok(
                    """{"connectionId":"conn_1","epoch":9,"controllers":""" +
                        """[{"ctrlIdx":0,"active":true,"appliedType":1,"touchpadMode":"off"}],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(serverId)!!
            conn.attachSlot("slot-1", controllerType = 1)
            scope.testScheduler.runCurrent()

            // Ack says epoch 9 but the applied state still matches the desired
            // set. Adopt the epoch instead of churning token/keys with a re-PUT.
            every { controllerRepo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = true, activeControllers = 1, epoch = 9, activeBitmap = 1)
            scope.testScheduler.advanceTimeBy(1100)
            scope.testScheduler.runCurrent()

            assertEquals(9, conn.lastAppliedEpoch)
            assertEquals(SatelliteSessionState.Live, conn.state.value)
            coVerify(exactly = 1) { discoveryRepo.getSession(any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `crossing the re-key threshold re-PUTs the session for fresh token and keys`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            // Mirror the native contract: installing fresh params restarts the counter.
            var sendCounter = 1L
            every { controllerRepo.getSendCounter(any()) } answers { sendCounter }
            every { controllerRepo.setConnectionParams(any(), any(), any(), any()) } answers { sendCounter = 1L }

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }

            sendCounter = COUNTER_REPUSH_THRESHOLD
            scope.testScheduler.advanceTimeBy(1100) // one alive-poll tick
            scope.testScheduler.runCurrent()

            // Exactly one full re-PUT: fresh token/salt/key installed, session Live again.
            coVerify(exactly = 2) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
            verify(exactly = 2) { controllerRepo.setConnectionParams(5, any(), any(), any()) }
            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)

            // The rotated counter sits back under the threshold: no re-PUT storm.
            scope.testScheduler.advanceTimeBy(5000)
            scope.testScheduler.runCurrent()
            coVerify(exactly = 2) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `an unpaired close-notify is terminal - key dropped, row stale, no silent retry`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            var closeReason = -1
            every { controllerRepo.getSessionCloseReason(any()) } answers { closeReason }

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)

            closeReason = SatelliteConnection.CLOSE_REASON_UNPAIRED
            scope.testScheduler.advanceTimeBy(1100) // one alive-poll tick, not the 5-miss window
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Idle, mgr.get(serverId)?.state?.value)
            verify { store.forgetSatelliteSharedKey(serverId) }
            assertTrue(serverId in mgr.staleSatelliteIds.value)

            // Terminal: nothing rides the backoff curve afterwards.
            scope.testScheduler.advanceTimeBy(120_000)
            scope.testScheduler.runCurrent()
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `toggling a slot to mouse mid-session escalates syncSlot to a full session re-PUT`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            hostFeaturesStore.noteProtocolVersion(serverId, 2)
            val mouseRequests = mutableListOf<Boolean>()
            val sentDescriptors = mutableListOf<String>()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                sentDescriptors += arg<String>(5)
                mouseRequests += arg<Boolean>(6)
                // The grant is computed ONLY here, and this server keeps denying it.
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            }
            every { controllerRepo.openSocket(any(), any()) } returns 5
            // The controller PUT applies the descriptor but can never deliver the grant.
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"epoch":2,"controller":{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}}""",
                )
            coEvery { discoveryRepo.getSession(any(), any(), any(), any(), any()) } returns
                ok(
                    """{"connectionId":"conn_1","epoch":2,"controllers":""" +
                        """[{"ctrlIdx":0,"active":true,"appliedType":1,"touchpadMode":"ds4"}],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(serverId)!!
            assertEquals(SatelliteSessionState.Live, conn.state.value)

            // A non-mouse slot change converges via the controller route alone.
            every { capabilityComposer.touchpadWireMode("slot-1") } returns "ds4"
            conn.attachSlot("slot-1", controllerType = 1)
            scope.testScheduler.runCurrent()
            coVerify(exactly = 1) { discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any()) }
            assertEquals(listOf(false), mouseRequests)

            // The pick moving to mouse converges the way production does: the wire projection
            // changes and refreshCapsIfChanged re-syncs the slot.
            every { capabilityComposer.touchpadWireMode("slot-1") } returns "mouse"
            conn.refreshCapsIfChanged()
            scope.testScheduler.runCurrent()

            // wants ≠ granted after the controller PUT → reconcile GET → applied view
            // lacks the grant → full session re-PUT carrying the request.
            coVerify(exactly = 1) { discoveryRepo.getSession(any(), any(), any(), any(), any()) }
            assertEquals(listOf(false, true), mouseRequests)
            assertTrue(
                "the re-PUT must carry the mouse descriptor: ${sentDescriptors.last()}",
                sentDescriptors.last().contains("\"touchpadMode\":\"mouse\""),
            )
        }

    @Test
    fun `Protocol 5 initial PUT requests mouseControl so binding a slot does not re-PUT the session`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            val mouseRequests = mutableListOf<Boolean>()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                val wantsMouse = arg<Boolean>(6)
                mouseRequests += wantsMouse
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":$DISH_PROTOCOL_CURRENT,"controllers":[],""" +
                        """"hostFeatures":{"mouseControl":{"granted":$wantsMouse}}}""",
                )
            }
            every { controllerRepo.openSocket(any(), any()) } returns 5
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"epoch":2,"controller":{"ctrlIdx":0,"result":"ok","appliedType":2,""" +
                        """"motion":{"sinkSupportedForType":true,"backendOk":true}}}""",
                )

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(serverId)!!
            assertEquals(SatelliteSessionState.Live, conn.state.value)
            assertEquals(listOf(true), mouseRequests)

            conn.attachSlot("slot-1", controllerType = 2)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) { discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { discoveryRepo.getSession(any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a transport failure with an error body does not pop the PIN dialog`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns unreachable()

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.none { it is ConnectionEvent.PairingRequired })
            assertTrue(
                "expected unreachable Error, got: $events",
                events.any {
                    it is ConnectionEvent.Error && it.error == ConnectionError.ServerUnreachable
                },
            )
        }

    @Test
    fun `a transport failure on auto-reconnect does not mark the row stale`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns unreachable()

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "an unreachable box must not read as needs-pairing",
                serverId !in mgr.staleSatelliteIds.value,
            )
            assertTrue(events.isEmpty())
        }

    @Test
    fun `pair 409 from a newer satellite says update the app, not the PIN dialog`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any()) } returns
                reply(409, """{"error":"protocol version unsupported","supported":9}""")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(events.none { it is ConnectionEvent.PairingRequired })
            assertTrue(
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.AppUpdateRequired },
            )
            assertTrue(serverId !in mgr.staleSatelliteIds.value)
        }

    @Test
    fun `pair 409 with a speakable version retries once at that version`() =
        runMgrTest { mgr, events ->
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            } returns reply(409, """{"error":"protocol version unsupported","supported":1}""")
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), any(), any(), eq(1))
            } returns ok("""{"ok":false,"error":"PIN required"}""")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "the downgraded retry should reach the PIN dialog, got $events",
                events.any { it is ConnectionEvent.PairingRequired },
            )
            coVerify(exactly = 1) {
                discoveryRepo.pair(any(), any(), any(), any(), any(), any(), eq(1))
            }
        }

    @Test
    fun `pairWithPin 409 with a speakable version retries once at it with the same PIN`() =
        runMgrTest { mgr, events ->
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), "1234", any(), eq(DISH_PROTOCOL_CURRENT))
            } returns reply(409, """{"error":"protocol version unsupported","supported":1}""")
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), "1234", any(), eq(1))
            } returns ok("""{"ok":false,"error":"Invalid PIN"}""")

            mgr.pairWithPin(server, "1234")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "the downgraded retry should reach the PIN check, got $events",
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.PairingRefused("Invalid PIN") },
            )
            coVerify(exactly = 1) {
                discoveryRepo.pair(any(), any(), any(), any(), "1234", any(), eq(1))
            }
        }

    @Test
    fun `requestApproval 409 with a speakable version retries once at it with the same client PIN`() =
        runMgrTest { mgr, events ->
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), "", "4242", eq(DISH_PROTOCOL_CURRENT))
            } returns reply(409, """{"error":"protocol version unsupported","supported":1}""")
            coEvery {
                discoveryRepo.pair(any(), any(), any(), any(), "", "4242", eq(1))
            } returns ok("""{"status":"pending"}""")
            var polls = 0
            coEvery { discoveryRepo.pairStatus(any(), any(), any()) } coAnswers {
                polls++
                ok("""{"status":"pending"}""")
            }

            mgr.requestApproval(server, "4242")
            scope.testScheduler.advanceTimeBy(5000)
            scope.testScheduler.runCurrent()

            assertTrue("the downgraded retry should reach the approval poll, got $events", polls > 0)
            assertTrue(events.none { it is ConnectionEvent.Error })
            coVerify(exactly = 1) {
                discoveryRepo.pair(any(), any(), any(), any(), "", "4242", eq(1))
            }

            mgr.disconnect(serverId)
            scope.testScheduler.advanceUntilIdle()
        }

    @Test
    fun `session PUT 409 from a newer satellite tells the user to update the app`() =
        runMgrTest { mgr, events ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(409, """{"error":"protocol version unsupported","supported":9}""")

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.AppUpdateRequired },
            )
        }

    @Test
    fun `session PUT 409 with a speakable version settles in one retry and keys the wire to it`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            } returns reply(409, """{"error":"protocol version unsupported","supported":1}""")
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(1))
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"maxControllers":16,"protocolVersion":1,"controllers":[],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)
            assertEquals(1, mgr.get(serverId)?.protocolVersion)
            verify { controllerRepo.setConnectionParams(5, any(), any(), 1) }
            assertEquals(1, hostFeaturesStore.featuresFor(serverId)?.protocolVersion)
        }

    @Test
    fun `the settled version is remembered so the next session offers it directly`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            } returns reply(409, """{"error":"protocol version unsupported","supported":1}""")
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(1))
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"maxControllers":16,"protocolVersion":1,"controllers":[],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.runCurrent()
            mgr.disconnect(serverId)
            scope.testScheduler.runCurrent()
            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            }
            coVerify(exactly = 2) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(1))
            }
        }

    @Test
    fun `a store advertisement seeds the first offer without a 409 round trip`() =
        runMgrTest { mgr, _ ->
            hostFeaturesStore.noteProtocolVersion(serverId, 1)
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(1))
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"maxControllers":16,"protocolVersion":1,"controllers":[],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)
            coVerify(exactly = 0) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), eq(DISH_PROTOCOL_CURRENT))
            }
        }

    @Test
    fun `session PUT 409 from a newer satellite does not ride the silent retry curve`() =
        runMgrTest { mgr, events ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns reply(409, """{"error":"protocol version unsupported","supported":9}""")

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceTimeBy(120_000)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
            assertTrue(events.isEmpty())
        }

    @Test
    fun `a cert pin mismatch surfaces identity-changed and keeps the pairing key`() =
        runMgrTest { mgr, events ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns identityMismatch()

            mgr.connect(server, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                "expected identity-changed Error, got: $events",
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.IdentityChanged },
            )
            verify(exactly = 0) { store.forgetSatelliteSharedKey(any()) }
            assertTrue(serverId !in mgr.staleSatelliteIds.value)
        }

    @Test
    fun `a cert pin mismatch does not schedule a silent retry`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns identityMismatch()

            mgr.connect(server, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.advanceTimeBy(120_000)
            scope.testScheduler.runCurrent()

            coVerify(exactly = 1) {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `pairWithPin against a changed identity explains it instead of failing generically`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), "1234") } returns identityMismatch()

            mgr.pairWithPin(server, "1234")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                events.any { it is ConnectionEvent.Error && it.error == ConnectionError.IdentityChanged },
            )
        }

    @Test
    fun `a scan hands the results to the store so known rows re-point`() =
        runMgrTest { mgr, _ ->
            val moved = server.copy(machineId = "m1", ip = "10.0.0.99")
            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(moved)

            mgr.startDiscovery()
            scope.testScheduler.advanceUntilIdle()

            verify { store.refreshFromDiscovery(listOf(moved)) }
            assertEquals(listOf(moved), mgr.discoveredServers.value)
        }

    @Test
    fun `a scan re-points an idle connection at the discovered address`() =
        runMgrTest { mgr, _ ->
            val midServer = server.copy(machineId = "m1")
            val midId = satelliteConnectionIdFor(midServer)
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns unreachable()
            mgr.connect(midServer, ConnectIntent.USER_INITIATED)
            scope.testScheduler.advanceUntilIdle()
            assertEquals(
                "10.0.0.5",
                mgr
                    .get(midId)
                    ?.server
                    ?.value
                    ?.ip,
            )

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns
                listOf(midServer.copy(ip = "10.0.0.99"))
            mgr.startDiscovery()
            scope.testScheduler.advanceUntilIdle()

            assertEquals(
                "10.0.0.99",
                mgr
                    .get(midId)
                    ?.server
                    ?.value
                    ?.ip,
            )
        }

    @Test
    fun `a scan leaves a live session's address alone`() =
        runMgrTest { mgr, _ ->
            val midServer = server.copy(machineId = "m1")
            val midId = satelliteConnectionIdFor(midServer)
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5

            mgr.connect(midServer)
            scope.testScheduler.runCurrent()
            assertEquals(SatelliteSessionState.Live, mgr.get(midId)?.state?.value)

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns
                listOf(midServer.copy(ip = "10.0.0.99"))
            mgr.startDiscovery()
            scope.testScheduler.runCurrent()

            assertEquals(
                "10.0.0.5",
                mgr
                    .get(midId)
                    ?.server
                    ?.value
                    ?.ip,
            )
        }

    @Test
    fun `a silent retry dials the address remembered at fire time`() =
        runMgrTest { mgr, _ ->
            val midServer = server.copy(machineId = "m1")
            val midId = satelliteConnectionIdFor(midServer)
            every { store.satelliteSharedKey(midId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns unreachable()

            mgr.connect(midServer, ConnectIntent.AUTO_RECONNECT)
            scope.testScheduler.runCurrent()
            coVerify { discoveryRepo.putSession("10.0.0.5", any(), any(), any(), any(), any(), any()) }

            every { store.remembered() } returns
                listOf(
                    RememberedSatellite(
                        id = midId,
                        name = "Pc",
                        ip = "10.0.0.99",
                        udpPort = 9876,
                        pairPort = 9878,
                        httpPort = 9877,
                        machineId = "m1",
                    ),
                )
            scope.testScheduler.advanceTimeBy(1100)
            scope.testScheduler.runCurrent()

            coVerify { discoveryRepo.putSession("10.0.0.99", any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a slot attached while the session PUT is in flight converges right after connect`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                gate.await()
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            }
            every { controllerRepo.openSocket(any(), any()) } returns 5
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"epoch":2,"controller":{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}}""",
                )

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(serverId)!!
            conn.attachSlot("slot-1", controllerType = 1)
            scope.testScheduler.runCurrent()
            coVerify(exactly = 0) {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            }

            gate.complete(Unit)
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, conn.state.value)
            coVerify(exactly = 1) {
                discoveryRepo.putController(any(), any(), any(), eq(0), any(), any(), any())
            }
            assertTrue(
                "the late-attached slot must register through the post-connect converge",
                conn.slots.value
                    .getValue("slot-1")
                    .registered,
            )
        }

    @Test
    fun `a slot detached while the session PUT is in flight is deleted right after connect`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            every { controllerRepo.openSocket(any(), any()) } returns 5
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns
                ok(
                    """{"epoch":2,"controller":{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}}""",
                )
            coEvery {
                discoveryRepo.deleteController(any(), any(), any(), any(), any(), any())
            } returns ok("""{"epoch":3}""")

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(serverId)!!
            conn.attachSlot("slot-1", controllerType = 1)
            scope.testScheduler.runCurrent()
            assertTrue(
                conn.slots.value
                    .getValue("slot-1")
                    .registered,
            )

            mgr.disconnect(serverId)
            scope.testScheduler.runCurrent()

            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                gate.await()
                ok(
                    """{"connectionId":"conn_2","token":"00000002","sessionSalt":"0102030405060708",""" +
                        """"epoch":4,"protocolVersion":2,"controllers":[{"ctrlIdx":0,"result":"ok","appliedType":1,""" +
                        """"motion":{"sinkSupportedForType":false,"backendOk":true}}],""" +
                        """"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            }
            mgr.connect(server)
            scope.testScheduler.runCurrent()
            conn.detachSlot("slot-1")
            scope.testScheduler.runCurrent()
            coVerify(exactly = 0) {
                discoveryRepo.deleteController(any(), any(), any(), any(), any(), any())
            }

            gate.complete(Unit)
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, conn.state.value)
            coVerify(exactly = 1) {
                discoveryRepo.deleteController(any(), any(), "conn_2", eq(0), any(), any())
            }
        }

    @Test
    fun `no slot changes during the session PUT means no extra controller calls`() =
        runMgrTest { mgr, _ ->
            every { store.satelliteSharedKey(serverId) } returns "aa".repeat(32)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                gate.await()
                ok(
                    """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
                        """"epoch":1,"protocolVersion":2,"controllers":[],"hostFeatures":{"mouseControl":{"granted":false}}}""",
                )
            }
            every { controllerRepo.openSocket(any(), any()) } returns 5

            mgr.connect(server)
            scope.testScheduler.runCurrent()
            gate.complete(Unit)
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Live, mgr.get(serverId)?.state?.value)
            coVerify(exactly = 0) {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = 0) {
                discoveryRepo.deleteController(any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `requestApproval against an unreachable box reports unreachable`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any(), any()) } returns unreachable()

            mgr.requestApproval(server, "4242")
            scope.testScheduler.advanceUntilIdle()

            assertTrue(
                events.any {
                    it is ConnectionEvent.Error && it.error == ConnectionError.ServerUnreachable
                },
            )
        }

    @Test
    fun `an unreachable status poll counts as pending not a refusal`() =
        runMgrTest { mgr, events ->
            coEvery { discoveryRepo.pair(any(), any(), any(), any(), any(), any()) } returns
                ok("""{"status":"pending"}""")
            var polls = 0
            coEvery { discoveryRepo.pairStatus(any(), any(), any()) } coAnswers {
                polls++
                if (polls == 1) {
                    unreachable()
                } else {
                    ok("""{"ok":true,"status":"approved","sharedKey":"${"cc".repeat(32)}"}""")
                }
            }
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns ok("")

            mgr.requestApproval(server, "4242")
            scope.testScheduler.advanceTimeBy(5000)
            scope.testScheduler.runCurrent()

            assertTrue(
                events.none {
                    it is ConnectionEvent.Error && it.error == ConnectionError.ApprovalDeclined
                },
            )
            verify { store.setSatelliteSharedKey(serverId, "cc".repeat(32)) }
        }
}
