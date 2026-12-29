// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.integration

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the production connection stack (manager, HTTP client with TOFU
 * pinning, session crypto, native UDP path) against an in-process
 * [FakeSatellite] speaking the documented contract at its single protocol version.
 */
@RunWith(AndroidJUnit4::class)
class SatelliteProtocolTest {
    private val manager get() = AppSingletons.satellite
    private var fake: FakeSatellite? = null
    private var extraFake: FakeSatellite? = null

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
    }

    @After
    fun tearDown() {
        AppSingletons.resetConnections()
        fake?.close()
        extraFake?.close()
        fake = null
        extraFake = null
    }

    private fun startFake(): FakeSatellite = FakeSatellite().also { fake = it }

    private fun stateOf(server: DiscoveredServer): SatelliteSessionState? = manager.get(satelliteConnectionIdFor(server))?.state?.value

    private fun pinnedAt(server: DiscoveredServer): String? = AppSingletons.store.satellitePins.pinnedFingerprint(server.ip)

    private fun pairAndGoLive(satellite: FakeSatellite): DiscoveredServer {
        val server = satellite.server()
        manager.pairWithPin(server, "1234")
        val live = await { stateOf(server) == SatelliteSessionState.Live }
        assertTrue("session should reach Live, was ${stateOf(server)}", live)
        return server
    }

    @Test
    fun pairWithPin_reachesLive_withValidatedProofAndFullDescriptorPut() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)

        assertNotNull("pairing key must be stored", AppSingletons.store.satelliteSharedKey(id))
        assertEquals("satellite mints one pairing key", satellite.pairingKeyHex != null, true)
        assertTrue("exactly the paired satellite is remembered", manager.remembered().any { it.id == id })
        val put = satellite.sessionPuts.last()
        assertEquals(com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT, put.getInt("protocolVersion"))
        assertTrue("session PUT carries deviceId", put.getString("deviceId").isNotEmpty())
        assertTrue("declarative controllers array is present", put.has("controllers"))
    }

    @Test
    fun wrongPin_neverStoresAKey() {
        val satellite = startFake()
        val server = satellite.server()
        manager.pairWithPin(server, "9999")
        assertTrue(
            "connection should settle back to Idle",
            await { stateOf(server) == SatelliteSessionState.Idle },
        )
        assertNull(AppSingletons.store.satelliteSharedKey(satelliteConnectionIdFor(server)))
        assertNull("no key minted for a bad PIN", satellite.pairingKeyHex)
    }

    @Test
    fun heartbeats_reachTheFake_decryptable_andAcksKeepTheSessionAlive() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)

        assertTrue(
            "an encrypted heartbeat must decrypt with the contract-derived session key",
            satellite.awaitUdpOpcode(0x0002),
        )
        assertTrue(
            "the client must keep sending heartbeats on the 2s cadence",
            await(timeoutMs = 12_000) { satellite.heartbeatCount >= 2 },
        )
        assertTrue(
            "an acked session must never be reaped to Idle",
            stateOf(server) != SatelliteSessionState.Idle,
        )
    }

    @Test
    fun tofu_rejectsADifferentCertOnTheSameIdentity() {
        val sharedMachineId = "tofu-shared"
        val satellite = startFake()
        val server = satellite.server(machineId = sharedMachineId)
        manager.pairWithPin(server, "1234")
        assertTrue(await { stateOf(server) == SatelliteSessionState.Live })
        val id = satelliteConnectionIdFor(server)
        manager.disconnect(id)
        satellite.close()

        // Same identity, different cert: an on-path attacker after the pin was
        // set. A second FakeSatellite mints a distinct cert, so its fingerprint
        // cannot match the pin.
        val imposter = FakeSatellite().also { extraFake = it }
        imposter.pairingKeyHex = null
        val imposterServer = imposter.server(machineId = sharedMachineId)
        manager.connect(imposterServer)
        assertTrue(
            "pin mismatch must refuse the session",
            await { stateOf(imposterServer) != SatelliteSessionState.Live },
        )
        assertTrue("imposter's cert must fail the TLS handshake before any PUT", imposter.sessionPuts.isEmpty())
        assertFalse("imposter is never asked to pair", imposter.pairingKeyHex != null)
    }

    @Test
    fun terminal401_dropsTheStoredKeyAndStopsRetrying() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)
        manager.disconnect(id)
        assertTrue(await { stateOf(server) == SatelliteSessionState.Idle })

        satellite.force401Code = "NOT_PAIRED"
        val putsBefore = satellite.sessionPuts.size
        manager.connect(server)
        assertTrue(
            "terminal 401 must drop the pairing key",
            await { AppSingletons.store.satelliteSharedKey(id) == null },
        )
        Thread.sleep(3_000)
        assertEquals(
            "terminal 401 must not be retried",
            putsBefore,
            satellite.sessionPuts.size,
        )
        assertTrue(stateOf(server) != SatelliteSessionState.Live)
    }

    @Test
    fun epochMismatchInHeartbeatAck_triggersTheReconcileGet() {
        val satellite = startFake()
        pairAndGoLive(satellite)
        assertTrue(satellite.awaitUdpOpcode(0x0002))

        satellite.ackEpochOverride = 7
        assertTrue(
            "epoch drift in the ack must trigger GET /api/connections/{id}",
            await(timeoutMs = 15_000) { satellite.reconcileGets.isNotEmpty() },
        )
    }

    @Test
    fun forget_selfUnpairsOnTheSatelliteAndForgetsLocally() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)

        manager.forget(id)
        assertTrue(
            "forget must send DELETE /api/pair with a valid proof",
            await { satellite.unpairCalls.isNotEmpty() },
        )
        assertNull(AppSingletons.store.satelliteSharedKey(id))
        assertTrue(manager.remembered().none { it.id == id })
    }

    // Forget is how a person recovers from a satellite whose certificate changed, when it was
    // reinstalled or another computer took its address: the next pairing there must not meet a
    // pin, whatever Dish sent the forgotten satellite after the Forget.
    @Test
    fun forget_leavesTheAddressToTheNextPairing_whateverFollowsTheForget() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)

        manager.forget(id)
        val saidGoodbye = await { satellite.unpairCalls.isNotEmpty() && satellite.connectionReleases.isNotEmpty() }
        assertTrue("the Forget should unpair and release the session", saidGoodbye)
        val pinnedAgain = await(timeoutMs = QUIET_MS) { pinnedAt(server) != null }
        assertFalse("nothing the Forget sent may pin the satellite again", pinnedAgain)
        // A request that comes after the Forget, as one already on its way does.
        runBlocking { AppSingletons.catalogRepo.catalogFor(server, id) }
        satellite.close()

        val replacement = FakeSatellite().also { extraFake = it }
        pairAndGoLive(replacement)
    }

    // A pairing that failed, on a wrong PIN for one, pinned the certificate it met and left no
    // remembered satellite to find it by: Forget on its row frees the address all the same.
    @Test
    fun forget_leavesTheAddressToTheNextPairing_whereAPairingFailedBefore() {
        val satellite = startFake()
        val server = satellite.server()
        manager.pairWithPin(server, "9999")
        val refused = await { stateOf(server) == SatelliteSessionState.Idle && pinnedAt(server) != null }
        assertTrue("the refused pairing should leave the certificate it met pinned", refused)

        manager.forget(satelliteConnectionIdFor(server))
        satellite.close()

        val replacement = FakeSatellite().also { extraFake = it }
        pairAndGoLive(replacement)
    }

    @Test
    fun sessionCloseNotify_kicked_staysDownUntilExplicitUserReconnect() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)
        assertTrue(satellite.awaitUdpOpcode(0x0002))
        val putsBeforeKick = satellite.sessionPuts.size

        // Round-3 contract (ERR-WIRE-13 / B4): kicked stays down without automatic reconnect
        // until the person explicitly asks to reconnect.
        satellite.sendSessionClose(reason = 1)
        assertTrue(
            "kicked must leave Live and record CLOSE_REASON_KICKED",
            await(timeoutMs = 15_000) {
                stateOf(server) != SatelliteSessionState.Live &&
                    manager.linkDiagnostics.value[id]?.closeReason == 1
            },
        )
        Thread.sleep(2_500)
        assertEquals(
            "kicked must NOT trigger automatic reconnect PUTs",
            putsBeforeKick,
            satellite.sessionPuts.size,
        )

        manager.connect(server)
        assertTrue(
            "explicit user reconnect must reach Live again",
            await(timeoutMs = 15_000) {
                stateOf(server) == SatelliteSessionState.Live && satellite.sessionPuts.size > putsBeforeKick
            },
        )
    }

    @Test
    fun sessionCloseNotify_unpaired_isTerminalAndDropsTheKey() {
        val satellite = startFake()
        val server = pairAndGoLive(satellite)
        val id = satelliteConnectionIdFor(server)
        assertTrue(satellite.awaitUdpOpcode(0x0002))

        // Unpaired is terminal: drop the key, mark needs-pairing, no reconnect.
        satellite.sendSessionClose(reason = 3)
        assertTrue(
            "unpaired must drop the stored key",
            await(timeoutMs = 15_000) { AppSingletons.store.satelliteSharedKey(id) == null },
        )
    }

    @Test
    fun pathB_reversePairing_reachesLiveAfterOperatorApproval() {
        val satellite = startFake()
        val server = satellite.server()

        manager.requestApproval(server, clientPin = "5678")
        assertTrue(
            "the satellite must receive the client PIN",
            await(timeoutMs = 10_000) { satellite.lastClientPin == "5678" },
        )
        // Operator accepts on the satellite; the next status poll hands the key back.
        satellite.approveClientPin()
        assertTrue(
            "approval must open the session",
            await { stateOf(server) == SatelliteSessionState.Live },
        )
        assertNotNull(AppSingletons.store.satelliteSharedKey(satelliteConnectionIdFor(server)))
    }

    @Test
    fun zeroControllerSession_isValid() {
        // No slots bound: a user sitting in menus is connected with no pads.
        val satellite = startFake()
        val server = pairAndGoLive(satellite)

        assertEquals(SatelliteSessionState.Live, stateOf(server))
        val put = satellite.sessionPuts.last()
        assertEquals(
            "a zero-controller session PUTs an empty controllers array",
            0,
            put.optJSONArray("controllers")?.length() ?: 0,
        )
    }

    private companion object {
        // How long a forgotten satellite's pin must stay dropped once the Forget's requests have
        // reached it: they are answered within it.
        const val QUIET_MS = 1_000L
    }
}
