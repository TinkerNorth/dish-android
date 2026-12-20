// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.store.ButtonRemapStore
import com.tinkernorth.dish.source.store.ControllerDeadzoneStore
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.source.store.TrackpadPickStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.PathCapabilities
import com.tinkernorth.dish.ui.main.PathCard
import com.tinkernorth.dish.ui.main.PathRisk
import com.tinkernorth.dish.ui.main.SlotInputType
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerDetailViewModelTest {
    private lateinit var deadzones: ControllerDeadzoneStore
    private lateinit var remaps: ButtonRemapStore
    private lateinit var motion: MotionEnabledStore
    private lateinit var rumble: RumbleEnabledStore
    private lateinit var mic: MicEnabledStore
    private lateinit var speaker: SpeakerEnabledStore
    private lateinit var trackpad: TrackpadPickStore
    private lateinit var registry: PhysicalGamepadRegistry
    private lateinit var usb: UsbGamepadManager
    private lateinit var vm: ControllerDetailViewModel

    @Before
    fun setUp() {
        deadzones = ControllerDeadzoneStore(null)
        remaps = ButtonRemapStore(null)
        val storeContext = mockk<Context>(relaxed = true)
        motion = MotionEnabledStore(mockk(relaxed = true) { every { all() } returns emptyList() })
        rumble = RumbleEnabledStore(storeContext)
        mic = MicEnabledStore(storeContext)
        speaker = SpeakerEnabledStore(storeContext)
        trackpad = TrackpadPickStore(mockk(relaxed = true) { every { all() } returns emptyList() })
        val toggles =
            SlotToggleStores(
                motion = motion,
                rumble = rumble,
                mic = mic,
                speaker = speaker,
                trackpadPick = trackpad,
                global = GlobalFeatureSettingsStore(null),
            )
        registry = mockk(relaxed = true)
        usb = mockk(relaxed = true)
        vm =
            ControllerDetailViewModel(
                context = mockk<Context>(relaxed = true),
                hub = mockk<ConnectionCoordinator>(relaxed = true),
                pads =
                    PhysicalPadSources(
                        registry = registry,
                        native = mockk(relaxed = true),
                        usb = usb,
                        pathPrefs = mockk(relaxed = true),
                        steamBle = mockk(relaxed = true),
                    ),
                toggles = toggles,
                deadzones = deadzones,
                remaps = remaps,
                capabilityComposer = mockk<CapabilityComposer>(relaxed = true),
                micPermission = mockk<MicPermissionGate>(relaxed = true),
            )
    }

    @Test
    fun `slot-scoped detail flows ignore edits to sibling slots and emit updates for the target slot`() =
        runTest(StandardTestDispatcher()) {
            val target = "slot-A"
            val sibling = "slot-B"

            val dzList = mutableListOf<StickDeadzones>()
            val motionList = mutableListOf<Boolean>()
            val rumbleList = mutableListOf<Boolean>()
            val micList = mutableListOf<Boolean>()
            val speakerList = mutableListOf<Boolean>()
            val trackpadList = mutableListOf<TrackpadPick?>()
            val remapList = mutableListOf<Map<RemapButton, RemapButton>>()

            val jobs =
                listOf(
                    backgroundScope.launch { vm.deadzoneFor(target).collect(dzList::add) },
                    backgroundScope.launch { vm.motionFor(target).collect(motionList::add) },
                    backgroundScope.launch { vm.rumbleFor(target).collect(rumbleList::add) },
                    backgroundScope.launch { vm.micFor(target).collect(micList::add) },
                    backgroundScope.launch { vm.speakerFor(target).collect(speakerList::add) },
                    backgroundScope.launch { vm.trackpadFor(target).collect(trackpadList::add) },
                    backgroundScope.launch { vm.remapsFor(target).collect(remapList::add) },
                )
            runCurrent()

            // Edit sibling slot across all 7 stores -> zero emissions for target slot.
            vm.setDeadzones(sibling, 0.25f, 0.30f)
            vm.setMotion(sibling, false)
            vm.setRumble(sibling, false)
            vm.setMic(sibling, true)
            vm.setSpeaker(sibling, false)
            vm.setTrackpadPick(sibling, TrackpadPick.MOUSE)
            vm.setRemap(sibling, RemapButton.SOUTH, RemapButton.EAST)
            runCurrent()

            assertEquals(1, dzList.size)
            assertEquals(1, motionList.size)
            assertEquals(1, rumbleList.size)
            assertEquals(1, micList.size)
            assertEquals(1, speakerList.size)
            assertEquals(1, trackpadList.size)
            assertEquals(1, remapList.size)

            // Edit target slot -> each scoped flow emits its updated value.
            vm.setDeadzones(target, 0.20f, 0.15f)
            vm.setMotion(target, false)
            vm.setRumble(target, false)
            vm.setMic(target, true)
            vm.setSpeaker(target, false)
            vm.setTrackpadPick(target, TrackpadPick.PAD)
            vm.setRemap(target, RemapButton.WEST, RemapButton.NORTH)
            runCurrent()

            assertEquals(StickDeadzones(0.20f, 0.15f), dzList.last())
            assertEquals(false, motionList.last())
            assertEquals(false, rumbleList.last())
            assertEquals(true, micList.last())
            assertEquals(false, speakerList.last())
            assertEquals(TrackpadPick.PAD, trackpadList.last())
            assertEquals(mapOf(RemapButton.WEST to RemapButton.NORTH), remapList.last())

            jobs.forEach { it.cancel() }
        }

    @Test
    fun `detailFor exposes usbDirectCapable for an unambiguous same-model stale Bluetooth pad and setUsbDirect targets it`() {
        val btDualSense =
            PhysicalGamepadRegistry.Device(
                id = 7,
                name = "DualSense Wireless Controller",
                vendorId = 0x054C,
                productId = 0x0CE6,
                transport = Transport.Bluetooth,
            )
        every { registry.devices } returns MutableStateFlow(mapOf(7 to btDualSense))
        every { usb.controllers } returns
            MutableStateFlow(
                mapOf(
                    1 to
                        UsbController(
                            vendorId = 0x054C,
                            productId = 0x0CE6,
                            name = "DualSense Wireless Controller",
                            phase = UsbPhase.Routed,
                            usbPresent = true,
                        ),
                ),
            )
        val row = btRow(slotId = "7", physicalId = 7, name = "DualSense Wireless Controller", wiredSwitch = true)

        assertTrue(vm.detailFor(row).usbDirectCapable)
        assertEquals(Transport.Usb, vm.identityFor("7").transport)

        vm.setUsbDirect("7", direct = true)
        verify(exactly = 1) { usb.setPathChoice(0x054C, 0x0CE6, PathChoice.Direct) }
    }

    @Test
    fun `detailFor and setUsbDirect reject cross-PID same-vendor and multi-pad same-model USB theft`() {
        val btDs4 =
            PhysicalGamepadRegistry.Device(
                id = 7,
                name = "Wireless Controller",
                vendorId = 0x054C,
                productId = 0x09CC,
                transport = Transport.Bluetooth,
            )
        every { registry.devices } returns MutableStateFlow(mapOf(7 to btDs4))
        every { usb.controllers } returns
            MutableStateFlow(
                mapOf(
                    1 to
                        UsbController(
                            vendorId = 0x054C,
                            productId = 0x0CE6,
                            name = "DualSense Wireless Controller",
                            phase = UsbPhase.Routed,
                            usbPresent = true,
                        ),
                ),
            )
        val ds4Row = btRow(slotId = "7", physicalId = 7, name = "Wireless Controller", wiredSwitch = true)

        // Cross-PID: BT DS4 (054C:09CC) must NOT steal a separate USB DualSense (054C:0CE6).
        assertFalse(vm.detailFor(ds4Row).usbDirectCapable)
        assertEquals(Transport.Bluetooth, vm.identityFor("7").transport)
        vm.setUsbDirect("7", direct = true)
        verify(exactly = 0) { usb.setPathChoice(any(), any(), any()) }

        // Multi-pad same-model: BT DualSense Pad A (7) + USB DualSense Pad B (8) must NOT expose Direct on Pad A.
        val btPadA = btDs4.copy(id = 7, name = "DualSense", productId = 0x0CE6, transport = Transport.Bluetooth)
        val usbPadB = btPadA.copy(id = 8, transport = Transport.Usb)
        every { registry.devices } returns MutableStateFlow(mapOf(7 to btPadA, 8 to usbPadB))
        val padARow = btRow(slotId = "7", physicalId = 7, name = "DualSense", wiredSwitch = true)

        assertFalse(vm.detailFor(padARow).usbDirectCapable)
        assertEquals(Transport.Bluetooth, vm.identityFor("7").transport)
        vm.setUsbDirect("7", direct = true)
        verify(exactly = 0) { usb.setPathChoice(any(), any(), any()) }
    }

    private fun btRow(
        slotId: String,
        physicalId: Int,
        name: String,
        wiredSwitch: Boolean,
    ): ControllerRow {
        val caps = PathCapabilities(rumble = true, motion = true)
        return ControllerRow(
            slot = ControllerSlot(id = slotId, inputType = SlotInputType.PHYSICAL, name = name, physicalDeviceId = physicalId),
            connections = emptyList(),
            motionCap = SlotCapabilities.NONE,
            pathCard =
                PathCard(
                    currentMode = InputPathMode.Standard,
                    selected = PathChoice.Standard,
                    transport = Transport.Bluetooth,
                    directAvailable = false,
                    recognized = true,
                    restoring = false,
                    standard = caps,
                    direct = caps,
                    directPollHz = 0,
                    risk = PathRisk.None,
                    wiredSwitchAvailable = wiredSwitch,
                ),
        )
    }
}
