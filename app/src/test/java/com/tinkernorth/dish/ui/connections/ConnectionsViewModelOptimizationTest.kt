// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.Feature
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
    private lateinit var capabilityComposer: CapabilityComposer
    private lateinit var mouseSurfaceStore: MouseSurfaceStore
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
                satellite = satellite,
                moonlight = moonlight,
                store = connStore,
                hostFeatures = SatelliteHostFeaturesStore(),
                gamepadRegistry = gamepadRegistry,
                mouseSurfaceStore = mouseSurfaceStore,
                capabilityComposer = capabilityComposer,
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
    fun `retryClockFlow stays idle when no satellite has retryAtMs`() =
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
            val settled = states.size

            diagnosticsFlow.value = mapOf("sat:1" to SatelliteLinkDiagnostics(retryAtMs = null))
            dispatcher.scheduler.advanceTimeBy(2_500L)
            dispatcher.scheduler.runCurrent()
            diagnosticsFlow.value = emptyMap()
            dispatcher.scheduler.advanceTimeBy(2_500L)
            dispatcher.scheduler.runCurrent()

            assertEquals(settled, states.size)
            job.cancel()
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
