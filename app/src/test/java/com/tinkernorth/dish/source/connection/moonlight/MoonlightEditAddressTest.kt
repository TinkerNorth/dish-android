// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.foldedRecords
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightEditAddressTest {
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
    ): String =
        """<root status_code="200"><hostname>$hostname</hostname><uniqueid>$uniqueId</uniqueid><HttpsPort>$httpsPort</HttpsPort></root>"""

    private fun buildManager(
        testScope: TestScope,
        gateway: MoonlightHttpGateway,
    ): MoonlightConnectionManager {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        return MoonlightConnectionManager(
            context = mockk<Context>(relaxed = true),
            scope = testScope.backgroundScope,
            ioDispatcher = dispatcher,
            discovery = mockk(relaxed = true),
            gateway = gateway,
            identity = mockk<MoonlightIdentity>(relaxed = true),
            store = store,
            bindings = bindings,
        )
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
        runTest {
            val idA = moonlightHostIdFor("192.168.1.10", 47989)
            val idB = moonlightHostIdFor("192.168.1.20", 47989)
            rows[idA] = RememberedMoonlight(idA, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            rows[idB] = RememberedMoonlight(idB, "PC B", "192.168.1.20", 47989, 47984, "UID-B", paired = true)
            pinned[idA] = "fp-a"
            pinned[idB] = "fp-b"
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            val mgr = buildManager(this, gateway)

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
        runTest {
            val idA = moonlightHostIdFor("192.168.1.10", 47989)
            rows[idA] = RememberedMoonlight(idA, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            pinned[idA] = "fp-a"
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            every { gateway.getHttp(any(), any()) } returns MoonlightHttpGateway.Reply(0, "")
            val mgr = buildManager(this, gateway)

            val result = mgr.updateRememberedAddress(idA, "192.168.1.99", 47989)

            assertEquals(
                MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered("192.168.1.99", 47989)),
                result,
            )
            assertNotNull(rows[idA])
            assertEquals("fp-a", pinned[idA])
        }

    @Test
    fun `updateRememberedAddress refreshes httpsPort, retargets before removing oldHostId, and preserves pairing when pins agree`() =
        runTest {
            val oldId = moonlightHostIdFor("192.168.1.10", 47989)
            val newId = moonlightHostIdFor("192.168.1.30", 47989)
            rows[oldId] = RememberedMoonlight(oldId, "PC A", "192.168.1.10", 47989, 47984, "UID-A", paired = true)
            storedBindings["pad-desc"] = RememberedBinding("pad-desc", oldId, 1)
            pinned[oldId] = "fp-a"
            val gateway =
                mockk<MoonlightHttpGateway>(relaxed = true).apply {
                    every { getHttp(any(), any()) } returns
                        MoonlightHttpGateway.Reply(200, serverInfoXml(uniqueId = "UID-A", httpsPort = 48984))
                    every { foldPins(oldId, newId, oldId) } answers {
                        val p = pinned.remove(oldId)
                        if (p != null) pinned[newId] = p
                        true
                    }
                }
            val mgr = buildManager(this, gateway)
            var oldStillPresentDuringRetarget = false
            var newAlreadyPresentDuringRetarget = false

            val result =
                mgr.updateRememberedAddress(
                    oldHostId = oldId,
                    address = "192.168.1.30",
                    httpPort = MoonlightHost.DEFAULT_HTTP_PORT,
                    beforeRemoveOld = { from, to ->
                        assertEquals(oldId, from)
                        assertEquals(newId, to)
                        oldStillPresentDuringRetarget = rows.containsKey(oldId)
                        newAlreadyPresentDuringRetarget = rows.containsKey(newId)
                    },
                )

            assertTrue(oldStillPresentDuringRetarget)
            assertTrue(newAlreadyPresentDuringRetarget)
            val added = result as MoonlightManualAddResult.Added
            assertTrue(added.alreadyPaired)
            assertEquals(48984, added.host.httpsPort)
            assertNull(rows[oldId])
            assertEquals(48984, rows[newId]?.httpsPort)
            assertEquals(newId, storedBindings["pad-desc"]?.hostId)
            assertEquals("fp-a", pinned[newId])
        }

    @Test
    fun `updateRememberedAddress clears paired when uniqueId changes or stray target pin disagrees`() =
        runTest {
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
            val mgr = buildManager(this, gateway)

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
