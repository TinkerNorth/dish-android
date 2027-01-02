// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.ConnectionsComposer
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.NoOpHostStateCleanup
import com.tinkernorth.dish.composer.SlotBindingStores
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.fakes.FakeSatellitePairingPort
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.ButtonRemapStore
import com.tinkernorth.dish.source.store.ControllerDeadzoneStore
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.TrackpadPickStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ApplyState
import com.tinkernorth.dish.ui.main.BindingDraft
import com.tinkernorth.dish.ui.main.BindingHost
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.BindingSnapshot
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsHostSources
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.PathCapabilities
import com.tinkernorth.dish.ui.main.PathCard
import com.tinkernorth.dish.ui.main.PathRisk
import com.tinkernorth.dish.ui.main.SlotAssignment
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.directUnlockedFeaturesForTarget
import com.tinkernorth.dish.ui.main.identityForDevice
import com.tinkernorth.dish.ui.main.mapBindingCard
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class D88AdversarialFixesTest {
    private val dispatcher = StandardTestDispatcher()
    private val frameworkPad =
        PhysicalGamepadRegistry.Device(
            id = 7,
            name = "DualSense",
            vendorId = 0x054C,
            productId = 0x0CE6,
            descriptor = "usb-a",
        )
    private val syntheticPad = frameworkPad.copy(id = -1000, isUsbSynthetic = true)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `Finding 3 - stacked Controller settings from EditBinding keeps dirty draft and N-14 intact`() {
        val dirtyConfig =
            ConfigUiState(
                loaded = true,
                snapshot = BindingSnapshot("7", "DualSense", BindingLink.USB, true, true, true),
                hosts = listOf(BindingHost("sat:1", "Den PC", ConnectionKind.SATELLITE)),
                draft = BindingDraft("sat:2", CONTROLLER_TYPE_PLAYSTATION, directOn = false, motionOn = true),
                committedHostId = "sat:1",
                committedType = CONTROLLER_TYPE_PLAYSTATION,
                hasUserEditedBinding = true,
            )
        val bindingVm = mockk<ConfigureBindingsViewModel>(relaxed = true)
        every { bindingVm.ui } returns MutableStateFlow(dirtyConfig)
        val controller = buildShellController(bindingVm = bindingVm)

        controller.handle(ShellIntent.OpenEditBinding("7"))
        controller.handle(ShellIntent.EditBinding("7", EditBindingIntent.OpenControllerSettings))

        assertTrue(controller.state.value.showingControllerSettingsFromBinding)
        assertEquals("7", controller.state.value.editingBindingSlotId)
        assertNull(controller.state.value.pendingNavigation)
        verify(exactly = 0) { bindingVm.clear() }
        assertTrue(controller.isEditBindingDirty())

        // Tab switch while stacked still arms N-14.
        controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), controller.state.value.pendingNavigation)
        controller.handle(ShellIntent.DismissDiscardNavigation)

        // Remap opened from stacked ControllerDetail pops before ControllerDetail, which pops back to EditBinding.
        controller.handle(ShellIntent.Detail("7", ControllerDetailIntent.OpenButtonRemap))
        assertEquals("7", controller.state.value.showingRemapForSlotId)
        controller.handle(ShellIntent.NavigateBack)
        assertNull(controller.state.value.showingRemapForSlotId)
        assertTrue(controller.state.value.showingControllerSettingsFromBinding)

        controller.handle(ShellIntent.NavigateBack)
        assertFalse(controller.state.value.showingControllerSettingsFromBinding)
        assertEquals("7", controller.state.value.editingBindingSlotId)
        verify(exactly = 0) { bindingVm.clear() }

        // Open binding from stacked ControllerDetail also pops cleanly back without N-14 or clear().
        controller.handle(ShellIntent.EditBinding("7", EditBindingIntent.OpenControllerSettings))
        assertTrue(controller.state.value.showingControllerSettingsFromBinding)
        controller.handle(ShellIntent.Detail("7", ControllerDetailIntent.OpenBinding))
        assertFalse(controller.state.value.showingControllerSettingsFromBinding)
        assertEquals("7", controller.state.value.editingBindingSlotId)
        verify(exactly = 0) { bindingVm.clear() }
    }

    @Test
    fun `Finding 1 and 2 - repointSelectedConnectionId only updates selection when still viewing editingId`() =
        runTest(dispatcher) {
            val connVm = mockk<ConnectionsViewModel>(relaxed = true)
            every { connVm.ui } returns MutableStateFlow(ConnectionsUiState.Empty)
            coEvery {
                connVm.updateRememberedSatelliteAddress("sat:old", any(), any(), any())
            } answers {
                arg<(String, String) -> Unit>(2).invoke("sat:old", "sat:new")
                CustomConnectionSubmitResult.Done
            }
            coEvery {
                connVm.updateRememberedMoonlightAddress("ml:old", any(), any(), any())
            } answers {
                arg<(String, String) -> Unit>(2).invoke("ml:old", "ml:new")
                CustomConnectionSubmitResult.Done
            }
            val controller = buildShellController(connectionsVm = connVm)

            // Viewing sat:old -> repoints to sat:new.
            controller.handle(ShellIntent.SelectConnection("sat:old"))
            controller.openAddAddressSheet(AddAddressPrefill(AddHostTargetKind.SATELLITE, "10.0.0.5", editingConnectionId = "sat:old"))
            controller.submitManualSatellite(ParsedSatelliteAddress("10.0.0.6", 9443, 9876, isIpv6 = false))
            assertEquals("sat:new", controller.state.value.selectedConnectionId)

            // User switched away to ml:other before Moonlight edit finishes -> does NOT hijack selection.
            controller.handle(ShellIntent.SelectConnection("ml:other"))
            controller.openAddAddressSheet(AddAddressPrefill(AddHostTargetKind.MOONLIGHT, "10.0.0.8", editingConnectionId = "ml:old"))
            controller.submitManualMoonlight(ParsedHostPort("10.0.0.9", 47989, isIpv6 = false))
            assertEquals("ml:other", controller.state.value.selectedConnectionId)
        }

    @Test
    fun `Finding 4 - Apply never overwrites untouched hardware toggles, reads live mic store, and refuses offline apply`() =
        runTest(dispatcher) {
            val h = buildFinding4Harness()
            h.vm.load("7")
            dispatcher.scheduler.advanceUntilIdle()
            assertFalse(h.vm.ui.value.micNeedsPermission)

            h.micStateFlow.value = mapOf("7" to true)
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(h.vm.ui.value.micNeedsPermission)

            h.vm.setType(CONTROLLER_TYPE_XBOX)
            h.vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { h.hub.bind("7", "sat:1", CONTROLLER_TYPE_XBOX) }
            verify(exactly = 0) { h.toggles.motion.setEnabled(any(), any()) }
            verify(exactly = 0) { h.toggles.rumble.setEnabled(any(), any()) }
            verify(exactly = 0) { h.toggles.mic.setEnabled(any(), any()) }
            verify(exactly = 0) { h.toggles.speaker.setEnabled(any(), any()) }
            verify(exactly = 0) { h.toggles.trackpadPick.setPick(any(), any()) }
            verify(exactly = 0) { h.usb.setPathChoice(any(), any(), any()) }

            h.vm.dismissApplyResult()
            h.devicesFlow.value = emptyMap()
            dispatcher.scheduler.advanceUntilIdle()
            assertFalse(h.vm.ui.value.canApply)

            h.vm.apply()
            dispatcher.scheduler.advanceUntilIdle()
            val err = h.vm.applyState.value as ApplyState.Finished
            assertEquals("res:${R.string.binding_apply_error_slot_gone}:DualSense", err.errorMessage)
            verify(exactly = 1) { h.hub.bind(any(), any(), any()) }
        }

    private class Finding4Harness(
        val devicesFlow: MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>,
        val micStateFlow: MutableStateFlow<Map<String, Boolean>>,
        val hub: ConnectionCoordinator,
        val usb: UsbGamepadManager,
        val toggles: SlotToggleStores,
        val vm: ConfigureBindingsViewModel,
    )

    private fun buildFinding4Harness(): Finding4Harness {
        val devicesFlow = MutableStateFlow(mapOf(7 to frameworkPad))
        val sat = ConnectionSummary("sat:1", ConnectionKind.SATELLITE, "Den PC", "10.0.0.5", LinkState.Connected, listOf("7"))
        val micStateFlow = MutableStateFlow(mapOf("7" to false))
        val hub =
            mockk<ConnectionCoordinator>(relaxed = true).apply {
                every { connections } returns MutableStateFlow(listOf(sat))
                every { bindings } returns MutableStateFlow(mapOf("7" to "sat:1"))
                every { satTypes } returns MutableStateFlow(mapOf(("sat:1" to "7") to CONTROLLER_TYPE_PLAYSTATION))
                every { bind(any(), any(), any()) } returns true
                every { summary("sat:1") } returns sat
            }
        val usb =
            mockk<UsbGamepadManager>(relaxed = true).apply {
                every { controllers } returns MutableStateFlow(emptyMap())
                every { controllersByUnit } returns MutableStateFlow(emptyMap())
            }
        val motionStore = mockk<MotionEnabledStore>(relaxed = true) { every { isEnabled(any()) } returns true }
        val rumbleStore = mockk<RumbleEnabledStore>(relaxed = true) { every { isEnabled(any()) } returns true }
        val micStore =
            mockk<MicEnabledStore>(relaxed = true).apply {
                every { state } returns micStateFlow
                every { isEnabled(any()) } answers { micStateFlow.value[firstArg()] ?: false }
            }
        val speakerStore = mockk<SpeakerEnabledStore>(relaxed = true) { every { isEnabled(any()) } returns true }
        val trackpadStore = mockk<TrackpadPickStore>(relaxed = true) { every { pickFor(any()) } returns TrackpadPick.MOUSE }
        val toggles = SlotToggleStores(motionStore, rumbleStore, micStore, speakerStore, trackpadStore)
        val micSet = CapabilitySet(setOf(Feature.MIC, Feature.MOTION, Feature.RUMBLE, Feature.SPEAKER))
        val composer =
            mockk<CapabilityComposer>(relaxed = true).apply {
                every { capabilityForCandidate(any(), any(), any(), any(), any()) } returns
                    SlotCapabilities(micSet, micSet, micSet, micSet, micSet, CapabilitySet.EMPTY)
                every { inputFunctionsFor(any(), any()) } returns InputFunctions(true, true, true, true)
            }
        val satConn =
            mockk<SatelliteConnection>(relaxed = true).apply {
                every { server } returns MutableStateFlow(mockk(relaxed = true))
                every { slots } returns
                    MutableStateFlow(mapOf("7" to SatelliteConnection.SlotBinding(0, CONTROLLER_TYPE_PLAYSTATION, registered = true)))
            }
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        every { satellite.get("sat:1") } returns satConn
        val vm =
            buildBindingVm(
                hub = hub,
                devicesFlow = devicesFlow,
                usb = usb,
                toggles = toggles,
                composer = composer,
                satellite = satellite,
            )
        return Finding4Harness(devicesFlow, micStateFlow, hub, usb, toggles, vm)
    }

    @Test
    fun `Finding 5 and 12 - PcDetailMapper gates canBindController, canEditAddress, showLiveTelemetry, and CopyAddress works`() {
        val ctx = stubContext()
        val connState = sampleConnectionsForPcDetailGating()

        val dFound = requireNotNull(pcDetailUiFor(ctx, connState, "sat:found"))
        assertFalse(dFound.canBindController)
        assertFalse(dFound.canEditAddress)
        assertFalse(dFound.showLiveTelemetry)

        val dSaved = requireNotNull(pcDetailUiFor(ctx, connState, "sat:saved"))
        assertTrue(dSaved.canBindController)
        assertTrue(dSaved.canEditAddress)
        assertFalse(dSaved.showLiveTelemetry)

        val dFullSat = requireNotNull(pcDetailUiFor(ctx, connState, "sat:full"))
        assertFalse(dFullSat.canBindController)
        assertTrue(dFullSat.showLiveTelemetry)

        assertTrue(requireNotNull(pcDetailUiFor(ctx, connState, "sat:un")).showLiveTelemetry)
        assertFalse(requireNotNull(pcDetailUiFor(ctx, connState, "ml:un")).canBindController)
        assertFalse(requireNotNull(pcDetailUiFor(ctx, connState, "ml:full")).canBindController)
        val dReadyMl = requireNotNull(pcDetailUiFor(ctx, connState, "ml:ok"))
        assertTrue(dReadyMl.canBindController)
        assertFalse(dReadyMl.showLiveTelemetry)
        assertFalse(requireNotNull(pcDetailUiFor(ctx, connState, "bt:1")).canBindController)
        assertTrue(requireNotNull(pcDetailUiFor(ctx, connState, "bt:2")).canBindController)

        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val copyContext = stubContext().apply { every { getSystemService(ClipboardManager::class.java) } returns clipboard }
        val hooks = mockk<MainShellActivityHooks>(relaxed = true)
        val connVm = mockk<ConnectionsViewModel>(relaxed = true) { every { ui } returns MutableStateFlow(connState) }
        val shell = buildShellController(context = copyContext, connectionsVm = connVm, hooks = hooks)
        shell.handle(ShellIntent.PcDetail("sat:saved", PcDetailIntent.CopyAddress))

        verify(exactly = 1) { clipboard.setPrimaryClip(any<ClipData>()) }
        verify(exactly = 1) { hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.pc_detail_address_copied)) }
    }

    private fun sampleConnectionsForPcDetailGating(): ConnectionsUiState {
        val foundSat = ConnectionSummary("sat:found", ConnectionKind.SATELLITE, "Found PC", "10.0.0.2", LinkState.Found, emptyList())
        val savedSat = ConnectionSummary("sat:saved", ConnectionKind.SATELLITE, "Saved PC", "10.0.0.3", LinkState.Saved, emptyList())
        val fullSat = ConnectionSummary("sat:full", ConnectionKind.SATELLITE, "Full PC", "10.0.0.4", LinkState.Connected, listOf("1", "2"))
        val unstableSat = ConnectionSummary("sat:un", ConnectionKind.SATELLITE, "Flaky PC", "10.0.0.5", LinkState.Unstable, emptyList())
        val unpairedMl = ConnectionSummary("ml:un", ConnectionKind.MOONLIGHT, "New ML", "10.0.0.6", LinkState.Saved, emptyList())
        val fullMl = ConnectionSummary("ml:full", ConnectionKind.MOONLIGHT, "Full ML", "10.0.0.7", LinkState.Connected, listOf("1"))
        val readyMl = ConnectionSummary("ml:ok", ConnectionKind.MOONLIGHT, "Ready ML", "10.0.0.8", LinkState.Saved, emptyList())
        val boundBt = ConnectionSummary("bt:1", ConnectionKind.BLUETOOTH, "Deck", "AA:BB", LinkState.Connected, listOf("1"))
        val freeBt = ConnectionSummary("bt:2", ConnectionKind.BLUETOOTH, "Phone", "CC:DD", LinkState.Saved, emptyList())
        return ConnectionsUiState(
            satelliteRows =
                listOf(
                    SatelliteRow.Known(foundSat, maxSlots = 16),
                    SatelliteRow.Known(savedSat, maxSlots = 16),
                    SatelliteRow.Known(fullSat, otherSlots = 14, maxSlots = 16),
                    SatelliteRow.Known(unstableSat, maxSlots = 16),
                ),
            moonlightRows =
                listOf(
                    MoonlightRow.Known(unpairedMl, trust = MoonlightTrustState.NOT_PAIRED, controllerCount = 0, maxSlots = 4),
                    MoonlightRow.Known(fullMl, trust = MoonlightTrustState.PAIRED, controllerCount = 4, maxSlots = 4),
                    MoonlightRow.Known(readyMl, trust = MoonlightTrustState.PAIRED, controllerCount = 0, maxSlots = 4),
                ),
            bluetoothSummaries = listOf(boundBt, freeBt),
            rememberedBtIds = setOf("bt:1", "bt:2"),
            scanning = false,
            moonlightScanning = false,
            lastScanAtMs = null,
        )
    }

    @Test
    fun `Finding 6 - preselectedHostId is not sticky across user selection and USB twin swap`() =
        runTest(dispatcher) {
            val devicesFlow = MutableStateFlow(mapOf(7 to frameworkPad))
            val hostA = ConnectionSummary("sat:a", ConnectionKind.SATELLITE, "PC A", "10.0.0.2", LinkState.Connected, emptyList())
            val hostB = ConnectionSummary("sat:b", ConnectionKind.SATELLITE, "PC B", "10.0.0.3", LinkState.Connected, emptyList())
            val hub =
                mockk<ConnectionCoordinator>(relaxed = true).apply {
                    every { connections } returns MutableStateFlow(listOf(hostA, hostB))
                    every { bindings } returns MutableStateFlow(emptyMap())
                    every { satTypes } returns MutableStateFlow(emptyMap())
                    every { summary("sat:a") } returns hostA
                    every { summary("sat:b") } returns hostB
                }
            val vm = buildBindingVm(hub = hub, devicesFlow = devicesFlow)
            val detailVm =
                mockk<ControllerDetailViewModel>(relaxed = true).apply {
                    every { devices } returns devicesFlow
                    every { identityFor("7") } returns identityForDevice("7", frameworkPad)
                }
            val shell = buildShellController(bindingVm = vm, detailVm = detailVm)

            shell.handle(ShellIntent.OpenEditBinding("7", preselectedHostId = "sat:b"))
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("sat:b", vm.ui.value.let { it.draft?.hostId })

            vm.setHost("sat:a")
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("sat:a", vm.ui.value.let { it.draft?.hostId })

            devicesFlow.value = mapOf(-1000 to syntheticPad)
            shell.reconcileEditBindingTwinSlot("-1000")
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("sat:a", vm.ui.value.let { it.draft?.hostId })
        }

    @Test
    fun `Finding 7 - Switch to Direct excludes Moonlight, Bluetooth, and incompatible Xbox type and keeps draft pure`() {
        val motionSet = CapabilitySet(setOf(Feature.MOTION))
        val xboxOnly = CapabilitySet(setOf(Feature.GAMEPAD, Feature.RUMBLE))
        val standardNoMotion = standardUsbPathMissingMotion()
        val slot = ControllerSlot("7", SlotInputType.PHYSICAL, "DualSense", physicalDeviceId = 7)
        val bindingVm = mockk<ConfigureBindingsViewModel>(relaxed = true)
        val detailVm = mockk<ControllerDetailViewModel>(relaxed = true)

        val mlUi = editUiForDirectCheck(slot, standardNoMotion, bindingVm, ConnectionKind.MOONLIGHT, motionSet, motionSet)
        val btUi = editUiForDirectCheck(slot, standardNoMotion, bindingVm, ConnectionKind.BLUETOOTH, motionSet, motionSet)
        val xboxUi = editUiForDirectCheck(slot, standardNoMotion, bindingVm, ConnectionKind.SATELLITE, xboxOnly, motionSet)
        val stagedUi =
            editUiForDirectCheck(slot, standardNoMotion, bindingVm, ConnectionKind.SATELLITE, motionSet, motionSet, directOn = true)
        val psSatUi = editUiForDirectCheck(slot, standardNoMotion, bindingVm, ConnectionKind.SATELLITE, motionSet, motionSet)

        assertFalse(mlUi?.canSwitchToDirect == true)
        assertFalse(btUi?.canSwitchToDirect == true)
        assertFalse(xboxUi?.canSwitchToDirect == true)
        assertFalse(stagedUi?.canSwitchToDirect == true)
        assertTrue(psSatUi?.canSwitchToDirect == true)

        val mlSummary = ConnectionSummary("ml:1", ConnectionKind.MOONLIGHT, "ML", "10.0.0.2", LinkState.Connected, listOf("7"))
        val satSummary = ConnectionSummary("sat:1", ConnectionKind.SATELLITE, "Sat", "10.0.0.3", LinkState.Connected, listOf("7"))
        val mlBinding =
            requireNotNull(
                mapBindingCard(
                    ControllerRow(
                        slot = slot.copy(boundConnectionId = "ml:1", boundStatus = mlSummary),
                        connections = listOf(mlSummary),
                        slotAssignment = SlotAssignment(slotNumber = 1, registered = true),
                        pathCard = standardNoMotion,
                        motionCap = SlotCapabilities(motionSet, CapabilitySet.EMPTY, motionSet, motionSet, motionSet, CapabilitySet.EMPTY),
                    ),
                ),
            )
        assertEquals(R.string.dish_streaming, mlBinding.status.text.resId)

        val satXboxBinding =
            requireNotNull(
                mapBindingCard(
                    ControllerRow(
                        slot = slot.copy(boundConnectionId = "sat:1", boundStatus = satSummary),
                        connections = listOf(satSummary),
                        pathCard = standardNoMotion,
                        motionCap = SlotCapabilities(motionSet, CapabilitySet.EMPTY, xboxOnly, motionSet, motionSet, CapabilitySet.EMPTY),
                    ),
                ),
            )
        assertEquals(R.string.dish_streaming, satXboxBinding.status.text.resId)

        dispatchEditBindingIntent(
            slotId = "7",
            intent = EditBindingIntent.SwitchToDirect,
            detailViewModel = detailVm,
            bindingViewModel = bindingVm,
            callbacks = mockk(relaxed = true),
        )
        verify(exactly = 1) { bindingVm.setDirect(true) }
        verify(exactly = 0) { detailVm.setUsbDirect(any(), any()) }
    }

    @Test
    fun `Finding 7b - directUnlockedFeaturesForTarget ignores destination transport and checks only path unlocks`() {
        val motionSet = CapabilitySet(setOf(Feature.MOTION))
        val standardNoMotion = standardUsbPathMissingMotion()
        val capsMissingDestinationTransport =
            SlotCapabilities(motionSet, CapabilitySet.EMPTY, motionSet, motionSet, motionSet, CapabilitySet.EMPTY)

        assertEquals(emptySet<Feature>(), directUnlockedFeaturesForTarget(path = null, caps = capsMissingDestinationTransport))
        assertEquals(
            emptySet<Feature>(),
            directUnlockedFeaturesForTarget(
                path = standardNoMotion.copy(standard = standardNoMotion.standard.copy(motion = true)),
                caps = capsMissingDestinationTransport,
            ),
        )
        assertEquals(setOf(Feature.MOTION), directUnlockedFeaturesForTarget(standardNoMotion, capsMissingDestinationTransport))
    }

    private fun standardUsbPathMissingMotion(): PathCard =
        PathCard(
            currentMode = InputPathMode.Standard,
            selected = PathChoice.Standard,
            transport = Transport.Usb,
            directAvailable = true,
            recognized = true,
            restoring = false,
            standard = PathCapabilities(rumble = true, motion = false),
            direct = PathCapabilities(rumble = true, motion = true),
            directPollHz = 0,
            risk = PathRisk.None,
        )

    private fun editUiForDirectCheck(
        slot: ControllerSlot,
        pathCard: PathCard,
        bindingVm: ConfigureBindingsViewModel,
        hostKind: ConnectionKind,
        typeSet: CapabilitySet,
        hostSet: CapabilitySet,
        directOn: Boolean = false,
    ): EditBindingUi? {
        val motionSet = CapabilitySet(setOf(Feature.MOTION))
        val cfg =
            ConfigUiState(
                loaded = true,
                snapshot = BindingSnapshot("7", "DualSense", BindingLink.USB, true, true, false),
                hosts = listOf(BindingHost("h1", "PC", hostKind)),
                draft = BindingDraft("h1", CONTROLLER_TYPE_PLAYSTATION, directOn = directOn, motionOn = true),
                capabilities = SlotCapabilities(motionSet, CapabilitySet.EMPTY, typeSet, hostSet, motionSet, CapabilitySet.EMPTY),
            )
        return buildEditBindingUi(
            context = stubContext(),
            row = ControllerRow(slot = slot, connections = emptyList(), pathCard = pathCard),
            bindingViewModel = bindingVm,
            configState = cfg,
            applyState = ApplyState.Idle,
            hostMetaById = emptyMap(),
        )
    }

    private fun buildBindingVm(
        hub: ConnectionCoordinator,
        devicesFlow: MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>,
        usb: UsbGamepadManager =
            mockk<UsbGamepadManager>(relaxed = true).apply {
                every { controllers } returns MutableStateFlow(emptyMap())
                every { controllersByUnit } returns MutableStateFlow(emptyMap())
            },
        toggles: SlotToggleStores =
            SlotToggleStores(
                motion = mockk(relaxed = true),
                rumble = mockk(relaxed = true),
                mic = mockk(relaxed = true),
                speaker = mockk(relaxed = true),
                trackpadPick = mockk { every { pickFor(any()) } returns null },
            ),
        composer: CapabilityComposer =
            mockk<CapabilityComposer>(relaxed = true).apply {
                every { capabilityForCandidate(any(), any(), any(), any(), any()) } returns SlotCapabilities.NONE
                every { inputFunctionsFor(any(), any()) } returns InputFunctions(true, false, false, false)
            },
        satellite: SatelliteConnectionManager =
            mockk<SatelliteConnectionManager>(relaxed = true).also { mgr -> every { mgr.get(any()) } returns null },
    ): ConfigureBindingsViewModel {
        val registry = mockk<PhysicalGamepadRegistry>(relaxed = true) { every { devices } returns devicesFlow }
        val native = mockk<PhysicalInputNative>(relaxed = true)
        return ConfigureBindingsViewModel(
            context = stubContext(),
            hub = hub,
            pads = PhysicalPadSources(registry, native, usb, mockk(relaxed = true), mockk(relaxed = true)),
            toggles = toggles,
            micPermission = mockk(relaxed = true) { every { granted } returns false },
            capabilityComposer = composer,
            hosts =
                ConfigureBindingsHostSources(
                    satellite = satellite,
                    moonlight = mockk(relaxed = true),
                    hostFacts =
                        SatelliteHostFacts(
                            features = SatelliteHostFeaturesStore(),
                            runtime = mockk(),
                            motionBackend = mockk(),
                            catalog = mockk<SatelliteCatalogRepository>(relaxed = true) { every { cached(any()) } returns null },
                            capabilities = mockk<SatelliteCapabilitiesRepository>(relaxed = true),
                        ),
                ),
            pollRateStore = PollRateStore(),
        )
    }

    @Test
    fun `Finding 8 - LightBarEnabledStore migrates across Standard to Direct twins for both bound and unbound pads`() {
        val lightBar = LightBarEnabledStore(null)
        lightBar.setEnabled("7", false)
        assertFalse(lightBar.isEnabled("7"))

        val bindings = SlotBindingStore()
        val types = ControllerTypeStore()
        val devices = MutableStateFlow(mapOf(7 to frameworkPad, -1000 to syntheticPad))
        val coordinator =
            ConnectionCoordinator(
                satellite = mockk(relaxed = true),
                bt = mockk(relaxed = true),
                moonlight = mockk(relaxed = true),
                store = mockk<ConnectionStore>(relaxed = true),
                slotStores = SlotBindingStores(bindings, types, lightBar),
                hostFacts = mockk(relaxed = true),
                composer = mockk<ConnectionsComposer>(relaxed = true) { every { state } returns MutableStateFlow(emptyList()) },
                gamepadRegistry = mockk<PhysicalGamepadRegistry>(relaxed = true) { every { this@mockk.devices } returns devices },
                hostCleanup = NoOpHostStateCleanup,
            )

        // Unbound Standard -> Direct migration preserves light bar off.
        coordinator.bindClaimedSynthetic(twinSlotId = "7", syntheticSlotId = "-1000")
        assertFalse(lightBar.isEnabled("-1000"))
        assertTrue(lightBar.isEnabled("7"))

        // Direct -> Standard migration moves preference back.
        lightBar.migrate("-1000", "9")
        assertFalse(lightBar.isEnabled("9"))
        assertTrue(lightBar.isEnabled("-1000"))
    }

    @Test
    fun `Finding 9, 10, and 11 - TalkBack clearAndSetSemantics, zero stray Configure binding strings, reactive micPermissionGranted`() {
        val root = locateProjectRoot()
        val cardParts = File(root, "app/src/main/java/com/tinkernorth/dish/ui/kit/DishCardParts.kt").readText()
        assertTrue(cardParts.contains("clearAndSetSemantics"))

        val dishStrings = File(root, "app/src/main/res/values/dish_strings.xml").readText()
        assertFalse(dishStrings.contains("dish_configure_binding"))
        val mainStrings = File(root, "app/src/main/res/values/strings.xml").readText()
        assertFalse(mainStrings.contains("Configure binding"))

        val micGateFlow = MutableStateFlow(false)
        val micGate =
            mockk<MicPermissionGate>(relaxed = true).apply {
                every { state } returns micGateFlow
                every { granted } answers { micGateFlow.value }
            }
        val detailRegistry = mockk<PhysicalGamepadRegistry>(relaxed = true) { every { devices } returns MutableStateFlow(emptyMap()) }
        val detailNative = mockk<PhysicalInputNative>(relaxed = true)
        val detailUsb = mockk<UsbGamepadManager>(relaxed = true) { every { controllers } returns MutableStateFlow(emptyMap()) }
        val detailVm =
            ControllerDetailViewModel(
                context = stubContext(),
                hub = mockk(relaxed = true),
                pads = PhysicalPadSources(detailRegistry, detailNative, detailUsb, mockk(relaxed = true), mockk(relaxed = true)),
                toggles =
                    SlotToggleStores(
                        motion = mockk(relaxed = true),
                        rumble = mockk(relaxed = true),
                        mic = mockk(relaxed = true),
                        speaker = mockk(relaxed = true),
                        trackpadPick = mockk(relaxed = true),
                    ),
                deadzones = ControllerDeadzoneStore(null),
                remaps = ButtonRemapStore(null),
                capabilityComposer = mockk(relaxed = true),
                micPermission = micGate,
            )
        assertFalse(detailVm.micPermissionGranted.value)
        micGateFlow.value = true
        assertTrue(detailVm.micPermissionGranted.value)
    }

    private fun buildShellController(
        context: Context = stubContext(),
        bindingVm: ConfigureBindingsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConfigUiState()) },
        detailVm: ControllerDetailViewModel =
            mockk(relaxed = true) {
                every { devices } returns MutableStateFlow(mapOf(7 to frameworkPad))
                every { identityFor(any()) } returns identityForDevice("7", frameworkPad)
            },
        connectionsVm: ConnectionsViewModel = mockk(relaxed = true) { every { ui } returns MutableStateFlow(ConnectionsUiState.Empty) },
        hooks: MainShellActivityHooks = mockk(relaxed = true),
    ): ShellCommandDispatcher =
        ShellCommandDispatcher(
            viewModels =
                MainShellViewModels(
                    main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                    connections = connectionsVm,
                    detail = detailVm,
                    settings = mockk<DishSettingsViewModel>(relaxed = true),
                    binding = bindingVm,
                    btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                ),
            sessionVms =
                MainShellSessionViewModels(
                    nav = MainShellNavigationViewModel(SavedStateHandle()),
                    pairing = SatellitePairingViewModel(FakeSatellitePairingPort()),
                ),
            hostServices =
                ShellHostServices(
                    satellite = mockk(relaxed = true),
                    moonlight = mockk(relaxed = true),
                    btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true),
                    hub = mockk(relaxed = true),
                    notifications = mockk<DishNotifications>(relaxed = true),
                    nav = mockk<DishNavigator>(relaxed = true),
                ),
            hooks = hooks,
            platform = ContextShellPlatformBridge(context),
        )

    private fun stubContext(): Context {
        val res =
            mockk<Resources>(relaxed = true) {
                every { getQuantityString(any(), any(), *anyVararg()) } answers {
                    "plural:${firstArg<Int>()}:${secondArg<Int>()}"
                }
            }
        return mockk(relaxed = true) {
            every { resources } returns res
            every { getString(any()) } answers { "res:${firstArg<Int>()}" }
            every { getString(any(), *anyVararg()) } answers {
                val args = secondArg<Array<Any?>>().joinToString(":")
                "res:${firstArg<Int>()}:$args"
            }
        }
    }

    private fun locateProjectRoot(): File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/res/values/strings.xml").exists() }
}
