// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CatalogDto
import com.tinkernorth.dish.core.model.CatalogTypeDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.TrackpadPickStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class ConfigureBindingsHardeningTest {
    private val dispatcher = StandardTestDispatcher()
    private val connectionsFlow = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val bindingsFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val devicesFlow = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
    private val hostFeaturesStore = SatelliteHostFeaturesStore()
    private val pollRateStore = PollRateStore()
    private lateinit var hub: ConnectionCoordinator
    private lateinit var satellite: SatelliteConnectionManager
    private lateinit var catalogRepo: SatelliteCatalogRepository
    private lateinit var vm: ConfigureBindingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = buildViewModel()
    }

    private fun buildViewModel(): ConfigureBindingsViewModel {
        hub =
            mockk<ConnectionCoordinator>(relaxed = true) {
                every { connections } returns connectionsFlow
                every { bindings } returns bindingsFlow
                every { satTypes } returns MutableStateFlow(emptyMap())
                every { summary(any()) } answers {
                    val id = firstArg<String>()
                    connectionsFlow.value.firstOrNull { it.id == id }
                }
            }
        val registry = mockk<PhysicalGamepadRegistry>(relaxed = true) { every { devices } returns devicesFlow }
        val usb = mockk<UsbGamepadManager>(relaxed = true) { every { controllers } returns MutableStateFlow(emptyMap()) }
        val composer =
            mockk<CapabilityComposer>(relaxed = true) {
                every { capabilityFor(any()) } returns SlotCapabilities.NONE
                every { capabilityForCandidate(any(), any(), any(), any(), any()) } returns SlotCapabilities.NONE
                every { inputFunctionsFor(any(), any()) } returns
                    InputFunctions(known = true, rumble = false, gyro = false, touchpad = false)
            }
        return ConfigureBindingsViewModel(
            context = mockk<Context>(relaxed = true),
            hub = hub,
            pads = PhysicalPadSources(registry, mockk(relaxed = true), usb, mockk(relaxed = true), mockk(relaxed = true)),
            toggles =
                SlotToggleStores(
                    motion = mockk<MotionEnabledStore>(relaxed = true),
                    rumble = mockk<RumbleEnabledStore>(relaxed = true),
                    mic = mockk<MicEnabledStore>(relaxed = true),
                    speaker = mockk<SpeakerEnabledStore>(relaxed = true),
                    trackpadPick = mockk<TrackpadPickStore> { every { pickFor(any()) } returns null },
                ),
            micPermission = mockk<MicPermissionGate>(relaxed = true),
            capabilityComposer = composer,
            hosts = buildHostSources(),
            pollRateStore = pollRateStore,
        )
    }

    private fun buildHostSources(): ConfigureBindingsHostSources {
        catalogRepo =
            mockk<SatelliteCatalogRepository>(relaxed = true) {
                every { cached(any()) } returns null
                coEvery { catalogFor(any(), any()) } returns null
            }
        val capabilitiesRepo =
            mockk<SatelliteCapabilitiesRepository>(relaxed = true) {
                coEvery { refresh(any(), any()) } returns null
            }
        satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        every { satellite.get(any()) } returns null
        return ConfigureBindingsHostSources(
            satellite = satellite,
            moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
            hostFacts =
                SatelliteHostFacts(
                    features = hostFeaturesStore,
                    runtime = mockk(),
                    motionBackend = mockk(),
                    catalog = catalogRepo,
                    capabilities = capabilitiesRepo,
                ),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `connectionsById is pre-indexed, snapshot omits live directPollHz churn, and hostCompat deduplicates`() =
        runTest(dispatcher) {
            val host =
                ConnectionSummary(
                    id = "sat:1",
                    kind = ConnectionKind.SATELLITE,
                    label = "PC",
                    detail = "10.0.0.2",
                    live = LinkState.Connected,
                    boundSlotIds = emptyList(),
                )
            connectionsFlow.value = listOf(host)
            devicesFlow.value =
                mapOf(
                    -1000 to
                        PhysicalGamepadRegistry.Device(
                            id = -1000,
                            name = "DualSense",
                            isUsbSynthetic = true,
                            pollRateHz = 1000,
                            vendorId = 0x054C,
                            productId = 0x0CE6,
                        ),
                )

            vm.load("-1000")
            dispatcher.scheduler.runCurrent()

            assertSame(host, vm.ui.value.connectionsById["sat:1"])
            val snapshot = vm.ui.value.snapshot
            assertEquals(0, snapshot?.directPollHz)

            val uiStates = mutableListOf<ConfigUiState>()
            val pollRates = mutableListOf<Int?>()
            val uJob = backgroundScope.launch { vm.ui.collect(uiStates::add) }
            val pJob = backgroundScope.launch { vm.directPollRateFor("-1000").collect(pollRates::add) }
            dispatcher.scheduler.runCurrent()

            hostFeaturesStore.setFeatures("sat:1", featureSet(mouseControl = true))
            dispatcher.scheduler.runCurrent()
            val afterFirstCompat = uiStates.size

            // Same protocolVersion -> same DishProtocolCompat -> zero ConfigUiState emissions.
            hostFeaturesStore.setFeatures("sat:1", featureSet(mouseControl = false))
            dispatcher.scheduler.runCurrent()
            assertEquals(afterFirstCompat, uiStates.size)

            // Live poll-rate changes go through PollRateStore leaf only, never ConfigUiState.
            pollRateStore.record(-1000, 500)
            dispatcher.scheduler.runCurrent()
            assertEquals(afterFirstCompat, uiStates.size)
            assertEquals(500, pollRates.last())

            uJob.cancel()
            pJob.cancel()
        }

    @Test
    fun `switching host A to host B cancels host A catalog fetch and prevents stale failure or catalog from polluting host B`() =
        runTest(dispatcher) {
            val serverA = DiscoveredServer(name = "Host A", ip = "10.0.0.2", machineId = "a")
            val serverB = DiscoveredServer(name = "Host B", ip = "10.0.0.3", machineId = "b")
            val connA = mockk<SatelliteConnection>(relaxed = true) { every { server } returns MutableStateFlow(serverA) }
            val connB = mockk<SatelliteConnection>(relaxed = true) { every { server } returns MutableStateFlow(serverB) }
            every { satellite.get("sat:a") } returns connA
            every { satellite.get("sat:b") } returns connB
            connectionsFlow.value = listOf(satelliteHost("sat:a", "Host A"), satelliteHost("sat:b", "Host B"))
            devicesFlow.value = mapOf(-1000 to dualSenseDevice())

            val cancelGate = CompletableDeferred<Unit>()
            var hostACancelled = false
            coEvery { catalogRepo.catalogFor(serverA, "sat:a") } coAnswers {
                try {
                    cancelGate.await()
                } finally {
                    hostACancelled = !currentCoroutineContext().isActive
                }
                null
            }
            val xboxCatalog = CatalogDto(controllerTypes = listOf(CatalogTypeDto(CONTROLLER_TYPE_XBOX, "xbox360", "Xbox 360")))
            coEvery { catalogRepo.catalogFor(serverB, "sat:b") } returns xboxCatalog

            vm.load("-1000")
            vm.setHost("sat:a")
            dispatcher.scheduler.runCurrent()

            vm.setHost("sat:b")
            dispatcher.scheduler.runCurrent()

            assertTrue(hostACancelled)
            assertEquals(
                "sat:b",
                vm.ui.value.draft
                    ?.hostId,
            )
            assertEquals(
                CONTROLLER_TYPE_XBOX,
                vm.ui.value.draft
                    ?.type,
            )
            assertEquals(
                listOf(CONTROLLER_TYPE_XBOX),
                vm.ui.value.typeOptions
                    .map { it.id },
            )
            assertFalse(vm.ui.value.typeFetchFailed)
        }

    @Test
    fun `late host A catalog result or failure after switching to host B is ignored`() =
        runTest(dispatcher) {
            val serverA = DiscoveredServer(name = "Host A", ip = "10.0.0.2", machineId = "a")
            val serverB = DiscoveredServer(name = "Host B", ip = "10.0.0.3", machineId = "b")
            val connA = mockk<SatelliteConnection>(relaxed = true) { every { server } returns MutableStateFlow(serverA) }
            val connB = mockk<SatelliteConnection>(relaxed = true) { every { server } returns MutableStateFlow(serverB) }
            every { satellite.get("sat:a") } returns connA
            every { satellite.get("sat:b") } returns connB
            connectionsFlow.value = listOf(satelliteHost("sat:a", "Host A"), satelliteHost("sat:b", "Host B"))
            devicesFlow.value = mapOf(-1000 to dualSenseDevice())

            var resumeHostA: ((CatalogDto?) -> Unit)? = null
            coEvery { catalogRepo.catalogFor(serverA, "sat:a") } coAnswers {
                suspendCoroutine { cont -> resumeHostA = { result -> cont.resume(result) } }
            }
            val xboxCatalog = CatalogDto(controllerTypes = listOf(CatalogTypeDto(CONTROLLER_TYPE_XBOX, "xbox360", "Xbox 360")))
            coEvery { catalogRepo.catalogFor(serverB, "sat:b") } returns xboxCatalog

            vm.load("-1000")
            vm.setHost("sat:a")
            dispatcher.scheduler.runCurrent()

            vm.setHost("sat:b")
            dispatcher.scheduler.runCurrent()
            // Simulate a late failure completing for host A after host B is active.
            requireNotNull(resumeHostA).invoke(null)
            dispatcher.scheduler.runCurrent()
            assertHostBXboxIntact()

            // Repeat with a late catalog payload from host A carrying PlayStation.
            val psCatalog = CatalogDto(controllerTypes = listOf(CatalogTypeDto(CONTROLLER_TYPE_PLAYSTATION, "ds4", "DS4")))
            vm.setHost("sat:a")
            dispatcher.scheduler.runCurrent()
            vm.setHost("sat:b")
            dispatcher.scheduler.runCurrent()
            requireNotNull(resumeHostA).invoke(psCatalog)
            dispatcher.scheduler.runCurrent()
            assertHostBXboxIntact()
        }

    private fun assertHostBXboxIntact() {
        val ui = vm.ui.value
        assertEquals("sat:b", ui.draft?.hostId)
        assertEquals(CONTROLLER_TYPE_XBOX, ui.draft?.type)
        assertEquals(listOf(CONTROLLER_TYPE_XBOX), ui.typeOptions.map { it.id })
        assertFalse(ui.typeFetchFailed)
    }

    @Test
    fun `clear while collector and apply updates are in flight does not resurrect state or loadedSlotId`() =
        runTest(dispatcher) {
            val hostA = satelliteHost("sat:a", "Host A")
            val hostB = satelliteHost("sat:b", "Host B")
            connectionsFlow.value = listOf(hostA)
            devicesFlow.value = mapOf(-1000 to dualSenseDevice())

            vm.load("-1000")
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.ui.value.loaded)

            // Queue collector emissions before clearing, then drain the compute dispatcher.
            connectionsFlow.value = listOf(hostA, hostB)
            bindingsFlow.value = mapOf("-1000" to "sat:a")
            devicesFlow.value = mapOf(-1000 to dualSenseDevice().copy(name = "DualSense Updated"))
            hostFeaturesStore.setFeatures("sat:a", featureSet(mouseControl = true))
            vm.clear()
            dispatcher.scheduler.runCurrent()

            assertFalse(vm.ui.value.loaded)
            assertNull(vm.ui.value.snapshot)
            assertTrue(
                vm.ui.value.hosts
                    .isEmpty(),
            )
            assertTrue(
                vm.ui.value.connections
                    .isEmpty(),
            )
            assertTrue(
                vm.ui.value.hostCompat
                    .isEmpty(),
            )

            // Late ApplyState.Finished after clear() must never call followTwinSlot or resurrect loadedSlotId.
            vm.onApplyStateChanged(
                ApplyState.Finished(
                    errorMessage = null,
                    warningMessage = null,
                    hostName = "Host A",
                    controllerName = "DualSense",
                    slotId = "-1000",
                ),
            )
            connectionsFlow.value = listOf(hostB)
            devicesFlow.value = mapOf(-1000 to dualSenseDevice().copy(name = "Should Stay Ignored"))
            dispatcher.scheduler.runCurrent()

            assertFalse(vm.ui.value.loaded)
            assertNull(vm.ui.value.snapshot)
            assertTrue(
                vm.ui.value.connections
                    .isEmpty(),
            )
        }

    private fun satelliteHost(
        id: String,
        label: String,
    ): ConnectionSummary =
        ConnectionSummary(
            id = id,
            kind = ConnectionKind.SATELLITE,
            label = label,
            detail = "10.0.0.2",
            live = LinkState.Connected,
            boundSlotIds = emptyList(),
        )

    private fun dualSenseDevice(): PhysicalGamepadRegistry.Device =
        PhysicalGamepadRegistry.Device(
            id = -1000,
            name = "DualSense",
            isUsbSynthetic = true,
            pollRateHz = 1000,
            vendorId = 0x054C,
            productId = 0x0CE6,
        )

    private fun featureSet(mouseControl: Boolean): HostFeatureSet =
        HostFeatureSet(
            hasCatalog = true,
            mouseControl = mouseControl,
            keyboardControl = true,
            rumbleReturn = true,
            protocolVersion = DISH_PROTOCOL_CURRENT,
        )
}
