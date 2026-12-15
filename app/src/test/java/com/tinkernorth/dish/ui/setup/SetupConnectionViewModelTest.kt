// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.source.connection.ConnectIntent
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightError
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetupConnectionViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var satellite: SatelliteConnectionManager
    private lateinit var moonlight: MoonlightConnectionManager
    private lateinit var hub: ConnectionCoordinator
    private val hostFeaturesStore = SatelliteHostFeaturesStore()
    private lateinit var vm: SetupConnectionViewModel

    private val discovered = MutableStateFlow<List<DiscoveredServer>>(emptyList())
    private val connections = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
    private val summaries = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val stale = MutableStateFlow<Set<String>>(emptySet())
    private val scanning = MutableStateFlow(false)
    private val moonlightScanning = MutableStateFlow(false)
    private val rememberedMoonlight = MutableStateFlow<List<RememberedMoonlight>>(emptyList())
    private val verifiedMoonlight = MutableStateFlow<Set<String>>(emptySet())
    private val events = MutableSharedFlow<ConnectionEvent>(extraBufferCapacity = 8)
    private val moonlightEvents = MutableSharedFlow<MoonlightConnectionEvent>(extraBufferCapacity = 8)

    private val server = DiscoveredServer(name = "Living Room", ip = "10.0.0.5", machineId = "abc123")
    private val id = satelliteConnectionIdFor(server)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        satellite = mockk(relaxed = true)
        moonlight = mockk(relaxed = true)
        hub = mockk(relaxed = true)
        every { satellite.discoveredServers } returns discovered
        every { satellite.connections } returns connections
        every { satellite.staleSatelliteIds } returns stale
        every { satellite.closedByThePerson } returns MutableStateFlow(emptySet())
        every { satellite.isScanning } returns scanning
        every { satellite.events } returns events
        every { hub.connections } returns summaries
        every { moonlight.remembered } returns rememberedMoonlight
        every { moonlight.verifiedHostIds } returns verifiedMoonlight
        every { moonlight.isScanning } returns moonlightScanning
        every { moonlight.events } returns moonlightEvents
        vm = SetupConnectionViewModel(satellite, moonlight, hub, hostFeaturesStore)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a host row carries the protocol verdict for the update chip`() =
        runTest(dispatcher) {
            hostFeaturesStore.noteProtocolVersion(id, 1)
            discovered.value = listOf(server)
            dispatcher.scheduler.runCurrent()

            val host =
                vm.state.value.hosts
                    .first { it.id == id }
            assertEquals(DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE, host.compat)
        }

    @Test
    fun `a never-probed host shows no protocol verdict`() =
        runTest(dispatcher) {
            discovered.value = listOf(server)
            dispatcher.scheduler.runCurrent()

            val host =
                vm.state.value.hosts
                    .first { it.id == id }
            assertEquals(DishProtocolCompat.UNKNOWN, host.compat)
        }

    @Test
    fun `starts on the path step, not scanning`() =
        runTest(dispatcher) {
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.PATH, vm.state.value.step)
            assertFalse(vm.state.value.scanning)
        }

    @Test
    fun `choosing the Moonlight path lists hosts and starts its own discovery`() =
        runTest(dispatcher) {
            vm.chooseMoonlight()
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.MOONLIGHT, vm.state.value.step)
            verify { moonlight.startDiscovery() }
        }

    // A Moonlight host is picked, not connected: pairing is remembered trust and the
    // session belongs to the binding, so the pick hands straight off to configure.
    @Test
    fun `tapping a Moonlight host hands off to configure without pairing first`() =
        runTest(dispatcher) {
            summaries.value = listOf(moonlightSummary())
            dispatcher.scheduler.runCurrent()
            val seen = collectEvents()

            vm.onMoonlightHostTapped(MOONLIGHT_ID)
            dispatcher.scheduler.runCurrent()

            assertEquals(listOf<SetupConnectionViewModel.Event>(SetupConnectionViewModel.Event.Connected(MOONLIGHT_ID)), seen)
        }

    @Test
    fun `the Moonlight list carries the trust word, remembered hosts included`() =
        runTest(dispatcher) {
            summaries.value = listOf(moonlightSummary())
            dispatcher.scheduler.runCurrent()
            assertEquals(
                listOf(MoonlightTrustState.NOT_PAIRED),
                vm.state.value.moonlightHosts
                    .map { it.trust },
            )

            rememberedMoonlight.value = listOf(RememberedMoonlight(id = MOONLIGHT_ID, name = "PC", address = "10.0.0.5"))
            dispatcher.scheduler.runCurrent()
            assertEquals(
                listOf(MoonlightTrustState.REMEMBERED),
                vm.state.value.moonlightHosts
                    .map { it.trust },
            )
        }

    // A record written because the user bound to the host is not a pairing, and the list
    // must not promote it to one; a mutual-TLS call the host authorised is what does.
    @Test
    fun `a host remembered without a pairing stays not paired until it is verified`() =
        runTest(dispatcher) {
            summaries.value = listOf(moonlightSummary())
            rememberedMoonlight.value =
                listOf(RememberedMoonlight(id = MOONLIGHT_ID, name = "PC", address = "10.0.0.5", paired = false))
            dispatcher.scheduler.runCurrent()
            assertEquals(
                listOf(MoonlightTrustState.NOT_PAIRED),
                vm.state.value.moonlightHosts
                    .map { it.trust },
            )

            verifiedMoonlight.value = setOf(MOONLIGHT_ID)
            dispatcher.scheduler.runCurrent()
            assertEquals(
                listOf(MoonlightTrustState.PAIRED),
                vm.state.value.moonlightHosts
                    .map { it.trust },
            )
        }

    @Test
    fun `back from the Moonlight list rewinds to the path pick`() =
        runTest(dispatcher) {
            vm.chooseMoonlight()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.back())
            assertEquals(SetupConnectionViewModel.Step.PATH, vm.state.value.step)
        }

    @Test
    fun `choosing satellite advances to the list and starts discovery`() =
        runTest(dispatcher) {
            vm.chooseSatellite()
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.SATELLITE, vm.state.value.step)
            verify(exactly = 1) { satellite.startDiscovery() }
        }

    @Test
    fun `choosing satellite again does not restart discovery`() =
        runTest(dispatcher) {
            vm.chooseSatellite()
            vm.chooseSatellite()
            dispatcher.scheduler.runCurrent()
            verify(exactly = 1) { satellite.startDiscovery() }
        }

    @Test
    fun `back rewinds the list to the path pick, then defers to the activity`() =
        runTest(dispatcher) {
            vm.chooseSatellite()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.back())
            assertEquals(SetupConnectionViewModel.Step.PATH, vm.state.value.step)
            assertFalse(vm.back())
        }

    @Test
    fun `scanning state is forwarded from the manager`() =
        runTest(dispatcher) {
            scanning.value = true
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.state.value.scanning)
        }

    @Test
    fun `a connection error surfaces as an error event`() =
        runTest(dispatcher) {
            val seen = collectEvents()
            events.emit(ConnectionEvent.Error(ConnectionError.WireFailed))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf<SetupConnectionViewModel.Event>(SetupConnectionViewModel.Event.Error(ConnectionError.WireFailed)), seen)
        }

    @Test
    fun `a pairing-required event promotes the host to the pin dialog`() =
        runTest(dispatcher) {
            val server = mockk<DiscoveredServer>()
            val seen = collectEvents()
            events.emit(ConnectionEvent.PairingRequired(server))
            dispatcher.scheduler.runCurrent()
            assertEquals(1, seen.size)
            val event = seen.single()
            assertTrue(event is SetupConnectionViewModel.Event.ShowPairing)
            assertEquals(server, (event as SetupConnectionViewModel.Event.ShowPairing).server)
        }

    @Test
    fun `tapping a connected host hands off without re-connecting`() =
        runTest(dispatcher) {
            presentHost(LinkState.Connected)
            val seen = collectEvents()
            vm.onHostTapped(id)
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf<SetupConnectionViewModel.Event>(SetupConnectionViewModel.Event.Connected(id)), seen)
            verify(exactly = 0) { satellite.connect(any(), any()) }
        }

    @Test
    fun `tapping an unstable host hands off without re-connecting`() =
        runTest(dispatcher) {
            presentHost(LinkState.Unstable)
            val seen = collectEvents()
            vm.onHostTapped(id)
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf<SetupConnectionViewModel.Event>(SetupConnectionViewModel.Event.Connected(id)), seen)
            verify(exactly = 0) { satellite.connect(any(), any()) }
        }

    @Test
    fun `tapping a stale host opens the pairing dialog`() =
        runTest(dispatcher) {
            presentHost(LinkState.Stale)
            val seen = collectEvents()
            vm.onHostTapped(id)
            dispatcher.scheduler.runCurrent()
            val event = seen.single()
            assertTrue(event is SetupConnectionViewModel.Event.ShowPairing)
            assertEquals(server, (event as SetupConnectionViewModel.Event.ShowPairing).server)
            verify(exactly = 0) { satellite.connect(any(), any()) }
        }

    @Test
    fun `tapping a saved host connects with the user-initiated intent`() =
        runTest(dispatcher) {
            // Saved auto-reconnects on its own, so reset to isolate the tap's connect.
            presentHost(LinkState.Saved)
            io.mockk.clearMocks(satellite, answers = false, recordedCalls = true, childMocks = false)
            vm.onHostTapped(id)
            dispatcher.scheduler.runCurrent()
            verify(exactly = 1) { satellite.connect(server, ConnectIntent.USER_INITIATED) }
        }

    @Test
    fun `a saved host auto-reconnects exactly once across emissions`() =
        runTest(dispatcher) {
            presentHost(LinkState.Saved)
            // A second identical emission must not fire another auto-reconnect.
            summaries.value = listOf(summary(LinkState.Saved).copy(detail = "again"))
            dispatcher.scheduler.runCurrent()
            verify(exactly = 1) { satellite.connect(server, ConnectIntent.AUTO_RECONNECT) }
        }

    @Test
    fun `a background host going live does not hand off`() =
        runTest(dispatcher) {
            val seen = collectEvents()
            presentHost(LinkState.Connected)
            dispatcher.scheduler.runCurrent()
            assertTrue(seen.isEmpty())
        }

    @Test
    fun `the user-tapped host going live hands off once it is live`() =
        runTest(dispatcher) {
            presentHost(LinkState.Connecting)
            val seen = collectEvents()
            vm.onHostTapped(id)
            dispatcher.scheduler.runCurrent()
            assertTrue("connecting tap does not hand off yet", seen.isEmpty())

            summaries.value = listOf(summary(LinkState.Connected))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf<SetupConnectionViewModel.Event>(SetupConnectionViewModel.Event.Connected(id)), seen)
        }

    @Test
    fun `rescanAll probes both Satellite and Moonlight transports`() {
        vm.rescanAll()

        verify(exactly = 1) { satellite.startDiscovery() }
        verify(exactly = 1) { moonlight.startDiscovery() }
    }

    @Test
    fun `manual Satellite and Moonlight custom connection submissions route and surface failures`() =
        runTest(dispatcher) {
            val seen = collectEvents()
            val manualSat = DiscoveredServer(name = "192.168.1.50", ip = "192.168.1.50", udpPort = 9876, pairPort = 9443, httpPort = 9443)
            coEvery { satellite.connectManual(any()) } returns ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable)

            val satFail =
                vm.connectManualSatellite(
                    ParsedSatelliteAddress(host = "192.168.1.50", httpsPort = 9443, udpPort = 9876, isIpv6 = false),
                )
            assertEquals(ManualSatelliteConnectResult.Failed(ConnectionError.ServerUnreachable), satFail)
            dispatcher.scheduler.runCurrent()
            assertTrue("Failed manual probe must stay inline and not trigger SetupErrorDialog", seen.isEmpty())

            coEvery { satellite.connectManual(any()) } returns ManualSatelliteConnectResult.PairingRequired(manualSat)
            val satPair =
                vm.connectManualSatellite(
                    ParsedSatelliteAddress(host = "192.168.1.50", httpsPort = 9443, udpPort = 9876, isIpv6 = false),
                )
            dispatcher.scheduler.runCurrent()
            assertTrue(satPair is ManualSatelliteConnectResult.PairingRequired)
            assertEquals(SetupConnectionViewModel.Step.SATELLITE, vm.state.value.step)
            assertTrue(seen.any { it is SetupConnectionViewModel.Event.ShowPairing })

            val mlFailError = MoonlightError.NoHostAnswered("192.168.1.60", 47989)
            coEvery { moonlight.probeAndAddManualHost("192.168.1.60", 47989) } returns MoonlightManualAddResult.Failed(mlFailError)
            val mlFail = vm.connectManualMoonlight(ParsedHostPort(host = "192.168.1.60", port = 47989, isIpv6 = false))
            assertEquals(MoonlightManualAddResult.Failed(mlFailError), mlFail)
            dispatcher.scheduler.runCurrent()
            assertFalse(seen.any { it is SetupConnectionViewModel.Event.MoonlightFailure })
        }

    @Test
    fun `adding a Moonlight host while on Step SATELLITE transitions cleanly to Step MOONLIGHT and pair flow`() =
        runTest(dispatcher) {
            val seen = collectEvents()
            vm.chooseSatellite(triggerScan = false)
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.SATELLITE, vm.state.value.step)
            verify(exactly = 0) { satellite.startDiscovery() }

            val mlHost = MoonlightHost(name = "Den PC", address = "192.168.1.60", httpPort = 47989)
            coEvery { moonlight.probeAndAddManualHost("192.168.1.60", 47989) } returns
                MoonlightManualAddResult.Added(host = mlHost, alreadyPaired = false)
            coEvery { moonlight.pairHost(mlHost) } returns true

            val outcome = vm.connectManualMoonlight(ParsedHostPort(host = "192.168.1.60", port = 47989, isIpv6 = false))
            dispatcher.scheduler.runCurrent()

            assertTrue(outcome is MoonlightManualAddResult.Added)
            assertEquals(SetupConnectionViewModel.Step.MOONLIGHT, vm.state.value.step)
            coVerify(exactly = 1) { moonlight.pairHost(mlHost) }
            assertTrue(seen.any { it == SetupConnectionViewModel.Event.Connected(mlHost.id) })
        }

    @Test
    fun `chooseSatellite and chooseMoonlight with triggerScan false avoid duplicate startDiscovery`() =
        runTest(dispatcher) {
            vm.chooseSatellite(triggerScan = false)
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.SATELLITE, vm.state.value.step)
            verify(exactly = 0) { satellite.startDiscovery() }

            vm.back()
            vm.chooseMoonlight(triggerScan = false)
            dispatcher.scheduler.runCurrent()
            assertEquals(SetupConnectionViewModel.Step.MOONLIGHT, vm.state.value.step)
            verify(exactly = 0) { moonlight.startDiscovery() }
        }

    private fun summary(link: LinkState) =
        ConnectionSummary(
            id = id,
            kind = ConnectionKind.SATELLITE,
            label = "Living Room",
            detail = "",
            live = link,
            boundSlotIds = emptyList(),
        )

    private fun moonlightSummary(link: LinkState = LinkState.Saved) =
        ConnectionSummary(
            id = MOONLIGHT_ID,
            kind = ConnectionKind.MOONLIGHT,
            label = "PC",
            detail = "",
            live = link,
            boundSlotIds = emptyList(),
        )

    private fun presentHost(link: LinkState) {
        discovered.value = listOf(server)
        summaries.value = listOf(summary(link))
        dispatcher.scheduler.runCurrent()
    }

    private companion object {
        const val MOONLIGHT_ID = "moonlight:uid:a"
    }

    private fun kotlinx.coroutines.test.TestScope.collectEvents(): List<SetupConnectionViewModel.Event> {
        val out = mutableListOf<SetupConnectionViewModel.Event>()
        backgroundScope.launch { vm.events.collect { out.add(it) } }
        dispatcher.scheduler.runCurrent()
        return out
    }
}
