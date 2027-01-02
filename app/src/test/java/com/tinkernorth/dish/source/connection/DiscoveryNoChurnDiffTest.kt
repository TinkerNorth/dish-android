// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.connection.moonlight.MdnsMoonlightDiscovery
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightError
import com.tinkernorth.dish.source.connection.moonlight.MoonlightHttpGateway
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.connections.ConnectionsHostSources
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoveryNoChurnDiffTest : SatelliteConnectionManagerFixture() {
    @Test
    fun `satellite idle sweep with reordered hosts or changed source emits zero state changes`() =
        runMgrTest { mgr, _ ->
            val hostA = DiscoveredServer(name = "Alpha", ip = "10.0.0.10", machineId = "mid-a", source = DiscoverySource.BROADCAST)
            val hostB = DiscoveredServer(name = "Beta", ip = "10.0.0.11", machineId = "mid-b", source = DiscoverySource.MDNS)
            val emissions = mutableListOf<List<DiscoveredServer>>()
            val job = scope.launch { mgr.discoveredServers.collect(emissions::add) }

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(hostB, hostA)
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()

            val emissionsAfterFirst = emissions.size
            assertFalse(mgr.isScanning.value)
            assertNull(mgr.lastScanAtMs.value)

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns
                listOf(
                    hostA.copy(source = DiscoverySource.BOTH),
                    hostB.copy(source = DiscoverySource.BROADCAST),
                )
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()

            assertEquals("Idle discovery sweep must not re-emit discoveredServers", emissionsAfterFirst, emissions.size)

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns
                listOf(hostA, hostB.copy(name = "Beta Renamed"))
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()

            assertEquals(emissionsAfterFirst + 1, emissions.size)
            assertEquals(listOf("Alpha", "Beta Renamed"), mgr.discoveredServers.value.map(DiscoveredServer::name))
            job.cancel()
        }

    @Test
    fun `satellite unchanged sweep does not invoke updateServer on idle connections`() =
        runMgrTest { mgr, _ ->
            val s = DiscoveredServer(name = "Desk", ip = "10.0.0.20", machineId = "mid-desk")
            val id = satelliteConnectionIdFor(s)
            every { store.satelliteSharedKey(id) } returns "aa".repeat(32)
            coEvery {
                discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any())
            } returns unreachable()
            mgr.connect(s, ConnectIntent.USER_INITIATED)
            scope.testScheduler.runCurrent()
            val conn = mgr.get(id)!!

            coEvery { discoveryRepo.discoverServers(any(), any()) } returns listOf(s.copy(source = DiscoverySource.BOTH))
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()

            assertEquals("10.0.0.20", conn.server.value.ip)
            assertEquals(DiscoverySource.BROADCAST, conn.server.value.source)
        }

    @Test
    fun `satellite startDiscovery resets isScanning in finally even when cancelled`() =
        runMgrTest { mgr, _ ->
            val gate = CompletableDeferred<Unit>()
            coEvery { discoveryRepo.discoverServers(any(), any()) } coAnswers {
                gate.await()
                emptyList()
            }

            mgr.startDiscovery()
            scope.testScheduler.runCurrent()
            assertEquals(true, mgr.isScanning.value)

            gate.completeExceptionally(CancellationException("cancelled on onStop"))
            scope.testScheduler.runCurrent()

            assertFalse(mgr.isScanning.value)
        }

    @Test
    fun `satellite stopDiscovery cancels in-flight startDiscovery and releases discoveryLock`() =
        runMgrTest { mgr, _ ->
            val gate = CompletableDeferred<Unit>()
            coEvery { discoveryRepo.discoverServers(any(), any()) } coAnswers {
                gate.await()
                emptyList()
            }

            mgr.startDiscovery()
            scope.testScheduler.runCurrent()
            assertTrue(mgr.isScanning.value)

            mgr.stopDiscovery()
            scope.testScheduler.runCurrent()
            assertFalse(mgr.isScanning.value)

            // discoveryLock must be free for the next foreground sweep.
            coEvery { discoveryRepo.discoverServers(any(), any()) } returns
                listOf(DiscoveredServer(name = "Recovered", ip = "10.0.0.4", machineId = "mid-rec"))
            mgr.sweepDiscoveryOnce()
            scope.testScheduler.runCurrent()
            assertEquals(listOf("Recovered"), mgr.discoveredServers.value.map(DiscoveredServer::name))
        }

    @Test
    fun `satellite connectManual surfaces unreachable and 503 and promotes unpaired`() =
        runMgrTest { mgr, _ ->
            val manual = DiscoveredServer(name = "192.168.1.99", ip = "192.168.1.99", source = DiscoverySource.MANUAL)

            coEvery { discoveryRepo.pair("192.168.1.99", any(), any(), any(), any()) } returns unreachable()
            val unreachableResult = mgr.connectManual(manual)
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), unreachableResult)
            assertTrue(mgr.connections.value.isEmpty())

            coEvery { discoveryRepo.pair("192.168.1.99", any(), any(), any(), any()) } returns HttpReply(503, "busy", null)
            val busyResult = mgr.connectManual(manual)
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerBusy), busyResult)
            assertTrue(mgr.connections.value.isEmpty())

            val ipv6Result = mgr.connectManual(manual.copy(ip = "fe80::1"))
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.Ipv6Unsupported), ipv6Result)

            coEvery { discoveryRepo.pair("192.168.1.99", any(), any(), any(), any()) } returns
                HttpReply(200, """{"ok":false,"error":"pin_required"}""", null)
            val pairResult = mgr.connectManual(manual)
            assertTrue(pairResult is ManualSatelliteConnectResult.PairingRequired)
        }

    @Test
    fun `cancelling connectManual mid-handshake resets keyed satellite host out of Linking`() =
        runMgrTest { mgr, _ ->
            val manual = DiscoveredServer(name = "Desk", ip = "192.168.1.50", machineId = "mid-cancel")
            val id = satelliteConnectionIdFor(manual)
            every { store.satelliteSharedKey(id) } returns "aa".repeat(32)
            val gate = gatedSessionPuts(sessionGrantBody()).single()

            val probeJob = scope.async { mgr.connectManual(manual) }
            scope.testScheduler.runCurrent()

            assertEquals(SatelliteSessionState.Linking, mgr.get(id)?.state?.value)

            probeJob.cancelAndJoin()

            assertEquals(SatelliteSessionState.Idle, mgr.get(id)?.state?.value)
            gate.complete(Unit)
        }

    @Test
    fun `moonlight probeAndAddManualHost returns Failed without emitting event when unreachable and Added when reachable`() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val discovery = mockk<MdnsMoonlightDiscovery>(relaxed = true)
            val prefs = mockk<SharedPreferences>(relaxed = true)
            every { prefs.getString("uniqueid", null) } returns "dev-uid"
            val ctx = mockk<Context>(relaxed = true)
            every { ctx.getSharedPreferences(any(), any()) } returns prefs
            val repo = mockk<RememberedMoonlightRepository>(relaxed = true)
            every { repo.entries } returns MutableStateFlow(emptyList())
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            val mgr =
                MoonlightConnectionManager(
                    context = ctx,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    discovery = discovery,
                    gateway = gateway,
                    identity = mockk<MoonlightIdentity>(relaxed = true),
                    store = repo,
                    bindings = mockk<MoonlightBindingRepository>(relaxed = true),
                    hostFacts = MoonlightHostFactsStore(),
                )
            val emittedEvents = mutableListOf<MoonlightConnectionEvent>()
            val eventJob = backgroundScope.launch { mgr.events.collect(emittedEvents::add) }
            dispatcher.scheduler.runCurrent()

            every { gateway.getHttp(match { it.contains("192.168.1.77") }, any()) } returns MoonlightHttpGateway.Reply(0, "")
            val failed = mgr.probeAndAddManualHost("192.168.1.77", 47989)
            assertEquals(MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered("192.168.1.77", 47989)), failed)
            dispatcher.scheduler.runCurrent()
            assertTrue("Inline custom connection probe failure should not fire duplicate background event", emittedEvents.isEmpty())

            every { gateway.getHttp(match { it.contains("192.168.1.78") }, any()) } returns
                MoonlightHttpGateway.Reply(200, "<root status_code=\"200\"><hostname>Den</hostname><uniqueid>uid-den</uniqueid></root>")
            val added = mgr.probeAndAddManualHost("192.168.1.78", 47989)
            assertTrue(added is MoonlightManualAddResult.Added)
            assertEquals("Den", (added as MoonlightManualAddResult.Added).host.name)
            assertFalse(added.alreadyPaired)
            eventJob.cancel()
        }
    }

    @Test
    fun `moonlight idle sweep with unchanged or reordered hosts emits zero churn and preserves uniqueId`() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val discovery = mockk<MdnsMoonlightDiscovery>(relaxed = true)
            val prefs = mockk<SharedPreferences>(relaxed = true)
            every { prefs.getString("uniqueid", null) } returns "dev-uid"
            val ctx = mockk<Context>(relaxed = true)
            every { ctx.getSharedPreferences(any(), any()) } returns prefs
            val repo = mockk<RememberedMoonlightRepository>(relaxed = true)
            every { repo.entries } returns MutableStateFlow(emptyList())
            val mgr =
                MoonlightConnectionManager(
                    context = ctx,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    discovery = discovery,
                    gateway = mockk<MoonlightHttpGateway>(relaxed = true),
                    identity = mockk<MoonlightIdentity>(relaxed = true),
                    store = repo,
                    bindings = mockk<MoonlightBindingRepository>(relaxed = true),
                    hostFacts = MoonlightHostFactsStore(),
                )
            val hostOne = MoonlightHost(name = "Living", address = "192.168.1.10", uniqueId = "uid-1")
            val hostTwo = MoonlightHost(name = "Office", address = "192.168.1.11", uniqueId = "uid-2")
            val emissions = mutableListOf<List<MoonlightHost>>()
            val job = backgroundScope.launch { mgr.discovered.collect(emissions::add) }
            dispatcher.scheduler.runCurrent()

            coEvery { discovery.discover(any()) } returns listOf(hostTwo, hostOne)
            mgr.sweepDiscoveryOnce()
            dispatcher.scheduler.runCurrent()
            val afterFirst = emissions.size
            assertFalse(mgr.isScanning.value)

            coEvery { discovery.discover(any()) } returns
                listOf(
                    hostOne.copy(uniqueId = ""),
                    hostTwo.copy(uniqueId = ""),
                )
            mgr.sweepDiscoveryOnce()
            dispatcher.scheduler.runCurrent()

            assertEquals("Unchanged Moonlight mDNS sweep must emit zero updates", afterFirst, emissions.size)
            assertEquals(listOf("uid-1", "uid-2"), mgr.discovered.value.map(MoonlightHost::uniqueId))
            job.cancel()
        }
    }

    @Test
    fun `ConnectionsViewModel ui does not re-emit on lastScanAtMs or idle discovery sweeps`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val satDiscovered = MutableStateFlow<List<DiscoveredServer>>(emptyList())
                val satLastScan = MutableStateFlow<Long?>(null)
                val vm = newConnectionsViewModel(satDiscovered, satLastScan)
                val states = mutableListOf<ConnectionsUiState>()
                val job = backgroundScope.launch { vm.ui.collect(states::add) }
                dispatcher.scheduler.runCurrent()

                val server = DiscoveredServer(name = "Living", ip = "10.0.0.5", machineId = "m1")
                satDiscovered.value = listOf(server)
                dispatcher.scheduler.runCurrent()
                val settledEmissions = states.size

                satLastScan.value = 1_000_000L
                satLastScan.value = 2_000_000L
                satDiscovered.value = listOf(server)
                dispatcher.scheduler.runCurrent()

                assertEquals("lastScanAtMs and unchanged discovery must emit zero UI updates", settledEmissions, states.size)
                assertNull(vm.ui.value.lastScanAtMs)
                job.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun newConnectionsViewModel(
        satDiscovered: MutableStateFlow<List<DiscoveredServer>>,
        satLastScan: MutableStateFlow<Long?>,
    ): ConnectionsViewModel {
        val hub = mockk<ConnectionCoordinator>(relaxed = true)
        every { hub.connections } returns MutableStateFlow(emptyList())
        val satellite =
            mockk<SatelliteConnectionManager>(relaxed = true).also { mock ->
                every { mock.discoveredServers } returns satDiscovered
                every { mock.isScanning } returns MutableStateFlow(false)
                every { mock.lastScanAtMs } returns satLastScan
                every { mock.connections } returns MutableStateFlow(emptyMap())
                every { mock.staleSatelliteIds } returns MutableStateFlow(emptySet())
                every { mock.closedByThePerson } returns MutableStateFlow(emptySet())
                every { mock.linkDiagnostics } returns MutableStateFlow(emptyMap())
            }
        val moonlight =
            mockk<MoonlightConnectionManager>(relaxed = true).also { mock ->
                every { mock.discovered } returns MutableStateFlow(emptyList())
                every { mock.isScanning } returns MutableStateFlow(false)
                every { mock.remembered } returns MutableStateFlow(emptyList<RememberedMoonlight>())
                every { mock.verifiedHostIds } returns MutableStateFlow(emptySet())
                every { mock.takenOverHostIds } returns MutableStateFlow(emptySet())
                every { mock.connections } returns MutableStateFlow(emptyMap())
            }
        val connStore =
            mockk<ConnectionStore>(relaxed = true).also { mock ->
                every { mock.rememberedBtFlow } returns MutableStateFlow(emptyList())
            }
        val gamepadRegistry =
            mockk<PhysicalGamepadRegistry>(relaxed = true).also { mock ->
                every { mock.devices } returns MutableStateFlow(emptyMap())
            }
        val capComposer =
            mockk<CapabilityComposer>(relaxed = true).also { mock ->
                every { mock.state } returns MutableStateFlow(emptyMap())
            }
        return ConnectionsViewModel(
            context = mockk(relaxed = true),
            hub = hub,
            hosts =
                ConnectionsHostSources(
                    satellite = satellite,
                    moonlight = moonlight,
                    store = connStore,
                    hostFeatures = SatelliteHostFeaturesStore(),
                    hostTelemetry = mockk(relaxed = true),
                ),
            gamepadRegistry = gamepadRegistry,
            mouseSurfaceStore = MouseSurfaceStore(),
            capabilityComposer = capComposer,
        )
    }
}
