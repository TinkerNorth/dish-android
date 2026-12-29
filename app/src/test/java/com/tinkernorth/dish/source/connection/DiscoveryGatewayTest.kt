// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.source.connection.MdnsDiscovery
import com.tinkernorth.dish.ui.common.discoverySourceLabelRes
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    fun cancellingDiscoverServersCancelsBroadcastAndReleasesDiscoveryMutex() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val entered = CompletableDeferred<Unit>()
            val cancelled = AtomicBoolean(false)
            val fakeBroadcast =
                FakeSatelliteBroadcastDiscovery(
                    entered = entered,
                    cancelled = cancelled,
                    hold = CompletableDeferred(),
                )
            val mdnsHold = CompletableDeferred<Unit>()
            val mdns =
                mockk<MdnsDiscovery>().also { mock ->
                    coEvery { mock.discover(any()) } coAnswers {
                        mdnsHold.await()
                        emptyList()
                    }
                }
            val gateway = DiscoveryGateway(mdns, mockk(relaxed = true), dispatcher, fakeBroadcast)

            val scanJob = launch { gateway.discoverServers(9879, 4000) }
            advanceUntilIdle()
            assertTrue("Broadcast discovery should have started", entered.isCompleted)

            scanJob.cancel()
            advanceUntilIdle()

            assertTrue(cancelled.get())
            assertTrue(scanJob.isCancelled)

            // Verify discoveryMutex was released and subsequent scan succeeds cleanly.
            val nextBroadcast =
                FakeSatelliteBroadcastDiscovery(
                    result = listOf(DiscoveredServer(name = "Den", ip = "10.0.0.8", machineId = "m1")),
                )
            coEvery { mdns.discover(any()) } returns emptyList()
            val cleanGateway = DiscoveryGateway(mdns, mockk(relaxed = true), dispatcher, nextBroadcast)
            val servers = cleanGateway.discoverServers(9879, 4000)
            assertEquals(1, servers.size)
            assertEquals("Den", servers.single().name)
        }

    @Test
    fun decodeSatelliteBeaconUsesRealSenderIpAndIgnoresSpoofedIpOrBracesInName() {
        val raw =
            """{"service":"satellite","name":"Living } Room","ip":"1.2.3.4","udpPort":9876,""" +
                """"pairPort":9443,"httpPort":9443,"machineId":"mid-42"}"""
        val decoded = decodeSatelliteBeacon(raw, senderIp = "192.168.1.50")
        assertEquals("Living } Room", decoded?.name)
        assertEquals("192.168.1.50", decoded?.ip)
        assertEquals("mid-42", decoded?.machineId)
        assertNull(decodeSatelliteBeacon("""{"service":"other","name":"PC"}""", "192.168.1.50"))
        assertNull(decodeSatelliteBeacon("""{malformed""", "192.168.1.50"))
    }

    @Test
    fun udpBroadcastDiscoveryIsolatesMalformedPacketsFromValidSatelliteBeacons() =
        runBlocking(Dispatchers.IO) {
            val boundPort = AtomicInteger(0)
            val boundLatch = CountDownLatch(1)
            val discovery =
                UdpSatelliteBroadcastDiscovery { port ->
                    boundPort.set(port)
                    boundLatch.countDown()
                }
            var found: List<DiscoveredServer> = emptyList()
            val scanJob = launch { found = discovery.discover(port = 0, timeoutMs = 400) }
            assertTrue("UDP discovery socket should bind", boundLatch.await(2, TimeUnit.SECONDS))

            DatagramSocket().use { tx ->
                val loop = InetAddress.getByName("127.0.0.1")
                val port = boundPort.get()
                val garbage = """{"service":"satellite","name":"broken""".toByteArray()
                val valid = """{"service":"satellite","name":"Desk } PC","ip":"9.9.9.9","machineId":"m1"}""".toByteArray()
                tx.send(DatagramPacket(garbage, garbage.size, loop, port))
                tx.send(DatagramPacket(valid, valid.size, loop, port))
                tx.send(DatagramPacket(valid, valid.size, loop, port))
            }
            scanJob.join()

            assertEquals(1, found.size)
            assertEquals("Desk } PC", found.single().name)
            assertEquals("127.0.0.1", found.single().ip)
        }

    @Test
    fun udpBroadcastDiscoveryReturnsEmptyOnInvalidPortAndCancelsPromptlyWhileBlocked() =
        runBlocking(Dispatchers.IO) {
            val boundLatch = CountDownLatch(1)
            val discovery = UdpSatelliteBroadcastDiscovery { boundLatch.countDown() }
            assertEquals(emptyList<DiscoveredServer>(), discovery.discover(port = -1, timeoutMs = 100))
            assertEquals(emptyList<DiscoveredServer>(), discovery.discover(port = 70_000, timeoutMs = 100))
            assertEquals(emptyList<DiscoveredServer>(), discovery.discover(port = 0, timeoutMs = 0))

            val startNs = System.nanoTime()
            val scanJob = launch { discovery.discover(port = 0, timeoutMs = 5_000) }
            assertTrue("UDP discovery socket should bind", boundLatch.await(2, TimeUnit.SECONDS))
            scanJob.cancel()
            scanJob.join()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue(scanJob.isCancelled)
            assertTrue("Cancellation should close socket promptly, took ${elapsedMs}ms", elapsedMs < 1_000L)
        }

    private class FakeSatelliteBroadcastDiscovery(
        private val entered: CompletableDeferred<Unit>? = null,
        private val cancelled: AtomicBoolean = AtomicBoolean(false),
        private val hold: CompletableDeferred<Unit>? = null,
        private val result: List<DiscoveredServer> = emptyList(),
    ) : SatelliteBroadcastDiscovery {
        override suspend fun discover(
            port: Int,
            timeoutMs: Int,
        ): List<DiscoveredServer> {
            entered?.complete(Unit)
            try {
                hold?.await()
            } finally {
                if (hold != null) cancelled.set(true)
            }
            return result
        }
    }
}
