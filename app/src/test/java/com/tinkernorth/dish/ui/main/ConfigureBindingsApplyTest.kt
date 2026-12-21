// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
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
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
import com.tinkernorth.dish.source.usb.UsbUnitKey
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

/**
 * The apply flow end to end: which terminal state each failure lands in, what the step
 * overlay counts, how long the USB machine and the satellite are waited on, and which slot
 * id the bind goes out under after a path switch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfigureBindingsApplyTest {
    private val dispatcher = StandardTestDispatcher()

    private val connectionsFlow = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val bindingsFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val satTypesFlow = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())
    private val devicesFlow = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
    private val usbControllersFlow = MutableStateFlow<Map<Int, UsbController>>(emptyMap())
    private val usbControllersByUnitFlow = MutableStateFlow<Map<UsbUnitKey, UsbController>>(emptyMap())
    private val satelliteSlotsFlow = MutableStateFlow<Map<String, SatelliteConnection.SlotBinding>>(emptyMap())

    private lateinit var hub: ConnectionCoordinator
    private lateinit var usb: UsbGamepadManager
    private lateinit var motionStore: MotionEnabledStore
    private lateinit var rumbleStore: RumbleEnabledStore
    private lateinit var vm: ConfigureBindingsViewModel

    private val framework =
        PhysicalGamepadRegistry.Device(id = FRAMEWORK_ID, name = "DualSense", vendorId = VID, productId = PID)
    private val synthetic =
        PhysicalGamepadRegistry.Device(id = SYNTHETIC_ID, name = "DualSense", isUsbSynthetic = true, vendorId = VID, productId = PID)
    private val bluetoothPad =
        PhysicalGamepadRegistry.Device(id = FRAMEWORK_ID, name = "DualSense", transport = Transport.Bluetooth)

    private fun res(id: Int): String = "res:$id"

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = mockk<Context>(relaxed = true)
        every { context.getString(any()) } answers { res(firstArg()) }
        every { context.getString(any(), *anyVararg()) } answers { res(firstArg()) }

        hub = mockk(relaxed = true)
        every { hub.connections } returns connectionsFlow
        every { hub.bindings } returns bindingsFlow
        every { hub.satTypes } returns satTypesFlow
        every { hub.bind(any(), any(), any()) } returns true
        every { hub.summary(any()) } answers { connectionsFlow.value.firstOrNull { it.id == firstArg<String>() } }

        val registry: PhysicalGamepadRegistry = mockk(relaxed = true)
        every { registry.devices } returns devicesFlow
        usb = mockk(relaxed = true)
        every { usb.controllers } returns usbControllersFlow
        every { usb.controllersByUnit } returns usbControllersByUnitFlow
        val native: PhysicalInputNative = mockk(relaxed = true)
        every { native.isKnownFastLaneModel(any(), any()) } returns true

        val composer: CapabilityComposer = mockk(relaxed = true)
        every { composer.capabilityFor(any()) } returns SlotCapabilities.NONE
        every { composer.capabilityForCandidate(any(), any(), any(), any(), any()) } returns SlotCapabilities.NONE
        every { composer.inputFunctionsFor(any(), any()) } returns
            InputFunctions(known = true, rumble = false, gyro = false, touchpad = false)

        val satellite: SatelliteConnectionManager = mockk(relaxed = true)
        val conn: SatelliteConnection = mockk(relaxed = true)
        every { conn.server } returns MutableStateFlow(mockk(relaxed = true))
        every { conn.slots } returns satelliteSlotsFlow
        every { satellite.get(any()) } answers { if (firstArg<String>() == SATELLITE_ID) conn else null }

        motionStore = mockk(relaxed = true)
        rumbleStore = mockk(relaxed = true)
        vm = buildViewModel(context, registry, native, composer, satellite)
    }

    private fun buildViewModel(
        context: Context,
        registry: PhysicalGamepadRegistry,
        native: PhysicalInputNative,
        composer: CapabilityComposer,
        satellite: SatelliteConnectionManager,
    ): ConfigureBindingsViewModel {
        val catalogRepo: SatelliteCatalogRepository = mockk(relaxed = true)
        every { catalogRepo.cached(any()) } returns null
        coEvery { catalogRepo.catalogFor(any(), any()) } returns null
        val capabilitiesRepo: SatelliteCapabilitiesRepository = mockk(relaxed = true)
        coEvery { capabilitiesRepo.refresh(any(), any()) } returns null
        return ConfigureBindingsViewModel(
            context = context,
            hub = hub,
            pads = PhysicalPadSources(registry, native, usb, mockk(relaxed = true), mockk(relaxed = true)),
            toggles =
                SlotToggleStores(
                    motion = motionStore,
                    rumble = rumbleStore,
                    mic = mockk<MicEnabledStore>(relaxed = true),
                    speaker = mockk<SpeakerEnabledStore>(relaxed = true),
                    trackpadPick = mockk<TrackpadPickStore> { every { pickFor(any()) } returns null },
                ),
            micPermission = mockk<MicPermissionGate>(relaxed = true),
            capabilityComposer = composer,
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

    private fun summary(
        id: String,
        kind: ConnectionKind,
        live: LinkState,
    ) = ConnectionSummary(id = id, kind = kind, label = "PC", detail = "", live = live, boundSlotIds = listOf(slotId()))

    private fun slotId(): String = FRAMEWORK_ID.toString()

    private fun controller(
        phase: UsbPhase,
        desired: PathChoice = PathChoice.Direct,
    ) = mapOf(KEY to UsbController(vendorId = VID, productId = PID, name = "DualSense", phase = phase, desired = desired))

    private fun registered(slotId: String) =
        mapOf(slotId to SatelliteConnection.SlotBinding(controllerIndex = 0, controllerType = TYPE, registered = true))

    // A remembered type on a bound slot: the screen opens ready to apply.
    private fun open(
        host: ConnectionSummary = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected),
        device: PhysicalGamepadRegistry.Device = framework,
        typeRemembered: Boolean = true,
    ) {
        devicesFlow.value = mapOf(device.id to device)
        connectionsFlow.value = listOf(host)
        bindingsFlow.value = mapOf(slotId() to host.id)
        if (typeRemembered) satTypesFlow.value = mapOf((host.id to slotId()) to TYPE)
        vm.load(slotId())
        vm.setHost(host.id)
        dispatcher.scheduler.runCurrent()
    }

    private fun finished(): ApplyState.Finished = vm.applyState.value as ApplyState.Finished

    private fun running(): ApplyState.Running = vm.applyState.value as ApplyState.Running

    @Test
    fun `apply with an unresolved type refuses and stays idle`() =
        runTest(dispatcher) {
            open(typeRemembered = false)
            assertNull(
                vm.ui.value.draft
                    ?.type,
            )

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(ApplyState.Idle, vm.applyState.value)
            verify(exactly = 0) { hub.bind(any(), any(), any()) }
        }

    @Test
    fun `apply while an apply is running is ignored`() =
        runTest(dispatcher) {
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            vm.apply()
            satelliteSlotsFlow.value = registered(slotId())
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { hub.bind(any(), any(), any()) }
            assertNull(finished().errorMessage)
        }

    @Test
    fun `apply when the slot vanished before bind finishes with the slot gone error`() =
        runTest(dispatcher) {
            every { hub.bind(any(), any(), any()) } returns false
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_error_slot_gone), finished().errorMessage)
            assertEquals("DualSense", finished().controllerName)
        }

    @Test
    fun `apply when the host never comes up finishes with the no connect error`() =
        runTest(dispatcher) {
            open(host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Saved))
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_error_no_connect), finished().errorMessage)
            assertEquals("PC", finished().hostName)
        }

    @Test
    fun `apply when direct was asked for and did not take finishes with a warning`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.NeedsReplug)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify { usb.setPathChoice(VID, PID, PathChoice.Direct) }
            assertNull(finished().errorMessage)
            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
        }

    @Test
    fun `a standard pick applies at once without waiting on the usb machine`() =
        runTest(dispatcher) {
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify { usb.setPathChoice(VID, PID, PathChoice.Standard) }
            assertNull(finished().errorMessage)
            assertNull(finished().warningMessage)
        }

    @Test
    fun `applyUsbPath waits for the claim to settle and reports that direct took`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertEquals(0, running().doneCount)
            usbControllersFlow.value = controller(UsbPhase.Direct)
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(finished().warningMessage)
        }

    @Test
    fun `applyUsbPath that lands on restore stuck reports direct not taken`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.RestoreStuck)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
        }

    @Test
    fun `a refused permission settles the claim back on routed as not taken`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Routed, desired = PathChoice.Standard)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
        }

    @Test
    fun `a routed pad still wanting direct is the open permission prompt, so the wait goes on`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Routed, desired = PathChoice.Direct)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertEquals(0, running().doneCount)
            usbControllersFlow.value = controller(UsbPhase.Direct)
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(finished().warningMessage)
        }

    @Test
    fun `applyUsbPath that never settles times out as not taken`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
        }

    @Test
    fun `the usb machine is waited on for exactly the direct timeout`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            advanceToJustBefore(DIRECT_TIMEOUT_MS)
            assertEquals(0, running().doneCount)
            advanceOneMillisecond()

            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
        }

    @Test
    fun `a host that never comes up is waited on for exactly the connect timeout`() =
        runTest(dispatcher) {
            open(host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Saved))
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            advanceToJustBefore(CONNECT_TIMEOUT_MS)
            assertTrue(vm.applyState.value is ApplyState.Running)
            advanceOneMillisecond()

            assertEquals(res(R.string.binding_apply_error_no_connect), finished().errorMessage)
        }

    @Test
    fun `a satellite slot that never registers is waited on for exactly the apply timeout`() =
        runTest(dispatcher) {
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            advanceToJustBefore(APPLY_TIMEOUT_MS)
            assertTrue(vm.applyState.value is ApplyState.Running)
            advanceOneMillisecond()

            assertEquals(res(R.string.binding_apply_error_no_connect), finished().errorMessage)
        }

    // runCurrent after each advance runs what is due at the new time itself, which advanceTimeBy
    // alone leaves queued; without it a timeout one millisecond early would still pass.
    private fun advanceToJustBefore(timeoutMs: Long) {
        dispatcher.scheduler.advanceTimeBy(timeoutMs - 1)
        dispatcher.scheduler.runCurrent()
    }

    private fun advanceOneMillisecond() {
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun `a finished step and the active step are drawn opaque`() {
        assertEquals(OPAQUE, applyStepAlpha(index = 0, doneCount = 1), EXACT)
        assertEquals(OPAQUE, applyStepAlpha(index = 1, doneCount = 1), EXACT)
    }

    @Test
    fun `a step still to come is faded to half`() {
        assertEquals(HALF_FADED, applyStepAlpha(index = 2, doneCount = 1), EXACT)
    }

    @Test
    fun `the step counter advances once per real async action`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertEquals(ApplyState.Running(twoSteps(), doneCount = 0), vm.applyState.value)
            usbControllersFlow.value = controller(UsbPhase.Direct)
            dispatcher.scheduler.runCurrent()
            assertEquals(ApplyState.Running(twoSteps(), doneCount = 1), vm.applyState.value)
            satelliteSlotsFlow.value = registered(slotId())
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(finished().errorMessage)
        }

    @Test
    fun `apply after a direct switch binds the synthetic twin not the retired framework id`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            open()
            vm.setDirect(true)
            vm.setRumble(false)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
            usbControllersFlow.value = controller(UsbPhase.Direct)
            satelliteSlotsFlow.value = registered(SYNTHETIC_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            verify { hub.bind(SYNTHETIC_ID.toString(), SATELLITE_ID, TYPE) }
            verify { rumbleStore.setEnabled(SYNTHETIC_ID.toString(), false) }
            assertNull(finished().errorMessage)
        }

    @Test
    fun `a satellite binding is applied only once the slot is registered`() =
        runTest(dispatcher) {
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            satelliteSlotsFlow.value = registered(slotId())
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(finished().errorMessage)
        }

    @Test
    fun `a satellite slot that never registers times out`() =
        runTest(dispatcher) {
            open()
            vm.setDirect(false)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_error_no_connect), finished().errorMessage)
        }

    @Test
    fun `a bluetooth binding is applied once the link is up`() =
        runTest(dispatcher) {
            val host = summary(BT_ID, ConnectionKind.BLUETOOTH, LinkState.Connecting)
            open(host = host, device = bluetoothPad)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            connectionsFlow.value = listOf(host.copy(live = LinkState.Connected))
            dispatcher.scheduler.advanceUntilIdle()

            assertNull(finished().errorMessage)
        }

    @Test
    fun `a bluetooth binding has no direct step`() =
        runTest(dispatcher) {
            val host = summary(BT_ID, ConnectionKind.BLUETOOTH, LinkState.Connecting)
            open(host = host, device = bluetoothPad)

            vm.apply()
            dispatcher.scheduler.runCurrent()

            assertEquals(listOf(res(R.string.binding_label_destination)), running().steps.map { it.label })
        }

    @Test
    fun `the step list has a direct step only for a direct capable usb pad`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Claiming)
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()

            assertEquals(twoSteps(), running().steps)
        }

    @Test
    fun `cancelApply during usb direct wait cancels job, reverts Direct to Standard, and returns to Idle`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Routed, desired = PathChoice.Standard)
            every { usb.setPathChoice(VID, PID, PathChoice.Direct) } answers {
                usbControllersFlow.value = controller(UsbPhase.Claiming, desired = PathChoice.Direct)
            }
            open()
            vm.setDirect(true)

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            verify { usb.setPathChoice(VID, PID, PathChoice.Direct) }

            vm.cancelApply()

            assertEquals(ApplyState.Idle, vm.applyState.value)
            verify { usb.setPathChoice(VID, PID, PathChoice.Standard) }
            verify(exactly = 0) { hub.bind(any(), any(), any()) }

            // Advancing time after cancel must not resume apply or finish with timeout.
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(ApplyState.Idle, vm.applyState.value)
        }

    @Test
    fun `cancelApply during host apply wait restores prior binding and clears overlay`() =
        runTest(dispatcher) {
            val secondHost = summary("satellite:mid:other", ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(framework.id to framework)
            connectionsFlow.value = listOf(summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected), secondHost)
            bindingsFlow.value = mapOf(slotId() to secondHost.id)
            satTypesFlow.value = mapOf((secondHost.id to slotId()) to 3, (SATELLITE_ID to slotId()) to TYPE)
            vm.load(slotId())
            vm.setHost(SATELLITE_ID)
            dispatcher.scheduler.runCurrent()

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            verify(exactly = 1) { hub.bind(slotId(), SATELLITE_ID, TYPE) }

            vm.cancelApply()

            assertEquals(ApplyState.Idle, vm.applyState.value)
            verify(exactly = 1) { hub.bind(slotId(), secondHost.id, 3) }

            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(ApplyState.Idle, vm.applyState.value)
        }

    @Test
    fun `cancelApply during host apply wait unbinds slot when it had no prior binding`() =
        runTest(dispatcher) {
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(framework.id to framework)
            connectionsFlow.value = listOf(host)
            satTypesFlow.value = mapOf((SATELLITE_ID to slotId()) to TYPE)
            vm.load(slotId())
            vm.setHost(SATELLITE_ID)
            dispatcher.scheduler.runCurrent()

            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)
            verify(exactly = 1) { hub.bind(slotId(), SATELLITE_ID, TYPE) }

            vm.cancelApply()

            assertEquals(ApplyState.Idle, vm.applyState.value)
            verify(exactly = 1) { hub.unbind(slotId()) }
        }

    @Test
    fun `failed Direct claim resets draft directOn and committedDirectOn to Standard so retrying Direct dirties state`() =
        runTest(dispatcher) {
            usbControllersFlow.value = controller(UsbPhase.Routed, desired = PathChoice.Standard)
            satelliteSlotsFlow.value = registered(slotId())
            open()
            vm.setDirect(true)
            assertTrue(vm.ui.value.isDirty)

            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(res(R.string.binding_apply_warn_detail), finished().warningMessage)
            assertEquals(
                false,
                vm.ui.value.draft
                    ?.directOn,
            )
            assertFalse(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)

            vm.setDirect(true)
            assertTrue(vm.ui.value.isDirty)
        }

    @Test
    fun `apply Direct to Standard waits for AwaitingFramework to settle and binds the re-enumerated framework slot`() =
        runTest(dispatcher) {
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to SYNTHETIC_ID.toString()) to TYPE)
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = SYNTHETIC_ID, desired = PathChoice.Direct))
            every { usb.setPathChoice(VID, PID, PathChoice.Standard) } answers {
                usbControllersFlow.value =
                    mapOf(
                        KEY to
                            UsbController(
                                VID,
                                PID,
                                "DualSense",
                                UsbPhase.AwaitingFramework,
                                syntheticId = SYNTHETIC_ID,
                                desired = PathChoice.Standard,
                            ),
                    )
            }
            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.runCurrent()

            vm.setDirect(false)
            assertTrue(vm.ui.value.isDirty)
            vm.apply()
            dispatcher.scheduler.runCurrent()

            // Still waiting on Direct -> Standard transition; dying synthetic must not be bound yet.
            assertEquals(0, running().doneCount)
            verify(exactly = 0) { hub.bind(any(), any(), any()) }

            // Framework re-enumerates and synthetic is removed.
            devicesFlow.value = mapOf(FRAMEWORK_ID to framework)
            usbControllersFlow.value =
                mapOf(
                    KEY to
                        UsbController(
                            VID,
                            PID,
                            "DualSense",
                            UsbPhase.Routed,
                            frameworkId = FRAMEWORK_ID,
                            desired = PathChoice.Standard,
                        ),
                )
            satelliteSlotsFlow.value = registered(FRAMEWORK_ID.toString())
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { hub.bind(FRAMEWORK_ID.toString(), SATELLITE_ID, TYPE) }
            verify(exactly = 0) { hub.bind(SYNTHETIC_ID.toString(), any(), any()) }
            assertNull(finished().errorMessage)
            assertNull(finished().warningMessage)
        }

    @Test
    fun `cancelApply during Direct to Standard wait cancels cleanly without binding`() =
        runTest(dispatcher) {
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to SYNTHETIC_ID.toString()) to TYPE)
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = SYNTHETIC_ID, desired = PathChoice.Direct))
            every { usb.setPathChoice(VID, PID, PathChoice.Standard) } answers {
                usbControllersFlow.value =
                    mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.AwaitingFramework, syntheticId = SYNTHETIC_ID))
            }
            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.runCurrent()

            vm.setDirect(false)
            vm.apply()
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.applyState.value is ApplyState.Running)

            vm.cancelApply()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(ApplyState.Idle, vm.applyState.value)
            verify(exactly = 0) { hub.bind(any(), any(), any()) }
        }

    @Test
    fun `apply Direct to Standard landing on RestoreStuck reports error without binding detached synthetic`() =
        runTest(dispatcher) {
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to SYNTHETIC_ID.toString()) to TYPE)
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = SYNTHETIC_ID, desired = PathChoice.Direct))
            every { usb.setPathChoice(VID, PID, PathChoice.Standard) } answers {
                usbControllersFlow.value =
                    mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.AwaitingFramework, syntheticId = SYNTHETIC_ID))
            }
            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.runCurrent()

            vm.setDirect(false)
            vm.apply()
            dispatcher.scheduler.runCurrent()

            // Restore fails to RestoreStuck and registry marks synthetic restoreStuck = true.
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic.copy(restoreStuck = true))
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.RestoreStuck, syntheticId = SYNTHETIC_ID))
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 0) { hub.bind(any(), any(), any()) }
            assertEquals(res(R.string.direct_restore_failed), finished().errorMessage)
            assertFalse(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)

            // User can immediately pick Direct again to reclaim out of RestoreStuck.
            vm.setDirect(true)
            assertTrue(vm.ui.value.isDirty)
        }

    @Test
    fun `apply Direct to Standard timing out reports direct_restore_failed without binding detached synthetic`() =
        runTest(dispatcher) {
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf(SYNTHETIC_ID.toString() to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to SYNTHETIC_ID.toString()) to TYPE)
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = SYNTHETIC_ID, desired = PathChoice.Direct))
            every { usb.setPathChoice(VID, PID, PathChoice.Standard) } answers {
                usbControllersFlow.value =
                    mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.AwaitingFramework, syntheticId = SYNTHETIC_ID))
            }
            vm.load(SYNTHETIC_ID.toString())
            dispatcher.scheduler.runCurrent()

            vm.setDirect(false)
            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 0) { hub.bind(any(), any(), any()) }
            assertEquals(res(R.string.direct_restore_failed), finished().errorMessage)
        }

    @Test
    fun `apply Direct to Standard targets only the active pad unit in controllersByUnit across two identical USB pads`() =
        runTest(dispatcher) {
            val unitA = UsbUnitKey(KEY, 0)
            val unitB = UsbUnitKey(KEY, 1)
            val synthA = synthetic.copy(id = -1000, descriptor = "usb-a")
            val synthB = synthetic.copy(id = -1001, descriptor = "usb-b")
            val fwB = framework.copy(id = 61, descriptor = "usb-b")
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(-1000 to synthA, -1001 to synthB)
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf("-1001" to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to "-1001") to TYPE)
            val ctrlA = UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = -1000, desired = PathChoice.Direct)
            val ctrlB = UsbController(VID, PID, "DualSense", UsbPhase.Direct, syntheticId = -1001, desired = PathChoice.Direct)
            usbControllersByUnitFlow.value = mapOf(unitA to ctrlA, unitB to ctrlB)
            usbControllersFlow.value = mapOf(KEY to ctrlA)
            every { usb.setPathChoice(VID, PID, PathChoice.Standard) } answers {
                usbControllersByUnitFlow.value =
                    mapOf(
                        unitA to ctrlA.copy(phase = UsbPhase.AwaitingFramework, desired = PathChoice.Standard),
                        unitB to ctrlB.copy(phase = UsbPhase.AwaitingFramework, desired = PathChoice.Standard),
                    )
            }

            vm.load("-1001")
            dispatcher.scheduler.runCurrent()
            vm.setDirect(false)
            vm.apply()
            dispatcher.scheduler.runCurrent()

            // Sibling unitA unplugs / settles early: unitB must keep waiting for its own framework device!
            usbControllersByUnitFlow.value = mapOf(unitB to ctrlB.copy(phase = UsbPhase.AwaitingFramework, desired = PathChoice.Standard))
            dispatcher.scheduler.runCurrent()
            assertEquals(0, running().doneCount)
            verify(exactly = 0) { hub.bind(any(), any(), any()) }

            // Now unitB settles and its framework pad 61 appears.
            devicesFlow.value = mapOf(61 to fwB)
            usbControllersByUnitFlow.value =
                mapOf(unitB to ctrlB.copy(phase = UsbPhase.Routed, frameworkId = 61, syntheticId = null, desired = PathChoice.Standard))
            satelliteSlotsFlow.value = registered("61")
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { hub.bind("61", SATELLITE_ID, TYPE) }
            assertNull(finished().errorMessage)
        }

    @Test
    fun `stale Bluetooth-classified pad with same-model USB twin claims Direct, binds synthetic, and settles clean`() =
        runTest(dispatcher) {
            val staleBtPad = framework.copy(transport = Transport.Bluetooth)
            val host = summary(SATELLITE_ID, ConnectionKind.SATELLITE, LinkState.Connected)
            devicesFlow.value = mapOf(FRAMEWORK_ID to staleBtPad)
            usbControllersFlow.value =
                mapOf(KEY to UsbController(VID, PID, "DualSense", UsbPhase.Routed, usbPresent = true, desired = PathChoice.Standard))
            connectionsFlow.value = listOf(host)
            bindingsFlow.value = mapOf(FRAMEWORK_ID.toString() to SATELLITE_ID)
            satTypesFlow.value = mapOf((SATELLITE_ID to FRAMEWORK_ID.toString()) to TYPE)
            every { usb.setPathChoice(VID, PID, PathChoice.Direct) } answers {
                devicesFlow.value = mapOf(SYNTHETIC_ID to synthetic)
                usbControllersFlow.value =
                    mapOf(
                        KEY to
                            UsbController(
                                VID,
                                PID,
                                "DualSense",
                                UsbPhase.Direct,
                                syntheticId = SYNTHETIC_ID,
                                desired = PathChoice.Direct,
                            ),
                    )
            }
            satelliteSlotsFlow.value = registered(SYNTHETIC_ID.toString())

            vm.load(FRAMEWORK_ID.toString())
            dispatcher.scheduler.runCurrent()
            assertEquals(
                BindingLink.USB,
                vm.ui.value.snapshot
                    ?.link,
            )
            assertTrue(
                vm.ui.value.snapshot
                    ?.directCapable == true,
            )

            vm.setDirect(true)
            assertTrue(vm.ui.value.isDirty)
            vm.apply()
            dispatcher.scheduler.advanceUntilIdle()

            verify(exactly = 1) { hub.bind(SYNTHETIC_ID.toString(), SATELLITE_ID, TYPE) }
            assertNull(finished().errorMessage)
            assertNull(finished().warningMessage)
            assertEquals(
                SYNTHETIC_ID.toString(),
                vm.ui.value.snapshot
                    ?.slotId,
            )
            assertTrue(vm.ui.value.committedDirectOn)
            assertFalse(vm.ui.value.isDirty)
        }

    private fun twoSteps(): List<ApplyStep> =
        listOf(
            ApplyStep("direct", res(R.string.binding_label_connection)),
            ApplyStep("apply", res(R.string.binding_label_destination)),
        )

    private companion object {
        const val SATELLITE_ID = "satellite:mid:abc"
        const val BT_ID = "bt:AA:BB"
        const val FRAMEWORK_ID = 60
        const val SYNTHETIC_ID = -1000
        const val VID = 0x054C
        const val PID = 0x0CE6
        const val KEY = (VID shl 16) or PID
        const val TYPE = 2
        const val DIRECT_TIMEOUT_MS = 20_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        const val APPLY_TIMEOUT_MS = 8_000L
        const val HALF_FADED = 0.5f
        const val OPAQUE = 1f
        const val EXACT = 0f
    }
}
