// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostLiveTelemetry
import com.tinkernorth.dish.composer.HostTelemetryStore
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostBackendStatus
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_OFF
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
class ConnectionsViewModelOptimizationTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private val connectionsFlow = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val devicesFlow = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
    private val capabilityFlow = MutableStateFlow<Map<String, SlotCapabilities>>(emptyMap())
    private val diagnosticsFlow = MutableStateFlow<Map<String, SatelliteLinkDiagnostics>>(emptyMap())
    private val telemetryFlow = MutableStateFlow<Map<String, HostLiveTelemetry>>(emptyMap())
    private lateinit var hostFeaturesStore: SatelliteHostFeaturesStore
    private lateinit var capabilityComposer: CapabilityComposer
    private lateinit var mouseSurfaceStore: MouseSurfaceStore
    private lateinit var hostTelemetry: HostTelemetryStore
    private lateinit var vm: ConnectionsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context =
            mockk(relaxed = true) {
                every { getString(R.string.default_virtual_controller_name) } returns "Phone pad"
            }
        val hub =
            mockk<ConnectionCoordinator>(relaxed = true) {
                every { connections } returns connectionsFlow
            }
        val gamepadRegistry =
            mockk<PhysicalGamepadRegistry>(relaxed = true) {
                every { devices } returns devicesFlow
            }
        capabilityComposer =
            mockk(relaxed = true) {
                every { state } returns capabilityFlow
                every { touchpadWireMode(any()) } returns TOUCHPAD_MODE_OFF
            }
        mouseSurfaceStore = MouseSurfaceStore()
        vm =
            ConnectionsViewModel(
                context = context,
                hub = hub,
                hosts = buildHostSources(),
                gamepadRegistry = gamepadRegistry,
                mouseSurfaceStore = mouseSurfaceStore,
                capabilityComposer = capabilityComposer,
            )
    }

    private fun buildHostSources(): ConnectionsHostSources {
        val satellite =
            mockk<SatelliteConnectionManager>(relaxed = true) {
                every { discoveredServers } returns MutableStateFlow(emptyList<DiscoveredServer>())
                every { isScanning } returns MutableStateFlow(false)
                every { connections } returns MutableStateFlow(emptyMap<String, SatelliteConnection>())
                every { linkDiagnostics } returns diagnosticsFlow
            }
        every { satellite.get(any()) } returns null
        val moonlight =
            mockk<MoonlightConnectionManager>(relaxed = true) {
                every { discovered } returns MutableStateFlow(emptyList<MoonlightHost>())
                every { isScanning } returns MutableStateFlow(false)
                every { remembered } returns MutableStateFlow(emptyList<RememberedMoonlight>())
                every { verifiedHostIds } returns MutableStateFlow(emptySet())
                every { takenOverHostIds } returns MutableStateFlow(emptySet())
                every { connections } returns MutableStateFlow(emptyMap<String, MoonlightConnection>())
            }
        every { moonlight.get(any()) } returns null
        val connStore =
            mockk<ConnectionStore>(relaxed = true) {
                every { rememberedBtFlow } returns MutableStateFlow(emptyList())
            }
        hostTelemetry =
            mockk(relaxed = true) {
                every { telemetry } returns telemetryFlow
                every { telemetryFor(any()) } answers {
                    val id = firstArg<String>()
                    telemetryFlow.map { it[id] }
                }
            }
        hostFeaturesStore = SatelliteHostFeaturesStore()
        return ConnectionsHostSources(
            satellite = satellite,
            moonlight = moonlight,
            store = connStore,
            hostFeatures = hostFeaturesStore,
            hostTelemetry = hostTelemetry,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `default virtual controller name is fetched once at init across multiple ui emissions`() =
        runTest(dispatcher) {
            val states = mutableListOf<ConnectionsUiState>()
            val job = backgroundScope.launch { vm.ui.collect(states::add) }
            dispatcher.scheduler.runCurrent()

            devicesFlow.value = mapOf(1 to PhysicalGamepadRegistry.Device(1, "Pad A"))
            dispatcher.scheduler.runCurrent()
            devicesFlow.value = mapOf(2 to PhysicalGamepadRegistry.Device(2, "Pad B"))
            dispatcher.scheduler.runCurrent()

            assertEquals("Phone pad", vm.ui.value.padNames[VIRTUAL_SLOT_ID])
            verify(exactly = 1) { context.getString(R.string.default_virtual_controller_name) }
            job.cancel()
        }

    @Test
    fun `unrelated capability toggles do not rebuild ConnectionsUiState while touchpad mode changes do`() =
        runTest(dispatcher) {
            connectionsFlow.value =
                listOf(
                    ConnectionSummary(
                        id = "sat:1",
                        kind = ConnectionKind.SATELLITE,
                        label = "PC",
                        detail = "10.0.0.2",
                        live = LinkState.Connected,
                        boundSlotIds = listOf(VIRTUAL_SLOT_ID),
                    ),
                )
            capabilityFlow.value = mapOf(VIRTUAL_SLOT_ID to capsOf(Feature.GAMEPAD))
            val states = mutableListOf<ConnectionsUiState>()
            val job = backgroundScope.launch { vm.ui.collect(states::add) }
            dispatcher.scheduler.runCurrent()
            val settled = states.size

            capabilityFlow.value = mapOf(VIRTUAL_SLOT_ID to capsOf(Feature.GAMEPAD, Feature.MOTION, Feature.RUMBLE, Feature.MIC))
            dispatcher.scheduler.runCurrent()
            assertEquals(settled, states.size)

            every { capabilityComposer.touchpadWireMode(VIRTUAL_SLOT_ID) } returns TOUCHPAD_MODE_MOUSE
            capabilityFlow.value = mapOf(VIRTUAL_SLOT_ID to capsOf(Feature.GAMEPAD, Feature.TOUCHPAD, Feature.MOUSE))
            dispatcher.scheduler.runCurrent()

            assertEquals(settled + 1, states.size)
            val rows = vm.ui.value.satelliteRows
            val known = rows.single() as SatelliteRow.Known
            assertEquals(listOf("Phone pad"), known.pointerPadNames)
            job.cancel()
        }

    @Test
    fun `active satellite retryAtMs does not tick ConnectionsUiState at 1 Hz and exposes raw retryAtMs`() =
        runTest(dispatcher) {
            connectionsFlow.value =
                listOf(
                    ConnectionSummary(
                        id = "sat:1",
                        kind = ConnectionKind.SATELLITE,
                        label = "PC",
                        detail = "10.0.0.2",
                        live = LinkState.Saved,
                        boundSlotIds = emptyList(),
                    ),
                )
            val states = mutableListOf<ConnectionsUiState>()
            val job = backgroundScope.launch { vm.ui.collect(states::add) }
            dispatcher.scheduler.runCurrent()

            val retryDeadline = System.currentTimeMillis() + 8_000L
            diagnosticsFlow.value = mapOf("sat:1" to SatelliteLinkDiagnostics(retryAtMs = retryDeadline))
            dispatcher.scheduler.runCurrent()
            val afterRetrySet = states.size

            val known =
                vm.ui.value.satelliteRows
                    .single() as SatelliteRow.Known
            assertEquals(retryDeadline, known.retryAtMs)

            dispatcher.scheduler.advanceTimeBy(4_500L)
            dispatcher.scheduler.runCurrent()
            assertEquals(afterRetrySet, states.size)
            job.cancel()
        }

    @Test
    fun `non-name device mutations do not rebuild ConnectionsUiState`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(1 to PhysicalGamepadRegistry.Device(1, "DualSense", hasGyro = false))
            val states = mutableListOf<ConnectionsUiState>()
            val job = backgroundScope.launch { vm.ui.collect(states::add) }
            dispatcher.scheduler.runCurrent()
            val settled = states.size

            devicesFlow.value =
                mapOf(
                    1 to
                        PhysicalGamepadRegistry.Device(
                            id = 1,
                            name = "DualSense",
                            hasGyro = true,
                            transitioning = true,
                            disconnectingTimeLeftSec = 5,
                        ),
                )
            dispatcher.scheduler.runCurrent()
            assertEquals(settled, states.size)

            devicesFlow.value = mapOf(1 to PhysicalGamepadRegistry.Device(1, "DualSense Edge"))
            dispatcher.scheduler.runCurrent()
            assertEquals(settled + 1, states.size)
            assertEquals("DualSense Edge", vm.ui.value.padNames["1"])
            job.cancel()
        }

    @Test
    fun `pcStatusTelemetryFor and pcSessionTelemetryFor emit per-host live leaves without rebuilding ConnectionsUiState`() =
        runTest(dispatcher) {
            connectionsFlow.value =
                listOf(
                    ConnectionSummary(
                        id = "sat:1",
                        kind = ConnectionKind.SATELLITE,
                        label = "PC",
                        detail = "10.0.0.2",
                        live = LinkState.Connected,
                        boundSlotIds = listOf(VIRTUAL_SLOT_ID),
                    ),
                )
            val uiStates = mutableListOf<ConnectionsUiState>()
            val statusLeaves = mutableListOf<PcStatusTelemetry>()
            val sessionLeaves = mutableListOf<PcSessionTelemetry>()
            val uiJob = backgroundScope.launch { vm.ui.collect(uiStates::add) }
            val statusJob = backgroundScope.launch { vm.pcStatusTelemetryFor("sat:1").collect(statusLeaves::add) }
            val sessionJob = backgroundScope.launch { vm.pcSessionTelemetryFor("sat:1").collect(sessionLeaves::add) }
            dispatcher.scheduler.runCurrent()
            val settledUi = uiStates.size

            telemetryFlow.value =
                mapOf(
                    "sat:1" to HostLiveTelemetry(rttMs = 7L, ownSlots = 1, otherSlots = 2, maxSlots = 16, retryAtMs = 99_000L),
                    "sat:2" to HostLiveTelemetry(rttMs = 30L, ownSlots = 0, otherSlots = 4, maxSlots = 16),
                )
            dispatcher.scheduler.runCurrent()

            assertEquals(settledUi, uiStates.size)
            assertEquals(PcStatusTelemetry(rttMs = 7L, latencyText = "7 ms"), statusLeaves.last())
            val latestSession = sessionLeaves.last()
            assertEquals(1, latestSession.ownSlots)
            assertEquals(2, latestSession.otherSlots)
            assertEquals(16, latestSession.maxSlots)
            assertTrue(latestSession.showSlotMeter)
            assertEquals(99_000L, latestSession.retryAtMs)

            val statusCountBeforeSibling = statusLeaves.size
            telemetryFlow.value =
                telemetryFlow.value + ("sat:2" to HostLiveTelemetry(rttMs = 45L, ownSlots = 0, otherSlots = 5, maxSlots = 16))
            dispatcher.scheduler.runCurrent()
            assertEquals(statusCountBeforeSibling, statusLeaves.size)

            uiJob.cancel()
            statusJob.cancel()
            sessionJob.cancel()
        }

    @Test
    fun `buildUiFlow executes upstream mapping off Main on Dispatchers Default`() =
        runTest(dispatcher) {
            var wireThread = ""
            every { capabilityComposer.touchpadWireMode(any()) } answers {
                wireThread = Thread.currentThread().name
                TOUCHPAD_MODE_OFF
            }
            capabilityFlow.value = mapOf(VIRTUAL_SLOT_ID to capsOf(Feature.GAMEPAD))

            vm.buildUiFlow(Dispatchers.Default).first()

            assertTrue("Expected DefaultDispatcher worker, got $wireThread", wireThread.startsWith("DefaultDispatcher-worker"))
        }

    private fun satLiveTelemetry(
        ackBackendAvailable: Boolean?,
        ackActiveControllers: Int,
    ): Map<String, HostLiveTelemetry> =
        mapOf(
            "sat:1" to
                HostLiveTelemetry(
                    rttMs = 5L,
                    ownSlots = ackActiveControllers,
                    maxSlots = 16,
                    ackBackendAvailable = ackBackendAvailable,
                    ackActiveControllers = ackActiveControllers,
                ),
        )

    @Test
    fun `pcDetailTelemetryFor reflects idle-bus healthy state, missing driver, and live bus crash`() =
        runTest(dispatcher) {
            connectionsFlow.value =
                listOf(
                    ConnectionSummary(
                        id = "sat:1",
                        kind = ConnectionKind.SATELLITE,
                        label = "PC",
                        detail = "10.0.0.2",
                        live = LinkState.Connected,
                        boundSlotIds = emptyList(),
                    ),
                )
            val details = mutableListOf<PcLiveDetailTelemetry>()
            val job = backgroundScope.launch { vm.pcDetailTelemetryFor("sat:1").collect(details::add) }
            dispatcher.scheduler.runCurrent()

            assertEquals(true, details.last().backendAvailable)

            telemetryFlow.value = satLiveTelemetry(ackBackendAvailable = false, ackActiveControllers = 0)
            dispatcher.scheduler.runCurrent()
            assertEquals(true, details.last().backendAvailable)

            telemetryFlow.value = satLiveTelemetry(ackBackendAvailable = true, ackActiveControllers = 1)
            dispatcher.scheduler.runCurrent()
            assertEquals(true, details.last().backendAvailable)

            telemetryFlow.value = satLiveTelemetry(ackBackendAvailable = false, ackActiveControllers = 1)
            dispatcher.scheduler.runCurrent()
            assertFalse(details.last().backendAvailable ?: true)

            telemetryFlow.value = emptyMap()
            hostFeaturesStore.setFeatures(
                "sat:1",
                HostFeatureSet.SATELLITE_DEFAULT.copy(backendStatus = HostBackendStatus(probedUnavailable = true)),
            )
            dispatcher.scheduler.runCurrent()
            assertFalse(details.last().backendAvailable ?: true)

            telemetryFlow.value = satLiveTelemetry(ackBackendAvailable = false, ackActiveControllers = 0)
            dispatcher.scheduler.runCurrent()
            assertFalse(details.last().backendAvailable ?: true)

            job.cancel()
        }

    private fun capsOf(vararg features: Feature): SlotCapabilities =
        SlotCapabilities(
            controller = capabilitySetOf(*features),
            transport = capabilitySetOf(*features),
            type = capabilitySetOf(*features),
            host = capabilitySetOf(*features),
            userEnabled = CapabilitySet.EMPTY,
            runtimeDown = CapabilitySet.EMPTY,
        )
}
