// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.controllerdb.ActiveControllerDb
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.TrackpadPickStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.DishSettingsViewModel
import com.tinkernorth.dish.ui.screens.MainShellActivityHooks
import com.tinkernorth.dish.ui.screens.MainShellController
import com.tinkernorth.dish.ui.screens.MainShellDeps
import com.tinkernorth.dish.ui.screens.MainShellNavigationViewModel
import com.tinkernorth.dish.ui.screens.MainShellViewModels
import com.tinkernorth.dish.ui.screens.PcBoundControllerUi
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.ShellIntent
import com.tinkernorth.dish.ui.screens.buildEditBindingUi
import com.tinkernorth.dish.ui.screens.featureMatrixChips
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests D-82 Pillar 1 unified single-page binding flow guarantees:
 * twin-slot resolution, inline Direct capability preview, smart PC pre-selection,
 * in-shell binding navigation, and N-14 dirty-draft navigation guard.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnifiedBindingFlowTest {
    private val dispatcher = StandardTestDispatcher()

    private val connectionsFlow = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val bindingsFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val satTypesFlow = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())
    private val devicesFlow = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
    private val usbControllersFlow = MutableStateFlow<Map<Int, UsbController>>(emptyMap())
    private val controllerDbFlow = MutableStateFlow<ActiveControllerDb?>(null)

    private lateinit var context: Context
    private lateinit var hub: ConnectionCoordinator
    private lateinit var registry: PhysicalGamepadRegistry
    private lateinit var usb: UsbGamepadManager
    private lateinit var native: PhysicalInputNative
    private lateinit var capabilityComposer: CapabilityComposer
    private lateinit var vm: ConfigureBindingsViewModel

    private val frameworkPad =
        PhysicalGamepadRegistry.Device(
            id = FRAMEWORK_ID,
            name = "DualSense Wireless Controller",
            vendorId = VID,
            productId = PID,
            descriptor = "usb-port-a",
        )
    private val syntheticPad =
        PhysicalGamepadRegistry.Device(
            id = SYNTHETIC_ID,
            name = "DualSense Wireless Controller",
            isUsbSynthetic = true,
            vendorId = VID,
            productId = PID,
            descriptor = "usb-port-a",
        )
    private val secondSameModelPad =
        PhysicalGamepadRegistry.Device(
            id = SECOND_PAD_ID,
            name = "DualSense Wireless Controller",
            isUsbSynthetic = false,
            vendorId = VID,
            productId = PID,
            descriptor = "usb-port-b",
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context =
            mockk(relaxed = true) {
                every { getString(any()) } answers { "res:${firstArg<Int>()}" }
                every { getString(any(), *anyVararg()) } answers { "res:${firstArg<Int>()}" }
            }
        hub = mockk(relaxed = true)
        every { hub.connections } returns connectionsFlow
        every { hub.bindings } returns bindingsFlow
        every { hub.satTypes } returns satTypesFlow
        every { hub.bind(any(), any(), any()) } returns true
        every { hub.summary(any()) } answers { connectionsFlow.value.firstOrNull { it.id == firstArg<String>() } }

        registry = mockk(relaxed = true)
        every { registry.devices } returns devicesFlow
        usb = mockk(relaxed = true)
        every { usb.controllers } returns usbControllersFlow
        every { usb.controllersByUnit } returns MutableStateFlow(emptyMap())
        native = mockk(relaxed = true)
        every { native.isKnownFastLaneModel(any(), any()) } returns true

        capabilityComposer = mockk(relaxed = true)
        val allFeatures = CapabilitySet(Feature.entries.toSet())
        every { capabilityComposer.capabilityForCandidate(any(), any(), any(), any(), any()) } answers {
            val candidateDirect = arg<Boolean?>(4)
            if (candidateDirect == true) {
                SlotCapabilities(
                    controller = allFeatures,
                    transport = allFeatures,
                    type = allFeatures,
                    host = allFeatures,
                    userEnabled = allFeatures,
                    runtimeDown = CapabilitySet.EMPTY,
                )
            } else {
                SlotCapabilities.NONE
            }
        }
        every { capabilityComposer.inputFunctionsFor(any(), any()) } returns
            InputFunctions(known = true, rumble = false, gyro = false, touchpad = false)

        vm = buildBindingViewModel(registry, native)
    }

    private fun buildBindingViewModel(
        registry: PhysicalGamepadRegistry,
        native: PhysicalInputNative,
    ): ConfigureBindingsViewModel {
        val satellite: SatelliteConnectionManager = mockk(relaxed = true)
        every { satellite.get(any()) } returns null
        val catalogRepo: SatelliteCatalogRepository =
            mockk(relaxed = true) {
                every { cached(any()) } returns null
                coEvery { catalogFor(any(), any()) } returns null
            }
        val capabilitiesRepo: SatelliteCapabilitiesRepository =
            mockk(relaxed = true) {
                coEvery { refresh(any(), any()) } returns null
            }
        return ConfigureBindingsViewModel(
            context = context,
            hub = hub,
            pads = PhysicalPadSources(registry, native, usb, mockk(relaxed = true), mockk(relaxed = true), controllerDbFlow),
            toggles =
                SlotToggleStores(
                    motion = mockk<MotionEnabledStore>(relaxed = true),
                    rumble = mockk<RumbleEnabledStore>(relaxed = true),
                    mic = mockk<MicEnabledStore>(relaxed = true),
                    speaker = mockk<SpeakerEnabledStore>(relaxed = true),
                    trackpadPick = mockk<TrackpadPickStore> { every { pickFor(any()) } returns null },
                ),
            micPermission = mockk<MicPermissionGate>(relaxed = true),
            capabilityComposer = capabilityComposer,
            hosts =
                ConfigureBindingsHostSources(
                    satellite = satellite,
                    moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
                    hostFacts =
                        SatelliteHostFacts(
                            features = SatelliteHostFeaturesStore(),
                            runtime = mockk(),
                            motionBackend = mockk(),
                            catalog = catalogRepo,
                            capabilities = capabilitiesRepo,
                        ),
                ),
            pollRateStore = PollRateStore(),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun host(
        id: String,
        kind: ConnectionKind = ConnectionKind.SATELLITE,
        live: LinkState = LinkState.Connected,
    ): ConnectionSummary =
        ConnectionSummary(
            id = id,
            kind = kind,
            label = id,
            detail = "",
            live = live,
            boundSlotIds = emptyList(),
        )

    @Test
    fun `resolveCurrentSlotId follows USB twin when original framework slotId disappears`() {
        val identity = identityForDevice(FRAMEWORK_ID.toString(), frameworkPad)
        val resolved =
            resolveCurrentSlotId(
                identity = identity,
                devices = mapOf(SYNTHETIC_ID to syntheticPad),
            )
        assertEquals(SYNTHETIC_ID.toString(), resolved)
    }

    @Test
    fun `resolveCurrentSlotId disambiguates twin among two pads sharing vid and pid`() {
        val identity = identityForDevice(FRAMEWORK_ID.toString(), frameworkPad)
        val resolved =
            resolveCurrentSlotId(
                identity = identity,
                devices =
                    mapOf(
                        SECOND_PAD_ID to secondSameModelPad,
                        SYNTHETIC_ID to syntheticPad,
                    ),
            )
        assertEquals(SYNTHETIC_ID.toString(), resolved)
    }

    @Test
    fun `smartPreselectedHostId picks sole visible or sole ready PC without guessing among multiples`() {
        assertNull(smartPreselectedHostId(boundHostId = null, visibleConnections = emptyList()))
        assertEquals(
            HOST_A,
            smartPreselectedHostId(boundHostId = null, visibleConnections = listOf(host(HOST_A, live = LinkState.Saved))),
        )
        assertEquals(
            HOST_A,
            smartPreselectedHostId(
                boundHostId = null,
                visibleConnections = listOf(host(HOST_A, live = LinkState.Connected), host(HOST_B, live = LinkState.Saved)),
            ),
        )
        assertNull(
            smartPreselectedHostId(
                boundHostId = null,
                visibleConnections = listOf(host(HOST_A, live = LinkState.Connected), host(HOST_B, live = LinkState.Ready)),
            ),
        )
        assertEquals(
            HOST_B,
            smartPreselectedHostId(
                boundHostId = HOST_B,
                visibleConnections = listOf(host(HOST_A, live = LinkState.Connected), host(HOST_B, live = LinkState.Connected)),
            ),
        )
    }

    @Test
    fun `smart preselection seeds host without dirtying draft and discardDraft restores baseline`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A, live = LinkState.Connected), host(HOST_B, live = LinkState.Saved))
            satTypesFlow.value = mapOf((HOST_A to FRAMEWORK_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                HOST_A,
                vm.ui.value.draft
                    ?.hostId,
            )
            assertEquals(
                CONTROLLER_TYPE_PLAYSTATION,
                vm.ui.value.draft
                    ?.type,
            )
            assertFalse(vm.ui.value.isDirty)

            vm.setHost(HOST_B)
            vm.setType(CONTROLLER_TYPE_XBOX)
            assertTrue(vm.ui.value.isDirty)

            vm.discardDraft()
            assertEquals(
                HOST_A,
                vm.ui.value.draft
                    ?.hostId,
            )
            assertFalse(vm.ui.value.isDirty)
        }

    @Test
    fun `inline Direct toggle updates candidate preview immediately without touching USB path until apply`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A))
            satTypesFlow.value = mapOf((HOST_A to FRAMEWORK_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertFalse(
                vm.ui.value.capabilities
                    .inputOk(Feature.RUMBLE),
            )

            vm.setDirect(true)
            assertTrue(vm.ui.value.candidateDirect == true)
            assertTrue(
                vm.ui.value.capabilities
                    .inputOk(Feature.RUMBLE),
            )
            assertTrue(vm.ui.value.isDirty)
            verify(exactly = 0) { usb.setPathChoice(any(), any(), any()) }
        }

    @Test
    fun `open binding draft survives USB twin swap cleanly via devices flow and loadOrFollow`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A), host(HOST_B))

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            vm.setHost(HOST_B)
            vm.setDirect(true)

            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(vm.ui.value.loaded)
            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertEquals(
                HOST_B,
                vm.ui.value.draft
                    ?.hostId,
            )
            assertEquals(
                true,
                vm.ui.value.draft
                    ?.directOn,
            )

            vm.loadOrFollow(FRAMEWORK_ID.toString())
            assertEquals(
                HOST_B,
                vm.ui.value.draft
                    ?.hostId,
            )
        }

    @Test
    fun `MainShellController routes bind-configure inside shell without external activity`() {
        val nav: DishNavigator = mockk(relaxed = true)
        val detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns
                    MutableStateFlow(mapOf(FRAMEWORK_ID to frameworkPad, SYNTHETIC_ID to syntheticPad))
                every { identityFor(FRAMEWORK_ID.toString()) } returns
                    identityForDevice(FRAMEWORK_ID.toString(), frameworkPad)
            }
        val mainVm: MainViewModel = mockk(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) }
        val connVm: ConnectionsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) }
        val bindingVm: ConfigureBindingsViewModel =
            mockk(relaxed = true) {
                every { ui } returns MutableStateFlow(ConfigUiState())
            }
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mainVm,
                        connections = connVm,
                        detail = detailVm,
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk<DishNotifications>(relaxed = true),
                nav = nav,
            )
        val navVm = MainShellNavigationViewModel(SavedStateHandle())
        val controller = MainShellController(deps, navVm, mockk<MainShellActivityHooks>(relaxed = true))

        controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))

        verify(exactly = 0) { nav.toConfigureBindings(any(), any()) }
        assertEquals(DishPlace.CONTROLLERS, controller.state.value.place)
        assertEquals(FRAMEWORK_ID.toString(), controller.state.value.selectedSlotId)
        assertNotNull(controller.state.value.selectedControllerIdentity)

        controller.reconcileTwinSlot(SYNTHETIC_ID.toString())
        assertEquals(SYNTHETIC_ID.toString(), controller.state.value.selectedSlotId)
        assertEquals(
            SYNTHETIC_ID.toString(),
            controller.state.value.selectedControllerIdentity
                ?.slotId,
        )

        controller.handle(ShellIntent.OpenEditBinding(FRAMEWORK_ID.toString()))
        assertEquals(FRAMEWORK_ID.toString(), controller.state.value.editingBindingSlotId)
        controller.reconcileEditBindingTwinSlot(SYNTHETIC_ID.toString())
        assertEquals(SYNTHETIC_ID.toString(), controller.state.value.editingBindingSlotId)
    }

    @Test
    fun `MainShellController N-14 guard holds pending place change while EditBinding is dirty and discards on confirm`() {
        val dirtyConfig =
            ConfigUiState(
                loaded = true,
                snapshot = BindingSnapshot(FRAMEWORK_ID.toString(), "DualSense", BindingLink.USB, true, true, false, 0),
                hosts = listOf(BindingHost(HOST_A, "Desktop", ConnectionKind.SATELLITE)),
                draft = BindingDraft(hostId = HOST_B, type = CONTROLLER_TYPE_XBOX, directOn = false, motionOn = true),
                hasUserEditedBinding = true,
            )
        val bindingVm: ConfigureBindingsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(dirtyConfig) }
        val detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns MutableStateFlow(mapOf(FRAMEWORK_ID to frameworkPad))
                every { identityFor(any()) } returns identityForDevice(FRAMEWORK_ID.toString(), frameworkPad)
            }
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections =
                            mockk<ConnectionsViewModel>(relaxed = true) {
                                every { ui } returns
                                    MutableStateFlow(ConnectionsUiState.Empty)
                            },
                        detail = detailVm,
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk<DishNotifications>(relaxed = true),
                nav = mockk(relaxed = true),
            )
        val controller = MainShellController(deps, MainShellNavigationViewModel(SavedStateHandle()), mockk(relaxed = true))
        controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))
        controller.handle(ShellIntent.SelectPlace(DishPlace.HOME))
        assertEquals(DishPlace.HOME, controller.state.value.place)
        assertNull(controller.state.value.pendingNavigation)

        controller.handle(ShellIntent.OpenEditBinding(FRAMEWORK_ID.toString()))
        controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
        assertEquals(DishPlace.HOME, controller.state.value.place)
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), controller.state.value.pendingNavigation)

        controller.handle(ShellIntent.ConfirmDiscardNavigation)
        verify(exactly = 1) { bindingVm.discardDraft() }
        assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
        assertNull(controller.state.value.editingBindingSlotId)
        assertNull(controller.state.value.pendingNavigation)
    }

    @Test
    fun `bound twin swap updates committed binding without latching isDirty true`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A))
            bindingsFlow.value = mapOf(FRAMEWORK_ID.toString() to HOST_A)
            satTypesFlow.value = mapOf((HOST_A to FRAMEWORK_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertFalse(vm.ui.value.isDirty)

            // Match UsbGamepadManager.listPad ordering: bindings migrate before framework removal.
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad, SYNTHETIC_ID to syntheticPad)
            usbControllersFlow.value =
                mapOf(vidPidKey(VID, PID) to UsbController(VID, PID, "DualSense", UsbPhase.Direct, desired = PathChoice.Direct))
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to HOST_A)
            satTypesFlow.value = mapOf((HOST_A to SYNTHETIC_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)
            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertEquals(HOST_A, vm.ui.value.committedHostId)
            assertEquals(CONTROLLER_TYPE_PLAYSTATION, vm.ui.value.committedType)
            assertFalse(vm.ui.value.isDirty)
        }

    @Test
    fun `resolveCurrentSlotId isolates Bluetooth pads and multi-slot receiver slots from USB twins`() {
        val usbBlankDesc =
            PhysicalGamepadRegistry.Device(
                id = FRAMEWORK_ID,
                name = "DualSense",
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val btSameVidPid =
            PhysicalGamepadRegistry.Device(
                id = SECOND_PAD_ID,
                name = "DualSense",
                vendorId = VID,
                productId = PID,
                transport = Transport.Bluetooth,
            )
        val secondFrameworkSamePath =
            PhysicalGamepadRegistry.Device(
                id = SECOND_PAD_ID,
                name = "DualSense",
                vendorId = VID,
                productId = PID,
                isUsbSynthetic = false,
                transport = Transport.Usb,
            )
        val receiverSlot0 =
            PhysicalGamepadRegistry.Device(
                id = RECEIVER_SLOT_0,
                name = "Steam Controller",
                vendorId = 0x28DE,
                productId = 0x1142,
                isUsbSynthetic = true,
                isReceiverSlot = true,
            )
        val receiverSlot1 = receiverSlot0.copy(id = RECEIVER_SLOT_1)

        val usbIdentity = identityForDevice(FRAMEWORK_ID.toString(), usbBlankDesc)
        assertEquals(
            FRAMEWORK_ID.toString(),
            resolveCurrentSlotId(usbIdentity, mapOf(SECOND_PAD_ID to btSameVidPid)),
        )
        assertEquals(
            FRAMEWORK_ID.toString(),
            resolveCurrentSlotId(usbIdentity, mapOf(SECOND_PAD_ID to secondFrameworkSamePath)),
        )
        val receiverIdentity = identityForDevice(RECEIVER_SLOT_0.toString(), receiverSlot0)
        assertEquals(
            RECEIVER_SLOT_0.toString(),
            resolveCurrentSlotId(receiverIdentity, mapOf(RECEIVER_SLOT_1 to receiverSlot1)),
        )
    }

    @Test
    fun `Bluetooth host binding resolves CONTROLLER_TYPE_XBOX, capabilities, and succeeds on apply`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value =
                listOf(
                    host(HOST_A, kind = ConnectionKind.SATELLITE, live = LinkState.Connected),
                    host(HOST_BT, kind = ConnectionKind.BLUETOOTH, live = LinkState.Connected),
                )

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            vm.setHost(HOST_BT)
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(vm.ui.value.isBluetoothHost)
            assertEquals(
                CONTROLLER_TYPE_XBOX,
                vm.ui.value.draft
                    ?.type,
            )
            assertTrue(vm.ui.value.canApply)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { hub.bind(FRAMEWORK_ID.toString(), HOST_BT, CONTROLLER_TYPE_XBOX) }
            val finished = vm.applyState.value as? ApplyState.Finished
            assertNotNull(finished)
            assertNull(finished?.errorMessage)
        }

    @Test
    fun `pcDetailUiFor surfaces tappable bound controller rows for Satellite, Moonlight, and Bluetooth`() {
        val satSummary = host(HOST_A, kind = ConnectionKind.SATELLITE, live = LinkState.Connected).copy(boundSlotIds = listOf("12"))
        val mlSummary = host("ml:pc", kind = ConnectionKind.MOONLIGHT, live = LinkState.Connected).copy(boundSlotIds = listOf("12"))
        val btSummary = host(HOST_BT, kind = ConnectionKind.BLUETOOTH, live = LinkState.Connected).copy(boundSlotIds = listOf("12"))
        val connState =
            ConnectionsUiState(
                satelliteRows = listOf(SatelliteRow.Known(summary = satSummary, boundPadNames = listOf("DualSense"))),
                bluetoothSummaries = listOf(btSummary),
                moonlightRows =
                    listOf(
                        MoonlightRow.Known(
                            summary = mlSummary,
                            trust = MoonlightTrustState.PAIRED,
                            controllerCount = 1,
                            boundPadNames = listOf("DualSense"),
                        ),
                    ),
                rememberedBtIds = emptySet(),
                scanning = false,
                moonlightScanning = false,
                lastScanAtMs = null,
                padNames = mapOf("12" to "DualSense Edge"),
            )

        val satDetail = pcDetailUiFor(context, connState, HOST_A)
        val mlDetail = pcDetailUiFor(context, connState, "ml:pc")
        val btDetail = pcDetailUiFor(context, connState, HOST_BT)

        assertEquals(
            listOf(PcBoundControllerUi(slotId = "12", name = "DualSense Edge", detail = "res:${R.string.dish_slot_n_of_n}")),
            satDetail?.boundControllers,
        )
        assertEquals("12", mlDetail?.boundControllers?.singleOrNull()?.slotId)
        assertEquals(listOf(PcBoundControllerUi(slotId = "12", name = "DualSense Edge", detail = "")), btDetail?.boundControllers)
    }

    @Test
    fun `MainShellController PcDetail OpenController jumps straight to Edit Binding for that controller`() {
        val detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns MutableStateFlow(mapOf(FRAMEWORK_ID to frameworkPad))
                every { identityFor("12") } returns identityForDevice("12", frameworkPad)
            }
        val mainVm: MainViewModel = mockk(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) }
        val connVm: ConnectionsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) }
        val bindingVm: ConfigureBindingsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConfigUiState()) }
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mainVm,
                        connections = connVm,
                        detail = detailVm,
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk<DishNotifications>(relaxed = true),
                nav = mockk(relaxed = true),
            )
        val controller = MainShellController(deps, MainShellNavigationViewModel(SavedStateHandle()), mockk(relaxed = true))
        controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
        controller.handle(ShellIntent.PcDetail(HOST_A, PcDetailIntent.OpenController("12")))

        assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
        assertEquals("12", controller.state.value.editingBindingSlotId)
        verify(atLeast = 1) { bindingVm.loadOrFollow("12") }
    }

    @Test
    fun `featureMatrixChips emits canonical 12 D-82 features in exact order`() {
        val allFeatures = CapabilitySet(Feature.entries.toSet())
        val fullCaps =
            SlotCapabilities(
                controller = allFeatures,
                transport = allFeatures,
                type = allFeatures,
                host = allFeatures,
                userEnabled = allFeatures,
                runtimeDown = CapabilitySet.EMPTY,
            )
        val chips = featureMatrixChips(context, fullCaps)
        assertEquals(
            listOf(
                "res:${R.string.dish_motion}",
                "res:${R.string.binding_func_touchpad}",
                "res:${R.string.binding_func_rumble}",
                "res:${R.string.feature_trigger_rumble}",
                "res:${R.string.feature_trigger_effects}",
                "res:${R.string.feature_lightbar}",
                "res:${R.string.feature_player_leds}",
                "res:${R.string.feature_extended_buttons}",
                "res:${R.string.feature_mic_mute_led}",
                "res:${R.string.binding_func_mic}",
                "res:${R.string.binding_func_speaker}",
                "res:${R.string.feature_haptic_audio}",
            ),
            chips.map { it.label },
        )
        assertTrue(chips.all { it.active })
    }

    @Test
    fun `bound USB Standard pad with desired Direct seeds directOn false and committedDirectOn false so tapping Direct enables Apply`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            usbControllersFlow.value =
                mapOf(vidPidKey(VID, PID) to UsbController(VID, PID, "DualSense", UsbPhase.Routed, desired = PathChoice.Direct))
            connectionsFlow.value = listOf(host(HOST_A))
            bindingsFlow.value = mapOf(FRAMEWORK_ID.toString() to HOST_A)
            satTypesFlow.value = mapOf((HOST_A to FRAMEWORK_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                false,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)

            vm.setDirect(true)
            assertTrue(vm.ui.value.isDirty)

            vm.discardDraft()
            assertEquals(
                false,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)
        }

    @Test
    fun `unbound USB Standard pad with desired Direct keeps suggested directOn true while committedDirectOn reflects Standard`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            usbControllersFlow.value =
                mapOf(vidPidKey(VID, PID) to UsbController(VID, PID, "DualSense", UsbPhase.Routed, desired = PathChoice.Direct))
            connectionsFlow.value = listOf(host(HOST_A))

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                true,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.committedDirectOn)
        }

    @Test
    fun `resolveCurrentSlotId immediately switches from a hidden framework id to its visible synthetic twin`() {
        val identity = identityForDevice(FRAMEWORK_ID.toString(), frameworkPad)
        val devices = mapOf(FRAMEWORK_ID to frameworkPad, SYNTHETIC_ID to syntheticPad)

        val resolved =
            resolveCurrentSlotId(
                identity = identity,
                devices = devices,
                activeSlotIds = setOf("virtual", SYNTHETIC_ID.toString()),
            )

        assertEquals(SYNTHETIC_ID.toString(), resolved)
    }

    @Test
    fun `onDevicesChanged refreshes currentIdentity transport from Bluetooth to Usb so subsequent synthetic twin swap follows`() =
        runTest(dispatcher) {
            val misclassifiedBt = frameworkPad.copy(transport = Transport.Bluetooth)
            devicesFlow.value = mapOf(FRAMEWORK_ID to misclassifiedBt)
            connectionsFlow.value = listOf(host(HOST_A))
            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                BindingLink.BLUETOOTH,
                vm.ui.value.snapshot
                    ?.link,
            )

            // Transport flips to USB via refreshTransports(), then Direct claim swaps to synthetic twin.
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                BindingLink.USB,
                vm.ui.value.snapshot
                    ?.link,
            )

            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertTrue(vm.ui.value.committedDirectOn)
        }

    @Test
    fun `buildSlotBindingSnapshot exposes USB link only for unambiguous same-model USB twin and rejects cross-PID or multi-pad`() {
        val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
        val sameModelTwin = UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true)
        val otherPidTwin = UsbController(VID, 0x09CC, "DS4", UsbPhase.Routed, usbPresent = true)

        val unambiguous =
            buildSlotBindingSnapshot(
                context = context,
                slotId = FRAMEWORK_ID.toString(),
                bound = false,
                devices = mapOf(FRAMEWORK_ID to btPad),
                isKnownFastLane = native::isKnownFastLaneModel,
                usbControllers = listOf(sameModelTwin),
            )
        assertEquals(BindingLink.USB, unambiguous.link)
        assertTrue(unambiguous.directCapable)

        val crossPid =
            buildSlotBindingSnapshot(
                context = context,
                slotId = FRAMEWORK_ID.toString(),
                bound = false,
                devices = mapOf(FRAMEWORK_ID to btPad),
                isKnownFastLane = native::isKnownFastLaneModel,
                usbControllers = listOf(otherPidTwin),
            )
        assertEquals(BindingLink.BLUETOOTH, crossPid.link)
        assertFalse(crossPid.directCapable)

        val multiPad =
            buildSlotBindingSnapshot(
                context = context,
                slotId = FRAMEWORK_ID.toString(),
                bound = false,
                devices = mapOf(FRAMEWORK_ID to btPad, SECOND_PAD_ID to secondSameModelPad),
                isKnownFastLane = native::isKnownFastLaneModel,
                usbControllers = listOf(sameModelTwin),
            )
        assertEquals(BindingLink.BLUETOOTH, multiPad.link)
        assertFalse(multiPad.directCapable)
    }

    @Test
    fun `loadOrFollow fast-return refreshes currentIdentity so conflated BT to Usb to synthetic swap preserves dirty draft`() =
        runTest(dispatcher) {
            val misclassifiedBt = frameworkPad.copy(transport = Transport.Bluetooth)
            devicesFlow.value = mapOf(FRAMEWORK_ID to misclassifiedBt)
            connectionsFlow.value = listOf(host(HOST_A), host(HOST_B))
            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            vm.setHost(HOST_B)
            vm.setDirect(true)

            // Flip device to Usb and immediately invoke loadOrFollow(FRAMEWORK_ID) BEFORE the async collector drains,
            // then swap straight to the synthetic twin (simulating StateFlow conflation).
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            vm.loadOrFollow(FRAMEWORK_ID.toString())
            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            vm.loadOrFollow(SYNTHETIC_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertEquals(
                HOST_B,
                vm.ui.value.draft
                    ?.hostId,
            )
            assertEquals(
                true,
                vm.ui.value.draft
                    ?.directOn,
            )
        }

    @Test
    fun `MainShellController twin reconciliation refreshes identity on Controller Detail and calls loadOrFollow on Edit Binding`() {
        val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
        val devicesState = MutableStateFlow(mapOf(FRAMEWORK_ID to btPad))
        val detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns devicesState
                every { identityFor(FRAMEWORK_ID.toString()) } returns identityForDevice(FRAMEWORK_ID.toString(), btPad)
            }
        val bindingVm: ConfigureBindingsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConfigUiState()) }
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mockk(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) },
                        detail = detailVm,
                        settings = mockk(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk(relaxed = true),
                nav = mockk(relaxed = true),
            )
        val controller = MainShellController(deps, MainShellNavigationViewModel(SavedStateHandle()), mockk(relaxed = true))
        controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))
        assertEquals(
            Transport.Bluetooth,
            controller.state.value.selectedControllerIdentity
                ?.transport,
        )

        devicesState.value = mapOf(FRAMEWORK_ID to frameworkPad)
        controller.reconcileTwinSlot(FRAMEWORK_ID.toString())
        assertEquals(
            Transport.Usb,
            controller.state.value.selectedControllerIdentity
                ?.transport,
        )

        // Edit Binding twin reconciliation also refreshes identity and keeps bindingViewModel following.
        devicesState.value = mapOf(FRAMEWORK_ID to btPad)
        controller.handle(ShellIntent.OpenEditBinding(FRAMEWORK_ID.toString()))
        devicesState.value = mapOf(FRAMEWORK_ID to frameworkPad)
        controller.reconcileEditBindingTwinSlot(FRAMEWORK_ID.toString())
        verify(atLeast = 2) { bindingVm.loadOrFollow(FRAMEWORK_ID.toString()) }
        assertEquals(
            Transport.Usb,
            controller.state.value.editingBindingIdentity
                ?.transport,
        )
    }

    @Test
    fun `MainShellController reconciles stale Bluetooth pad with inline USB twin directly to synthetic without dropping selection`() {
        val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
        val devicesState = MutableStateFlow(mapOf(FRAMEWORK_ID to btPad))
        val detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns devicesState
                every { hasInlineUsbTwinFor(FRAMEWORK_ID.toString()) } returns true
                every { identityFor(FRAMEWORK_ID.toString()) } returns
                    identityForDevice(FRAMEWORK_ID.toString(), btPad, hasInlineUsbTwin = true)
            }
        val bindingVm: ConfigureBindingsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConfigUiState()) }
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mockk(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) },
                        detail = detailVm,
                        settings = mockk(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk(relaxed = true),
                nav = mockk(relaxed = true),
            )
        val controller = MainShellController(deps, MainShellNavigationViewModel(SavedStateHandle()), mockk(relaxed = true))
        controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))

        // Direct claim replaces BT-classified framework pad with synthetic USB pad.
        devicesState.value = mapOf(SYNTHETIC_ID to syntheticPad)
        val identity = requireNotNull(controller.state.value.selectedControllerIdentity)
        val effectiveSlotId =
            resolveCurrentSlotId(identity, devicesState.value, activeSlotIds = setOf("virtual", SYNTHETIC_ID.toString()))
        assertEquals(SYNTHETIC_ID.toString(), effectiveSlotId)

        controller.reconcileTwinSlot(effectiveSlotId)
        assertEquals(SYNTHETIC_ID.toString(), controller.state.value.selectedSlotId)
        assertEquals(
            Transport.Usb,
            controller.state.value.selectedControllerIdentity
                ?.transport,
        )
        assertTrue(
            controller.state.value.selectedControllerIdentity
                ?.isUsbSynthetic == true,
        )
    }

    @Test
    fun `loadOrFollow reloads cleanly after clear`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A))
            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            vm.clear()
            assertFalse(vm.ui.value.loaded)

            vm.loadOrFollow(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(vm.ui.value.loaded)
        }

    @Test
    fun `applyDraftOverlay reflects draft directOn when base is directCapable`() {
        val row =
            ControllerRow(
                slot = ControllerSlot(FRAMEWORK_ID.toString(), SlotInputType.PHYSICAL, "DualSense", physicalDeviceId = FRAMEWORK_ID),
                connections = emptyList(),
                pathCard =
                    PathCard(
                        currentMode = InputPathMode.Standard,
                        selected = PathChoice.Standard,
                        transport = Transport.Bluetooth,
                        directAvailable = false,
                        recognized = true,
                        restoring = false,
                        standard = PathCapabilities(true, true),
                        direct = PathCapabilities(true, true),
                        directPollHz = 0,
                        risk = PathRisk.None,
                        wiredSwitchAvailable = true,
                    ),
            )
        val motionOnly = CapabilitySet(setOf(Feature.MOTION))
        val laggedConfig =
            ConfigUiState(
                loaded = true,
                snapshot =
                    BindingSnapshot(
                        slotId = FRAMEWORK_ID.toString(),
                        name = "DualSense",
                        link = BindingLink.USB,
                        directCapable = true,
                        directVerified = true,
                        bound = false,
                    ),
                hosts = listOf(BindingHost(HOST_A, "Den PC", ConnectionKind.SATELLITE)),
                draft = BindingDraft(hostId = HOST_A, type = CONTROLLER_TYPE_PLAYSTATION, directOn = false, motionOn = true),
                capabilities =
                    SlotCapabilities(
                        controller = motionOnly,
                        transport = CapabilitySet.EMPTY,
                        type = motionOnly,
                        host = motionOnly,
                        userEnabled = motionOnly,
                        runtimeDown = CapabilitySet.EMPTY,
                    ),
            )

        val editUi =
            buildEditBindingUi(
                context = context,
                row = row,
                bindingViewModel = vm,
                configState = laggedConfig,
                applyState = ApplyState.Idle,
                hostMetaById = emptyMap(),
            )

        assertTrue(editUi?.canSwitchToDirect == true)
    }

    @Test
    fun `snapshot directVerified updates reactively once deferred controller database loads`() =
        runTest(dispatcher) {
            every { native.isKnownFastLaneModel(VID, PID) } returns false
            devicesFlow.value = mapOf(FRAMEWORK_ID to frameworkPad)
            connectionsFlow.value = listOf(host(HOST_A))

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                false,
                vm.ui.value.snapshot
                    ?.directVerified,
            )

            every { native.isKnownFastLaneModel(VID, PID) } returns true
            controllerDbFlow.value = mockk(relaxed = true)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                true,
                vm.ui.value.snapshot
                    ?.directVerified,
            )
        }

    @Test
    fun `stale Bluetooth pad preserves Usb identity through Claiming and Direct lingering handoff in ConfigureBindingsViewModel`() =
        runTest(dispatcher) {
            val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
            val key = vidPidKey(VID, PID)
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPad)
            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true))
            connectionsFlow.value = listOf(host(HOST_A))

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                BindingLink.USB,
                vm.ui.value.snapshot
                    ?.link,
            )
            assertTrue(
                vm.ui.value.snapshot
                    ?.directCapable == true,
            )

            // Phase flips Routed -> Claiming -> Direct while framework BT entry still briefly lingers.
            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Claiming, usbPresent = true))
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                BindingLink.USB,
                vm.ui.value.snapshot
                    ?.link,
            )
            assertTrue(
                vm.ui.value.snapshot
                    ?.directCapable == true,
            )

            usbControllersFlow.value =
                mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Direct, usbPresent = true, syntheticId = SYNTHETIC_ID))
            dispatcher.scheduler.advanceUntilIdle()
            vm.loadOrFollow(FRAMEWORK_ID.toString())

            // Synthetic appears alongside lingering framework pad; ViewModel must seamlessly follow SYNTHETIC_ID.
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPad, SYNTHETIC_ID to syntheticPad)
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertTrue(vm.ui.value.controllerPresent)
            assertTrue(vm.ui.value.committedDirectOn)
        }

    @Test
    fun `MainShellController with real DetailViewModel preserves Usb identity across Claiming and Direct handoff`() =
        runTest(dispatcher) {
            val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
            val key = vidPidKey(VID, PID)
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPad)
            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true))
            val controller = buildRealMainShellController()

            controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )

            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Claiming, usbPresent = true))
            controller.reconcileTwinSlot(FRAMEWORK_ID.toString())
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )

            usbControllersFlow.value =
                mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Direct, usbPresent = true, syntheticId = SYNTHETIC_ID))
            controller.reconcileTwinSlot(FRAMEWORK_ID.toString())
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )

            devicesFlow.value = mapOf(FRAMEWORK_ID to btPad, SYNTHETIC_ID to syntheticPad)
            val identity = requireNotNull(controller.state.value.selectedControllerIdentity)
            val effectiveSlotId =
                resolveCurrentSlotId(identity, devicesFlow.value, activeSlotIds = setOf("virtual", SYNTHETIC_ID.toString()))
            assertEquals(SYNTHETIC_ID.toString(), effectiveSlotId)

            controller.reconcileTwinSlot(effectiveSlotId)
            assertEquals(SYNTHETIC_ID.toString(), controller.state.value.selectedSlotId)
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )
            assertTrue(
                controller.state.value.selectedControllerIdentity
                    ?.isUsbSynthetic == true,
            )
        }

    @Test
    fun `unplugging USB cable cleanly demotes promoted Bluetooth identity back to Bluetooth`() =
        runTest(dispatcher) {
            val btPad = frameworkPad.copy(transport = Transport.Bluetooth)
            val key = vidPidKey(VID, PID)
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPad)
            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true))
            val controller = buildRealMainShellController()

            controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))
            controller.handle(ShellIntent.OpenEditBinding(FRAMEWORK_ID.toString()))
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )
            assertEquals(
                Transport.Usb,
                controller.state.value.editingBindingIdentity
                    ?.transport,
            )
            assertEquals(
                BindingLink.USB,
                vm.ui.value.snapshot
                    ?.link,
            )

            // USB cable unplugged while pad remains active over Bluetooth.
            usbControllersFlow.value = emptyMap()
            dispatcher.scheduler.advanceUntilIdle()
            controller.reconcileTwinSlot(FRAMEWORK_ID.toString())
            controller.reconcileEditBindingTwinSlot(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                Transport.Bluetooth,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )
            assertEquals(
                Transport.Bluetooth,
                controller.state.value.editingBindingIdentity
                    ?.transport,
            )
            assertEquals(
                BindingLink.BLUETOOTH,
                vm.ui.value.snapshot
                    ?.link,
            )
            assertFalse(
                vm.ui.value.snapshot
                    ?.directCapable == true,
            )
            val demotedIdentity = requireNotNull(controller.state.value.selectedControllerIdentity)
            assertFalse(isTwinOfIdentity(demotedIdentity, SYNTHETIC_ID.toString(), mapOf(SYNTHETIC_ID to syntheticPad)))
        }

    @Test
    fun `transiently promoted Bluetooth pad demotes back to Bluetooth once second same-model USB pad enumerates`() =
        runTest(dispatcher) {
            val btPadA = frameworkPad.copy(transport = Transport.Bluetooth)
            val key = vidPidKey(VID, PID)
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPadA)
            usbControllersFlow.value = mapOf(key to UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true))
            val controller = buildRealMainShellController()

            // Before Pad B's framework InputDevice arrives, Pad A is transiently promoted.
            controller.handle(ShellIntent.SelectController(FRAMEWORK_ID.toString()))
            controller.handle(ShellIntent.OpenEditBinding(FRAMEWORK_ID.toString()))
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                Transport.Usb,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )
            assertEquals(
                Transport.Usb,
                controller.state.value.editingBindingIdentity
                    ?.transport,
            )

            // Pad B's framework InputDevice enumerates (sameModelFrameworkCount == 2).
            devicesFlow.value = mapOf(FRAMEWORK_ID to btPadA, SECOND_PAD_ID to secondSameModelPad)
            dispatcher.scheduler.advanceUntilIdle()
            controller.reconcileTwinSlot(FRAMEWORK_ID.toString())
            controller.reconcileEditBindingTwinSlot(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                Transport.Bluetooth,
                controller.state.value.selectedControllerIdentity
                    ?.transport,
            )
            assertEquals(
                Transport.Bluetooth,
                controller.state.value.editingBindingIdentity
                    ?.transport,
            )
            assertEquals(
                BindingLink.BLUETOOTH,
                vm.ui.value.snapshot
                    ?.link,
            )
            assertFalse(
                vm.ui.value.snapshot
                    ?.directCapable == true,
            )
            val padAIdentity = requireNotNull(controller.state.value.selectedControllerIdentity)
            assertFalse(isTwinOfIdentity(padAIdentity, SYNTHETIC_ID.toString(), mapOf(SYNTHETIC_ID to syntheticPad)))
        }

    @Test
    fun `onDevicesChanged syncs committedDirectOn when RestoreStuck arrives after Apply error so isDirty clears`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            connectionsFlow.value = listOf(host(HOST_A))
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to HOST_A)
            satTypesFlow.value = mapOf((HOST_A to SYNTHETIC_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)

            vm.setDirect(false)
            assertTrue(vm.ui.value.isDirty)

            // Apply finishes with RestoreStuck error just before devicesFlow propagates restoreStuck = true.
            vm.onApplyStateChanged(
                ApplyState.Finished(
                    errorMessage = "Unplug and reconnect to switch back to Standard.",
                    warningMessage = null,
                    hostName = "Desktop A",
                    controllerName = "DualSense Wireless Controller",
                    slotId = SYNTHETIC_ID.toString(),
                ),
            )
            assertTrue(vm.ui.value.isDirty)

            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad.copy(restoreStuck = true))
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(
                vm.ui.value.snapshot
                    ?.directNeedsReplug == true,
            )
            assertFalse(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)
        }

    @Test
    fun `onDevicesChanged syncs committedDirectOn and draft when RestoreStuck arrives externally without user edits`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad)
            connectionsFlow.value = listOf(host(HOST_A))
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to HOST_A)
            satTypesFlow.value = mapOf((HOST_A to SYNTHETIC_ID.toString()) to CONTROLLER_TYPE_PLAYSTATION)

            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(vm.ui.value.committedDirectOn)
            assertEquals(
                true,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.isDirty)

            devicesFlow.value = mapOf(SYNTHETIC_ID to syntheticPad.copy(restoreStuck = true))
            dispatcher.scheduler.advanceUntilIdle()

            assertFalse(vm.ui.value.committedDirectOn)
            assertEquals(
                false,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.isDirty)
        }

    private fun buildRealMainShellController(): MainShellController {
        val pads = PhysicalPadSources(registry, native, usb, mockk(relaxed = true), mockk(relaxed = true), controllerDbFlow)
        val detailVm =
            ControllerDetailViewModel(
                context = context,
                hub = hub,
                pads = pads,
                toggles =
                    SlotToggleStores(
                        motion = mockk(relaxed = true),
                        rumble = mockk(relaxed = true),
                        mic = mockk(relaxed = true),
                        speaker = mockk(relaxed = true),
                        trackpadPick = mockk(relaxed = true),
                    ),
                deadzones = mockk(relaxed = true),
                remaps = mockk(relaxed = true),
                capabilityComposer = capabilityComposer,
                micPermission = mockk(relaxed = true),
            )
        val deps =
            MainShellDeps(
                context = context,
                viewModels =
                    MainShellViewModels(
                        main = mockk(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) },
                        detail = detailVm,
                        settings = mockk(relaxed = true),
                        binding = vm,
                        btPairing = mockk(relaxed = true),
                    ),
                satellite = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                btRegistry = mockk(relaxed = true),
                hub = hub,
                notifications = mockk(relaxed = true),
                nav = mockk(relaxed = true),
            )
        return MainShellController(deps, MainShellNavigationViewModel(SavedStateHandle()), mockk(relaxed = true))
    }

    private companion object {
        const val FRAMEWORK_ID = 12
        const val SYNTHETIC_ID = 9001
        const val SECOND_PAD_ID = 24
        const val RECEIVER_SLOT_0 = -2000
        const val RECEIVER_SLOT_1 = -2001
        const val VID = 0x054C
        const val PID = 0x0CE6
        const val HOST_A = "sat:desktop-a"
        const val HOST_B = "sat:desktop-b"
        const val HOST_BT = "bt:living-room"
    }
}
