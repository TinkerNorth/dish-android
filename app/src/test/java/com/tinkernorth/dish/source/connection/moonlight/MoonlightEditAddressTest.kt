// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.core.net.moonlight.foldedRecords
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightEditAddressTest {
    private val dispatcher = StandardTestDispatcher()
    private val rows = linkedMapOf<String, RememberedMoonlight>()
    private val pinned = linkedMapOf<String, String>()
    private val storedBindings = linkedMapOf<String, RememberedBinding>()

    private val store =
        mockk<RememberedMoonlightRepository>(relaxed = true).also { repo ->
            every { repo.get(any()) } answers { rows[firstArg()] }
            every { repo.all() } answers { rows.values.toList() }
            every { repo.entries } returns MutableStateFlow(emptyList())
            every { repo.put(any()) } answers {
                val r = firstArg<RememberedMoonlight>()
                rows[r.id] = r
            }
            every { repo.remove(any()) } answers { rows.remove(firstArg<String>()) }
        }
    private val bindings =
        mockk<MoonlightBindingRepository>(relaxed = true).apply {
            every { forHost(any()) } answers {
                val hostId = firstArg<String>()
                storedBindings.values.filter { it.hostId == hostId }
            }
            every { put(any()) } answers {
                val b = firstArg<RememberedBinding>()
                storedBindings[b.descriptor] = b
            }
        }

    private fun serverInfoXml(
        uniqueId: String = "UID-1",
        httpsPort: Int = 47984,
        hostname: String = "Gaming PC",
        pairStatus: Int = 1,
    ): String =
        """<root status_code="200"><hostname>$hostname</hostname><uniqueid>$uniqueId</uniqueid>""" +
            """<HttpsPort>$httpsPort</HttpsPort><PairStatus>$pairStatus</PairStatus><currentgame>0</currentgame></root>"""

    private fun buildManager(gateway: MoonlightHttpGateway): MoonlightConnectionManager {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString("uniqueid", null) } returns "0123456789abcdef"
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns prefs
        return MoonlightConnectionManager(
            context = context,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            discovery = mockk(relaxed = true),
            gateway = gateway,
            identity = mockk<MoonlightIdentity>(relaxed = true),
            store = store,
            bindings = bindings,
        )
    }

    private suspend fun <T> TestScope.runWhileHostLive(
        mgr: MoonlightConnectionManager,
        hostId: String,
        beforeAction: () -> Unit = {},
        action: suspend () -> T,
    ): T {
        val pad =
            MoonlightPadRequest(
                slotId = "pad-1",
                emulatedType = XBOX,
                capabilities = 0x03,
                supportedButtons = 0xFFFF,
            )
        mgr.applyDesired(mapOf(hostId to listOf(pad)))
        dispatcher.scheduler.advanceUntilIdle()
        beforeAction()
        val conn = requireNotNull(mgr.get(hostId))
        val pending = async { action() }
        conn.markLive(mockk<MoonlightControlSession>(relaxed = true), "1", "Desktop")
        assertEquals(MoonlightSessionState.Live, conn.state.value)
        dispatcher.scheduler.advanceUntilIdle()
        return pending.await()
    }

    @Test
    fun `foldedRecords clears paired when filed is null and pinsAgree is false`() {
        val refiled =
            RememberedMoonlight(
                id = moonlightHostIdFor("192.168.1.30", 47989),
                name = "Desk",
                address = "192.168.1.30",
                httpPort = 47989,
                httpsPort = 47984,
                uniqueId = "UID-1",
                paired = true,
            )
        assertFalse(foldedRecords(filed = null, refiled = refiled, pinsAgree = false).paired)
        assertTrue(foldedRecords(filed = null, refiled = refiled, pinsAgree = true).paired)
    }

    @Test
    fun `updateRememberedAddress rejects sibling collision without touching any pin or probing`() =
        runTest(dispatcher) {
            val idA = moonlightHostIdFor("192.168.1.10", 47989)
            val idB = moonlightHostIdFor("192.168.1.20", 47989)
            rows[idA] = RememberedMoonlight(idA, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            rows[idB] = RememberedMoonlight(idB, "PC B", "192.168.1.20", 47989, 47984, "UID-B", paired = true)
            pinned[idA] = "fp-a"
            pinned[idB] = "fp-b"
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            val mgr = buildManager(gateway)

            val result = mgr.updateRememberedAddress(idA, "192.168.1.20", 47989)

            assertEquals(
                MoonlightManualAddResult.Failed(MoonlightError.AddressAlreadyInUse("192.168.1.20", 47989)),
                result,
            )
            assertEquals("fp-a", pinned[idA])
            assertEquals("fp-b", pinned[idB])
            verify(exactly = 0) { gateway.getHttp(any(), any()) }
            verify(exactly = 0) { gateway.foldPins(any(), any(), any()) }
        }

    @Test
    fun `updateRememberedAddress fails cleanly when new address does not answer serverinfo`() =
        runTest(dispatcher) {
            val idA = moonlightHostIdFor("192.168.1.10", 47989)
            rows[idA] = RememberedMoonlight(idA, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            pinned[idA] = "fp-a"
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            every { gateway.getHttp(any(), any()) } returns MoonlightHttpGateway.Reply(0, "")
            val mgr = buildManager(gateway)

            val result = mgr.updateRememberedAddress(idA, "192.168.1.99", 47989)

            assertEquals(
                MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered("192.168.1.99", 47989)),
                result,
            )
            assertNotNull(rows[idA])
            assertEquals("fp-a", pinned[idA])
        }

    private fun liveSessionGateway(
        httpsServerInfo: () -> String,
        httpServerInfo: () -> String,
        recordCancel: (url: String, pinHostId: String) -> Unit,
    ): MoonlightHttpGateway =
        mockk<MoonlightHttpGateway>(relaxed = true).apply {
            every { getHttp(any(), any()) } answers { MoonlightHttpGateway.Reply(200, httpServerInfo()) }
            every { getHttps(match { it.contains("/serverinfo") }, any()) } answers {
                MoonlightHttpGateway.Reply(200, httpsServerInfo())
            }
            every { getHttps(match { it.contains("/applist") }, any()) } returns MoonlightHttpGateway.Reply(200, APP_LIST_XML)
            every { getHttps(match { it.contains("/launch") }, any()) } returns MoonlightHttpGateway.Reply(200, REFUSED_LAUNCH_XML)
            every { getHttps(match { it.contains("/cancel") }, any()) } answers {
                recordCancel(firstArg(), secondArg())
                MoonlightHttpGateway.Reply(200, CANCEL_OK_XML)
            }
        }

    private fun pairedHostRow(
        id: String,
        address: String = "192.168.1.10",
    ) = RememberedMoonlight(
        id = id,
        name = "PC A",
        address = address,
        httpPort = 47989,
        httpsPort = 47984,
        uniqueId = "UID-A",
        lastAppId = "1",
        lastAppName = "Desktop",
        paired = true,
    )

    @Test
    fun `updateRememberedAddress cancels live session BEFORE foldPins so cancel verifies against intact old pin`() =
        runTest(dispatcher) {
            val oldId = moonlightHostIdFor("192.168.1.10", 47989)
            val newId = moonlightHostIdFor("192.168.1.30", 47989)
            rows[oldId] = pairedHostRow(oldId)
            storedBindings["pad-desc"] = RememberedBinding("pad-desc", oldId, 1)
            pinned[oldId] = "fp-a"
            val callOrder = mutableListOf<String>()
            var pinPresentDuringCancel = false
            val gateway =
                liveSessionGateway(
                    httpsServerInfo = { serverInfoXml(uniqueId = "UID-A", httpsPort = 47984) },
                    httpServerInfo = { serverInfoXml(uniqueId = "UID-A", httpsPort = 48984) },
                    recordCancel = { url, pinHostId ->
                        pinPresentDuringCancel = pinned[pinHostId] == "fp-a"
                        callOrder += "cancel:$pinHostId:${url.contains(":47984/")}"
                    },
                ).apply {
                    every { foldPins(oldId, newId, oldId) } answers {
                        callOrder += "foldPins"
                        pinned.remove(oldId)?.let { pinned[newId] = it }
                        true
                    }
                }
            val mgr = buildManager(gateway)
            var oldPresentAtRetarget = false
            var newPresentAtRetarget = false

            val result =
                runWhileHostLive(mgr, oldId) {
                    mgr.updateRememberedAddress(oldId, "192.168.1.30", MoonlightHost.DEFAULT_HTTP_PORT) { from, to ->
                        assertEquals(oldId, from)
                        assertEquals(newId, to)
                        oldPresentAtRetarget = rows.containsKey(oldId)
                        newPresentAtRetarget = rows.containsKey(newId)
                        callOrder += "beforeRemoveOld"
                    }
                }

            assertTrue("old pin must still be intact when /cancel executes", pinPresentDuringCancel)
            assertEquals(listOf("cancel:$oldId:true", "foldPins", "beforeRemoveOld"), callOrder)
            assertTrue(oldPresentAtRetarget && newPresentAtRetarget)
            val added = result as MoonlightManualAddResult.Added
            assertTrue(added.alreadyPaired)
            assertEquals(48984, added.host.httpsPort)
            assertNull(rows[oldId])
            assertNull(mgr.get(oldId))
            assertEquals(48984, rows[newId]?.httpsPort)
            assertEquals(newId, storedBindings["pad-desc"]?.hostId)
            assertEquals("fp-a", pinned[newId])
        }

    @Test
    fun `updateRememberedAddress same id releases live session before pin fold on httpsPort or uniqueId change`() =
        runTest(dispatcher) {
            val hostId = moonlightHostIdFor("192.168.1.10", 47989)
            rows[hostId] = pairedHostRow(hostId)
            pinned[hostId] = "fp-a"
            val callOrder = mutableListOf<String>()
            var nextHttpsInfo = serverInfoXml(uniqueId = "UID-A", httpsPort = 47984)
            var nextHttpInfo = serverInfoXml(uniqueId = "UID-A", httpsPort = 48984)
            val gateway =
                liveSessionGateway(
                    httpsServerInfo = { nextHttpsInfo },
                    httpServerInfo = { nextHttpInfo },
                    recordCancel = { url, _ ->
                        callOrder += "cancel:${url.substringAfter("https://192.168.1.10:").substringBefore("/")}"
                    },
                ).apply {
                    every { forgetPin(hostId) } answers {
                        callOrder += "forgetPin:$hostId"
                        pinned.remove(hostId)
                    }
                }
            val mgr = buildManager(gateway)

            val portChanged =
                runWhileHostLive(mgr, hostId) {
                    assertTrue(hostId in mgr.verifiedHostIds.value)
                    mgr.updateRememberedAddress(hostId, "192.168.1.10", 47989)
                } as MoonlightManualAddResult.Added
            assertTrue(portChanged.alreadyPaired)
            assertEquals(48984, rows.getValue(hostId).httpsPort)
            assertEquals(listOf("cancel:47984"), callOrder)
            assertNull("stale MoonlightConnection must be evicted on httpsPort change", mgr.get(hostId))
            assertTrue(hostId in mgr.verifiedHostIds.value)

            callOrder.clear()
            nextHttpsInfo = serverInfoXml(uniqueId = "UID-A", httpsPort = 48984)
            nextHttpInfo = serverInfoXml(uniqueId = "UID-A", httpsPort = 48984)

            val replaced =
                runWhileHostLive(
                    mgr,
                    hostId,
                    beforeAction = { nextHttpInfo = serverInfoXml(uniqueId = "UID-NEW", httpsPort = 48984) },
                ) {
                    mgr.updateRememberedAddress(hostId, "192.168.1.10", 47989)
                } as MoonlightManualAddResult.Added
            assertFalse(replaced.alreadyPaired)
            assertFalse(rows.getValue(hostId).paired)
            assertEquals(listOf("cancel:48984", "forgetPin:$hostId"), callOrder)
            assertNull(mgr.get(hostId))
            assertFalse(hostId in mgr.verifiedHostIds.value)
            assertFalse(hostId in mgr.takenOverHostIds.value)
        }

    private companion object {
        const val APP_LIST_XML = """<root status_code="200"><App><AppTitle>Desktop</AppTitle><ID>1</ID></App></root>"""
        const val REFUSED_LAUNCH_XML = """<root status_code="401" status_message="Unauthorized"/>"""
        const val CANCEL_OK_XML = """<root status_code="200"><cancel>1</cancel></root>"""
    }

    @Test
    fun `updateRememberedAddress clears paired when uniqueId changes or stray target pin disagrees`() =
        runTest(dispatcher) {
            val oldId = moonlightHostIdFor("192.168.1.10", 47989)
            val newId = moonlightHostIdFor("192.168.1.40", 47989)
            rows[oldId] = RememberedMoonlight(oldId, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            pinned[oldId] = "fp-a"
            pinned[newId] = "fp-different"

            val gateway =
                mockk<MoonlightHttpGateway>(relaxed = true).apply {
                    every { getHttp(any(), any()) } returns
                        MoonlightHttpGateway.Reply(200, serverInfoXml(uniqueId = "UID-A", httpsPort = 47984))
                    every { foldPins(oldId, newId, oldId) } returns false
                }
            val mgr = buildManager(gateway)

            val disagreeResult = mgr.updateRememberedAddress(oldId, "192.168.1.40", 47989) as MoonlightManualAddResult.Added
            assertFalse(disagreeResult.alreadyPaired)
            assertFalse(rows.getValue(newId).paired)

            // Now simulate a host at newId changing uniqueId on edit.
            val nextId = moonlightHostIdFor("192.168.1.50", 47989)
            rows[newId] = rows.getValue(newId).copy(paired = true)
            every { gateway.getHttp(any(), any()) } returns
                MoonlightHttpGateway.Reply(200, serverInfoXml(uniqueId = "UID-BRAND-NEW", httpsPort = 47984))

            val replacedResult = mgr.updateRememberedAddress(newId, "192.168.1.50", 47989) as MoonlightManualAddResult.Added
            assertFalse(replacedResult.alreadyPaired)
            assertFalse(rows.getValue(nextId).paired)
            verify { gateway.forgetPin(newId) }
            verify { gateway.forgetPin(nextId) }
        }
}
