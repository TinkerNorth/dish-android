// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The whole trust half of the Moonlight flow, end to end: discovery, pairing,
 * re-pairing, forget, and what each leaves behind on THIS side.
 *
 * The two live failures this suite locks down were both about state that was never
 * written. A host the host itself still trusted was confirmed and not recorded, so
 * pairing appeared to do nothing forever; and a host that had never completed a
 * pairing was never recorded at all, so it lived only in the discovery list and took
 * any binding pointing at it down with it on the next scan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightTrustFlowTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var gateway: MoonlightHttpGateway
    private lateinit var discovery: MdnsMoonlightDiscovery
    private lateinit var store: RememberedMoonlightRepository
    private lateinit var manager: MoonlightConnectionManager

    /** What the fake store holds, so a test can assert on the record and not on a call. */
    private val rows = linkedMapOf<String, RememberedMoonlight>()

    // What the host last said about itself, as the diagnostics read it.
    private val facts = MoonlightHostFactsStore()
    private val entries = MutableStateFlow<List<RememberedMoonlight>>(emptyList())

    // The address-keyed form, because the live hosts publish no uniqueid TXT record and
    // that is the id every one of them is actually filed under.
    private val host =
        MoonlightHost(name = "PC", address = "192.168.68.98", httpPort = 47989, httpsPort = 47984)

    private val pairedInfo =
        """<root status_code="200"><hostname>PC</hostname><uniqueid>host-1</uniqueid>
           <PairStatus>1</PairStatus><currentgame>0</currentgame></root>"""

    private val unpairedInfo =
        """<root status_code="200"><hostname>PC</hostname><uniqueid>host-1</uniqueid>
           <PairStatus>0</PairStatus><currentgame>0</currentgame></root>"""

    // Another machine behind the same address: a reinstall, or a new PC given the old one's lease.
    private val rebuiltInfo =
        """<root status_code="200"><hostname>PC</hostname><uniqueid>host-2</uniqueid>
           <PairStatus>0</PairStatus><currentgame>0</currentgame></root>"""

    private val appList =
        """<root status_code="200"><App><AppTitle>Desktop</AppTitle><ID>1</ID></App></root>"""

    private fun reply(body: String) = MoonlightHttpGateway.Reply(status = 200, body = body)

    private fun unreachable() = MoonlightHttpGateway.Reply(status = 0, body = "")

    @Before
    fun setUp() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString("uniqueid", null) } returns "7b5d0738cbb54d3e"
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns prefs

        gateway = mockk(relaxed = true)
        answerEveryLineAlike(gateway)
        every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns reply(pairedInfo)
        every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns reply(pairedInfo)
        every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns reply(appList)
        every { gateway.getHttps(match { it.contains("/cancel") }, any()) } returns
            reply("""<root status_code="200"><cancel>1</cancel></root>""")

        discovery = mockk(relaxed = true)

        // A store backed by a real map: these tests are about what survives a flow, and a
        // relaxed mock would answer every read with null no matter what the flow wrote.
        store = mockk(relaxed = true)
        every { store.get(any()) } answers { rows[firstArg<String>()] }
        every { store.all() } answers { rows.values.toList() }
        every { store.entries } returns entries
        every { store.put(any<RememberedMoonlight>()) } answers {
            val row = firstArg<RememberedMoonlight>()
            rows[row.id] = row
            entries.value = rows.values.toList()
        }
        every { store.remove(any<String>()) } answers {
            rows.remove(firstArg<String>())
            entries.value = rows.values.toList()
        }

        manager = newManager()
    }

    private fun newManager() =
        MoonlightConnectionManager(
            context =
                mockk<Context>(relaxed = true).also { ctx ->
                    val prefs = mockk<SharedPreferences>(relaxed = true)
                    every { prefs.getString("uniqueid", null) } returns "7b5d0738cbb54d3e"
                    every { ctx.getSharedPreferences(any(), any()) } returns prefs
                },
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            discovery = discovery,
            gateway = gateway,
            identity = mockk<MoonlightIdentity>(relaxed = true),
            store = store,
            bindings = mockk(relaxed = true),
            hostFacts = facts,
        )

    // ── Pairing ────────────────────────────────────────────────────────────────

    // THE SYMPTOM-B REGRESSION. The host authorises by client certificate, so a device
    // that forgot a host the host still trusts is answered without a PIN. That answer used
    // to be emitted and thrown away: nothing was written, the row kept saying Not paired,
    // and the only trace of the whole action was a /serverinfo in the host's own log.
    @Test
    fun `a host that already trusts this device is recorded, not just announced`() =
        runTest(dispatcher) {
            val seen = mutableListOf<MoonlightConnectionEvent>()
            val collector = launch { manager.events.toList(seen) }
            dispatcher.scheduler.runCurrent()

            assertTrue(manager.pairHost(host))
            dispatcher.scheduler.advanceUntilIdle()

            val record = rows[host.id]
            assertNotNull("the confirmed pairing has to persist", record)
            assertTrue("a confirmed pairing is a pairing", record!!.paired)
            assertEquals(host.address, record.address)
            assertTrue(seen.any { it is MoonlightConnectionEvent.Paired })
            collector.cancel()
        }

    @Test
    fun `confirming trust needs no PIN exchange at all`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 0) { gateway.getHttpOn(any(), match { it.contains("/pair") }, any()) }
        }

    // The host was verified this visit, which is the only proof there is that the pairing
    // stands; the hosts screen reads it so a successful pair visibly changes the row.
    @Test
    fun `a confirmed host is marked verified for this process`() =
        runTest(dispatcher) {
            assertFalse(host.id in manager.verifiedHostIds.value)

            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(host.id in manager.verifiedHostIds.value)
        }

    @Test
    fun `a host that refuses phase 1 fails with a reason and writes nothing`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns unreachable()
            every { gateway.getHttpOn(any(), match { it.contains("/pair") }, any()) } returns reply("""<root status_code="400"/>""")
            val seen = mutableListOf<MoonlightConnectionEvent>()
            val collector = launch { manager.events.toList(seen) }
            dispatcher.scheduler.runCurrent()

            assertFalse(manager.pairHost(host))
            dispatcher.scheduler.advanceUntilIdle()

            val failure = seen.filterIsInstance<MoonlightConnectionEvent.PairingFailed>().single()
            assertTrue("the reason has to name the step", failure.reason.contains("phase 1"))
            assertNull(rows[host.id])
            collector.cancel()
        }

    @Test
    fun `a PIN is offered before phase 1 blocks on the human`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns unreachable()
            every { gateway.getHttpOn(any(), match { it.contains("/pair") }, any()) } returns reply("""<root status_code="400"/>""")
            val seen = mutableListOf<MoonlightConnectionEvent>()
            val collector = launch { manager.events.toList(seen) }
            dispatcher.scheduler.runCurrent()

            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            val pin = seen.filterIsInstance<MoonlightConnectionEvent.PairingPinReady>().single()
            assertEquals(4, pin.pin.length)
            collector.cancel()
        }

    // ── Forget ─────────────────────────────────────────────────────────────────

    @Test
    fun `forget leaves no record, no pin and no verification behind`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            assertNotNull(rows[host.id])

            manager.forget(host.id)
            dispatcher.scheduler.advanceUntilIdle()

            assertNull("the record must go", rows[host.id])
            assertFalse("the verification must go", host.id in manager.verifiedHostIds.value)
            assertTrue("the discovery row must go", manager.discovered.value.none { it.id == host.id })
            assertNull("the connection must go", manager.get(host.id))
            // The pin used to survive a forget, so a host that rotated its certificate
            // afterwards was refused with no way past it from inside the app.
            verify { gateway.forgetPin(host.id) }
        }

    // B6. Nothing about a forgotten host may outlive it, including what it last said about itself:
    // a connection made to the same address later showed it in the diagnostics until the host
    // answered again, and for good when it did not.
    @Test
    fun `forget leaves nothing of what the host last said about itself`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            manager.probe(host)
            dispatcher.scheduler.advanceUntilIdle()
            assertNotNull(facts.factsFor(host.id))

            manager.forget(host.id)
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(facts.factsFor(host.id))
        }

    @Test
    fun `forgetting a host with a live session closes the app it is running`() =
        runTest(dispatcher) {
            bindOnePad()

            manager.forget(host.id)
            goLive()
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { gateway.getHttps(match { it.contains("/cancel") }, any()) }
        }

    // The cancel rides mutual TLS, so it has to go out while the pin is still there. Drop
    // the pin first and the handshake trusts the host on first use and writes a new pin
    // straight back over the forget.
    @Test
    fun `the app is closed before the pin that authenticates the closing is dropped`() =
        runTest(dispatcher) {
            bindOnePad()

            manager.forget(host.id)
            goLive()
            dispatcher.scheduler.advanceUntilIdle()

            verifyOrder {
                gateway.getHttps(match { it.contains("/cancel") }, any())
                gateway.forgetPin(host.id)
            }
        }

    @Test
    fun `forgetting a host that never had a session cancels nothing`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            manager.forget(host.id)
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 0) { gateway.getHttps(match { it.contains("/cancel") }, any()) }
        }

    // ── Re-pairing after forget: the exact state the user was stranded in ──────

    // Pair, forget, pair again. The host never stops trusting this device (the protocol has
    // no unpair verb), so the second pairing takes the confirm branch, and before the fix
    // that branch wrote nothing: the user could press Pair forever with no change anywhere.
    @Test
    fun `pairing again after a forget puts the two sides back into agreement`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            manager.forget(host.id)
            dispatcher.scheduler.advanceUntilIdle()
            assertNull(rows[host.id])

            assertTrue(manager.pairHost(host))
            dispatcher.scheduler.advanceUntilIdle()

            assertNotNull("the second pairing has to restore the record", rows[host.id])
            assertTrue(rows[host.id]!!.paired)
            assertTrue(host.id in manager.verifiedHostIds.value)
        }

    // ── Discovery ──────────────────────────────────────────────────────────────

    // THE SYMPTOM-A REGRESSION. A scan used to assign its result outright, so a browse that
    // missed erased every host that was only ever discovered, and a binding pointing at one
    // lost its connection summary, its pads and its session with it.
    @Test
    fun `a scan that finds nothing keeps what the last scan found`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(host.id), manager.discovered.value.map { it.id })

            coEvery { discovery.discover(any()) } returns emptyList()
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf(host.id), manager.discovered.value.map { it.id })
        }

    @Test
    fun `a scan that throws keeps what the last scan found`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            coEvery { discovery.discover(any()) } throws java.io.IOException("no multicast")
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf(host.id), manager.discovered.value.map { it.id })
        }

    // The scan is a bounded browse and not a subscription: it ends on its own, and a
    // second press while one is in flight is the state the user already asked for.
    @Test
    fun `a scan runs for a bounded time and only one at a time`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)

            manager.startDiscovery()
            manager.startDiscovery()
            assertTrue("the header spins while the browse runs", manager.isScanning.value)
            dispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { discovery.discover(match { it in 1..MAX_SCAN_MS }) }
            assertFalse("the scan has to end on its own", manager.isScanning.value)
        }

    // Typing an address is durable interest, and a browse that misses it afterwards is
    // not evidence of anything: the record and the row both have to outlive one.
    @Test
    fun `a manually added host outlives a scan that does not find it`() =
        runTest(dispatcher) {
            manager.addManualHost("192.168.68.98", MoonlightHost.DEFAULT_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()
            val id =
                manager.discovered.value
                    .single()
                    .id

            coEvery { discovery.discover(any()) } returns emptyList()
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            assertNotNull("the record is the durable copy", rows[id])
            assertEquals(listOf(id), manager.discovered.value.map { it.id })
        }

    @Test
    fun `a re-scan refreshes a host in place instead of duplicating it`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            coEvery { discovery.discover(any()) } returns listOf(host.copy(name = "PC renamed"))
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf("PC renamed"), manager.discovered.value.map { it.name })
        }

    // Typing an address is durable intent, so the host outlives the discovery list it would
    // otherwise be the only copy of.
    @Test
    fun `a manually added host is remembered without claiming a pairing`() =
        runTest(dispatcher) {
            manager.addManualHost("192.168.68.98", MoonlightHost.DEFAULT_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val record = rows.values.single()
            assertEquals("192.168.68.98", record.address)
            assertFalse("adding is not pairing", record.paired)
        }

    // MOON-D6. A scan finds the host by its address alone, since no host publishes its uniqueid
    // over mDNS, and a typed address is answered with one. Keying on that answer made two rows,
    // two records and two pins out of one machine.
    @Test
    fun `a host found by a scan and then added by its address is one host`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            manager.addManualHost(host.address, host.httpPort)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf(host.id), manager.discovered.value.map { it.id })
            assertEquals(listOf(host.id), rows.keys.toList())
        }

    @Test
    fun `a host added by its address and then found by a scan is one host`() =
        runTest(dispatcher) {
            manager.addManualHost(host.address, host.httpPort)
            dispatcher.scheduler.advanceUntilIdle()

            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf(host.id), manager.discovered.value.map { it.id })
            assertEquals(listOf(host.id), rows.keys.toList())
        }

    // The typed address is answered with the uniqueid, which a host remembered from a scan has never
    // been asked for.
    @Test
    fun `adding by address records the uniqueid of a host already remembered from a scan`() =
        runTest(dispatcher) {
            manager.rememberInterest(host)
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("", rows.getValue(host.id).uniqueId)

            manager.addManualHost(host.address, host.httpPort)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals("host-1", rows.getValue(host.id).uniqueId)
        }

    @Test
    fun `an address nothing answers is reported and not remembered`() =
        runTest(dispatcher) {
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()
            val seen = mutableListOf<MoonlightConnectionEvent>()
            val collector = launch { manager.events.toList(seen) }
            dispatcher.scheduler.runCurrent()

            manager.addManualHost("192.168.68.5", MoonlightHost.DEFAULT_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val noHost = MoonlightError.NoHostAnswered("192.168.68.5", MoonlightHost.DEFAULT_HTTP_PORT)
            assertTrue(MoonlightConnectionEvent.Error(noHost) in seen)
            assertTrue(rows.isEmpty())
            collector.cancel()
        }

    // ── Durable interest ───────────────────────────────────────────────────────

    @Test
    fun `remembering interest never promotes a host to paired`() =
        runTest(dispatcher) {
            manager.rememberInterest(host)
            dispatcher.scheduler.advanceUntilIdle()

            assertFalse(rows.getValue(host.id).paired)
        }

    @Test
    fun `remembering interest never demotes a host that is already paired`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            manager.rememberInterest(host)
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(rows.getValue(host.id).paired)
        }

    @Test
    fun `a host known only from a scan can be remembered by id`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            manager.rememberInterest(host.id)
            dispatcher.scheduler.advanceUntilIdle()

            assertNotNull(rows[host.id])
        }

    // ── The app pick ───────────────────────────────────────────────────────────

    // The pick used to be dropped for any host with no record, which was every host the
    // user had only discovered: the row rendered as chosen and the session then started
    // whatever the host listed first.
    @Test
    fun `an app picked on a host with no record yet is kept`() =
        runTest(dispatcher) {
            coEvery { discovery.discover(any()) } returns listOf(host)
            manager.startDiscovery()
            dispatcher.scheduler.advanceUntilIdle()

            manager.rememberApp(host.id, "1", "Desktop")
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals("1", manager.rememberedAppId(host.id))
            assertEquals("Desktop", manager.rememberedAppName(host.id))
        }

    // The host's app list is its own word on what it can start; the pick is the user's and stays.
    @Test
    fun `an app the host no longer lists stays the pick when the host is asked`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, lastAppId = "9", lastAppName = "Removed"))

            manager.probe(host)

            assertEquals("9", rows.getValue(host.id).lastAppId)
            assertEquals("Removed", rows.getValue(host.id).lastAppName)
        }

    @Test
    fun `an app the host still lists stays the pick`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, lastAppId = "1", lastAppName = "Desktop"))

            manager.probe(host)

            assertEquals("1", rows.getValue(host.id).lastAppId)
        }

    // An app list that could not be read says nothing about the pick.
    @Test
    fun `a pick stays when the host's app list cannot be read`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, lastAppId = "9", lastAppName = "Removed"))
            every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns MoonlightHttpGateway.Reply(status = 401, body = "")

            manager.probe(host)

            assertEquals("9", rows.getValue(host.id).lastAppId)
        }

    // A reply cut off mid-list parses as no apps at all, which is not the host saying it dropped one.
    @Test
    fun `a pick stays when the host's app list does not parse`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, lastAppId = "9", lastAppName = "Removed"))
            every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns reply(CUT_OFF_APP_LIST)

            manager.probe(host)

            assertEquals("9", rows.getValue(host.id).lastAppId)
        }

    // A host refuses in the body as often as in the status line, and a refusal lists no apps.
    @Test
    fun `a pick stays when the host refuses its app list in the body`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, lastAppId = "9", lastAppName = "Removed"))
            every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns reply(REFUSED_IN_THE_BODY)

            manager.probe(host)

            assertEquals("9", rows.getValue(host.id).lastAppId)
        }

    @Test
    fun `an app list the host refuses in the body is reported as not loaded`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns reply(REFUSED_IN_THE_BODY)

            val probe = manager.probe(host)

            assertTrue(probe.appsFailed)
            assertFalse(probe.appsFetched)
        }

    @Test
    fun `an app picked on a paired host does not disturb its trust`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            manager.rememberApp(host.id, "7", "Steam")
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(rows.getValue(host.id).paired)
            assertEquals("7", rows.getValue(host.id).lastAppId)
        }

    // ── Probe verdicts ─────────────────────────────────────────────────────────

    @Test
    fun `a paired host that stops answering is remembered, not unknown`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            assertEquals(MoonlightTrustState.REMEMBERED, manager.probe(host).trust)
        }

    // A record written for interest is not a pairing, so the honest verdict for a host
    // nothing answers for is still "never paired".
    @Test
    fun `a host remembered only as interest reads as unreachable when it goes quiet`() =
        runTest(dispatcher) {
            manager.rememberInterest(host)
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            assertEquals(MoonlightTrustState.UNREACHABLE, manager.probe(host).trust)
        }

    @Test
    fun `a host that answers unpaired over mutual TLS with a pairing stored has lost trust`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns reply(unpairedInfo)

            assertEquals(MoonlightTrustState.TRUST_LOST, manager.probe(host).trust)
        }

    @Test
    fun `a host that answers unpaired over mutual TLS with nothing stored has never paired`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns reply(unpairedInfo)

            assertEquals(MoonlightTrustState.NOT_PAIRED, manager.probe(host).trust)
        }

    // THE ONE THAT MATTERS. The live host answers every plaintext caller PairStatus 0,
    // including for a device it is holding a pairing for, and only tells the truth over
    // mutual TLS. Gating the probe on the plaintext field meant it could never return
    // PAIRED, and openStream only launches on PAIRED, so no session could ever start.
    @Test
    fun `a plaintext PairStatus of zero does not stop a paired host being paired`() =
        runTest(dispatcher) {
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns reply(unpairedInfo)
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns reply(pairedInfo)

            val probe = manager.probe(host)

            assertEquals(MoonlightTrustState.PAIRED, probe.trust)
            assertTrue(probe.appsFetched)
        }

    @Test
    fun `a host that will not answer plaintext at all is never asked over mutual TLS`() =
        runTest(dispatcher) {
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            manager.probe(host)

            verify(exactly = 0) { gateway.getHttps(match { it.contains("/serverinfo") }, any()) }
        }

    @Test
    fun `a host answering under a new identity is replaced, not merely untrusted`() =
        runTest(dispatcher) {
            manager.pairHost(host.copy(uniqueId = "host-1"))
            dispatcher.scheduler.advanceUntilIdle()
            val replaced =
                """<root status_code="200"><uniqueid>host-2</uniqueid><PairStatus>1</PairStatus>
                   <currentgame>0</currentgame></root>"""
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns reply(replaced)

            assertEquals(
                MoonlightTrustState.REPLACED,
                manager.probe(host.copy(uniqueId = "host-1")).trust,
            )
        }

    // MOON-D6. The uniqueid is the witness that tells the machine that was paired from another one
    // at the same address, so the first answer a remembered host gives has to be kept.
    @Test
    fun `the first answer a remembered host gives records its uniqueid`() =
        runTest(dispatcher) {
            manager.rememberInterest(host)
            dispatcher.scheduler.advanceUntilIdle()

            manager.probe(host)

            assertEquals("host-1", rows.getValue(host.id).uniqueId)
        }

    // MOON-D6. A host paired from a scan used to be remembered with no uniqueid at all, so a rebuild
    // behind the same address could only ever read as trust lost, and "pair again" as the answer to
    // a pairing the host had merely forgotten.
    @Test
    fun `a rebuilt host remembered from a scan reads as replaced, not as untrusted`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns reply(rebuiltInfo)
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            assertEquals(MoonlightTrustState.REPLACED, manager.probe(host).trust)
        }

    // A pairing that cannot ask the host who it is has nothing better to write than what it knew.
    @Test
    fun `a pairing that cannot ask the host its uniqueid keeps the one remembered`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, uniqueId = "host-1"))
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals("host-1", rows.getValue(host.id).uniqueId)
        }

    // MOON-D6. A screen hands over the host as it read it, which can be from before the last pairing
    // recorded another machine; only the host's own answer may change which machine is remembered.
    @Test
    fun `a pairing that cannot ask the host its uniqueid keeps the one remembered over the one it is handed`() =
        runTest(dispatcher) {
            store.put(RememberedMoonlight(id = host.id, name = "PC", address = host.address, uniqueId = "host-2", paired = true))
            every { gateway.getHttp(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            manager.pairHost(host.copy(uniqueId = "host-1"))
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals("host-2", rows.getValue(host.id).uniqueId)
        }

    @Test
    fun `a host that will not answer mutual TLS has lost trust once it was paired`() =
        runTest(dispatcher) {
            manager.pairHost(host)
            dispatcher.scheduler.advanceUntilIdle()
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            assertEquals(MoonlightTrustState.TRUST_LOST, manager.probe(host).trust)
        }

    @Test
    fun `a host that will not answer mutual TLS and never was paired is simply not paired`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/serverinfo") }, any()) } returns unreachable()

            assertEquals(MoonlightTrustState.NOT_PAIRED, manager.probe(host).trust)
        }

    @Test
    fun `a paired host whose app list will not load still reads as paired`() =
        runTest(dispatcher) {
            every { gateway.getHttps(match { it.contains("/applist") }, any()) } returns
                MoonlightHttpGateway.Reply(status = 401, body = "")

            val probe = manager.probe(host)

            assertEquals(MoonlightTrustState.PAIRED, probe.trust)
            assertTrue(probe.appsFailed)
            assertFalse(probe.appsFetched)
        }

    // Pair and claim a pad, with a launch the host refuses in the body so nothing reaches
    // a socket and NOTHING has cancelled anything yet. The stream itself arrives from
    // [goLive], because a cancel sent by the setup path would answer these tests for them.
    private suspend fun bindOnePad() {
        every { gateway.getHttps(match { it.contains("/launch") }, any()) } returns
            reply("""<root status_code="401" status_message="Unauthorized"/>""")
        manager.pairHost(host)
        dispatcher.scheduler.advanceUntilIdle()
        manager.applyDesired(
            mapOf(
                host.id to
                    listOf(
                        MoonlightPadRequest(slotId = "a", emulatedType = 1, capabilities = 0x03, supportedButtons = 0xFFFF),
                    ),
            ),
        )
        dispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 0) { gateway.getHttps(match { it.contains("/cancel") }, any()) }
    }

    // The same seam the stream setup uses once the control channel answers. Queued after
    // whatever the caller asked for, so the receive pump cannot end the session first.
    private fun goLive() {
        manager.get(host.id)!!.markLive(mockk<MoonlightControlSession>(relaxed = true), "1", "Desktop")
        assertEquals(MoonlightSessionState.Live, manager.get(host.id)?.state?.value)
    }

    private companion object {
        // Anything longer than this is a subscription, not a scan.
        const val MAX_SCAN_MS = 10_000
        const val CUT_OFF_APP_LIST = """<root status_code="200"><App><AppTitle>Desktop</AppTitle><ID>1</ID></App><App><AppTi"""
        const val REFUSED_IN_THE_BODY =
            """<root status_code="401" status_message="The client is not authorized. Certificate verification failed."/>"""
    }

    @Test
    fun `remembering interest in an unknown host writes nothing`() =
        runTest(dispatcher) {
            manager.rememberInterest("moonlight:uid:ghost")
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(rows.isEmpty())
        }
}
