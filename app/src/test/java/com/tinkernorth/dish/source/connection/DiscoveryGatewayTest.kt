// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.source.connection.MdnsDiscovery
import com.tinkernorth.dish.ui.common.discoverySourceLabelRes
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DiscoveryGatewayTest {
    private fun server(
        name: String,
        ip: String,
        udp: Int = 9876,
    ) = DiscoveredServer(name = name, ip = ip, udpPort = udp)

    @Test
    fun broadcastOnlyServerIsTaggedBroadcast() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("A", "10.0.0.1")),
                mdns = emptyList(),
            )
        assertEquals(1, merged.size)
        assertEquals(DiscoverySource.BROADCAST, merged.first().source)
    }

    @Test
    fun mdnsOnlyServerIsTaggedMdns() {
        val merged =
            mergeDiscovered(
                broadcast = emptyList(),
                mdns = listOf(server("B", "10.0.0.2")),
            )
        assertEquals(1, merged.size)
        assertEquals(DiscoverySource.MDNS, merged.first().source)
    }

    @Test
    fun serverHeardOnBothPathsIsTaggedBoth() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("Sat", "10.0.0.9")),
                mdns = listOf(server("Sat", "10.0.0.9")),
            )
        assertEquals(1, merged.size)
        assertEquals(DiscoverySource.BOTH, merged.first().source)
    }

    @Test
    fun distinctServersFromEachPathAreKept() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("Alpha", "10.0.0.1")),
                mdns = listOf(server("Bravo", "10.0.0.2")),
            )
        assertEquals(2, merged.size)
        assertEquals(DiscoverySource.BROADCAST, merged.first { it.name == "Alpha" }.source)
        assertEquals(DiscoverySource.MDNS, merged.first { it.name == "Bravo" }.source)
    }

    @Test
    fun samePairIpDifferentPortAreDistinctEntries() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("One", "10.0.0.1", udp = 9876)),
                mdns = listOf(server("Two", "10.0.0.1", udp = 9900)),
            )
        assertEquals(2, merged.size)
    }

    @Test
    fun resultIsSortedByName() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("Zulu", "10.0.0.3"), server("Alpha", "10.0.0.1")),
                mdns = listOf(server("Mike", "10.0.0.2")),
            )
        assertEquals(listOf("Alpha", "Mike", "Zulu"), merged.map { it.name })
    }

    @Test
    fun emptyInputsYieldEmptyResult() {
        assertTrue(
            mergeDiscovered(emptyList(), emptyList()).isEmpty(),
        )
    }

    @Test
    fun discoverySourceLabelResourcesAreSetAndDistinct() {
        val labels =
            listOf(
                discoverySourceLabelRes(DiscoverySource.BROADCAST),
                discoverySourceLabelRes(DiscoverySource.MDNS),
                discoverySourceLabelRes(DiscoverySource.BOTH),
            )
        assertTrue("a discovery-source label resource is unset", labels.all { it != 0 })
        assertEquals("each discovery source needs its own label", labels.size, labels.toSet().size)
    }

    @Test
    fun serverHeardOnBothPathsKeepsTheMdnsFields() {
        val fromBroadcast = DiscoveredServer(name = "Old name", ip = "10.0.0.9", udpPort = 9876, machineId = "mid-1")
        val fromMdns = DiscoveredServer(name = "New name", ip = "10.0.0.10", udpPort = 9877, machineId = "mid-1")
        val merged = mergeDiscovered(broadcast = listOf(fromBroadcast), mdns = listOf(fromMdns))
        val row = merged.single()
        assertEquals(DiscoverySource.BOTH, row.source)
        assertEquals("New name", row.name)
        assertEquals("10.0.0.10", row.ip)
        assertEquals(9877, row.udpPort)
    }

    @Test
    fun duplicateBroadcastKeysCollapseToTheLastRow() {
        val first = DiscoveredServer(name = "Sat", ip = "10.0.0.1", machineId = "mid-1")
        val second = DiscoveredServer(name = "Sat", ip = "10.0.0.2", machineId = "mid-1")
        val merged = mergeDiscovered(broadcast = listOf(first, second), mdns = emptyList())
        assertEquals(1, merged.size)
        assertEquals("10.0.0.2", merged.single().ip)
        assertEquals(DiscoverySource.BROADCAST, merged.single().source)
    }

    @Test
    fun duplicateMdnsKeysNeverHeardByBroadcastStayMdns() {
        val first = DiscoveredServer(name = "Sat", ip = "10.0.0.1", machineId = "mid-1")
        val second = DiscoveredServer(name = "Sat", ip = "10.0.0.2", machineId = "mid-1")
        val merged = mergeDiscovered(broadcast = emptyList(), mdns = listOf(first, second))
        assertEquals(1, merged.size)
        assertEquals("10.0.0.2", merged.single().ip)
        assertEquals(DiscoverySource.MDNS, merged.single().source)
    }

    @Test
    fun duplicateMdnsKeysAlsoHeardByBroadcastAreBoth() {
        val fromBroadcast = DiscoveredServer(name = "Sat", ip = "10.0.0.1", machineId = "mid-1")
        val first = DiscoveredServer(name = "Sat", ip = "10.0.0.1", machineId = "mid-1")
        val second = DiscoveredServer(name = "Sat", ip = "10.0.0.2", machineId = "mid-1")
        val merged = mergeDiscovered(broadcast = listOf(fromBroadcast), mdns = listOf(first, second))
        assertEquals(1, merged.size)
        assertEquals("10.0.0.2", merged.single().ip)
        assertEquals(DiscoverySource.BOTH, merged.single().source)
    }

    @Test
    fun theSameHostWithoutAMachineIdIsKeyedOnItsAddress() {
        val merged =
            mergeDiscovered(
                broadcast = listOf(server("Sat", "10.0.0.9")),
                mdns = listOf(server("Sat", "10.0.0.10")),
            )
        assertEquals(2, merged.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellingDiscoverServersInvokesNativeCancelAndReleasesDiscoveryMutex() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val enteredLatch = CountDownLatch(1)
            val cancelledLatch = CountDownLatch(1)
            val resetCount = AtomicInteger(0)
            val cancelCount = AtomicInteger(0)
            val fakeBroadcast =
                FakeSatelliteBroadcastDiscovery(
                    enteredLatch = enteredLatch,
                    cancelledLatch = cancelledLatch,
                    resetCount = resetCount,
                    cancelCount = cancelCount,
                )
            val mdnsStarted = CompletableDeferred<Unit>()
            val mdnsHold = CompletableDeferred<Unit>()
            val mdns =
                mockk<MdnsDiscovery>().also { mock ->
                    coEvery { mock.discover(any()) } coAnswers {
                        mdnsStarted.complete(Unit)
                        mdnsHold.await()
                        emptyList()
                    }
                }
            val gateway = DiscoveryGateway(mdns, mockk(relaxed = true), dispatcher, fakeBroadcast)

            val scanJob = launch { gateway.discoverServers(9879, 4000) }
            advanceUntilIdle()
            assertTrue("Native broadcast discovery should have started", enteredLatch.await(1, TimeUnit.SECONDS))

            scanJob.cancel()
            advanceUntilIdle()

            assertEquals(1, cancelCount.get())
            assertTrue(scanJob.isCancelled)

            // Verify discoveryMutex was released and subsequent scan resets cancellation cleanly.
            val nextBroadcast =
                FakeSatelliteBroadcastDiscovery(
                    resetCount = resetCount,
                    payload = """[{"name":"Den","udpPort":9876,"pairPort":9443,"httpPort":9443,"machineId":"m1","ip":"10.0.0.8"}]""",
                )
            coEvery { mdns.discover(any()) } returns emptyList()
            val cleanGateway = DiscoveryGateway(mdns, mockk(relaxed = true), dispatcher, nextBroadcast)
            val servers = cleanGateway.discoverServers(9879, 4000)
            assertEquals(1, servers.size)
            assertEquals("Den", servers.single().name)
            assertFalse(resetCount.get() == 0)
        }

    private class FakeSatelliteBroadcastDiscovery(
        private val enteredLatch: CountDownLatch? = null,
        private val cancelledLatch: CountDownLatch? = null,
        private val resetCount: AtomicInteger = AtomicInteger(0),
        private val cancelCount: AtomicInteger = AtomicInteger(0),
        private val payload: String = "[]",
    ) : SatelliteBroadcastDiscovery {
        override fun resetCancellation() {
            resetCount.incrementAndGet()
        }

        override fun cancel() {
            cancelCount.incrementAndGet()
            cancelledLatch?.countDown()
        }

        override fun discover(
            port: Int,
            timeoutMs: Int,
        ): String {
            enteredLatch?.countDown()
            cancelledLatch?.await(2, TimeUnit.SECONDS)
            return payload
        }
    }
}
