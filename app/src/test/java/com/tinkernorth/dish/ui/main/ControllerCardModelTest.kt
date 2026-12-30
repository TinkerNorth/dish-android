// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.common.bundledControllerTypeLabelRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerCardModelTest {
    private fun satSummary(
        id: String = "sat-1",
        label: String = "Living Room PC",
        live: LinkState = LinkState.Connected,
        type: Int = CONTROLLER_TYPE_DUALSENSE,
        slotId: String = "pad-1",
    ) = ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = label,
        detail = "192.168.1.40:5555",
        live = live,
        boundSlotIds = listOf(slotId),
        satelliteControllerTypes = mapOf(slotId to type),
    )

    private fun btSummary(profile: String? = "PlayStation") =
        ConnectionSummary(
            id = "bt-1",
            kind = ConnectionKind.BLUETOOTH,
            label = "Steam Deck",
            detail = "AA:BB:CC:DD:EE:FF",
            live = LinkState.Connected,
            boundSlotIds = listOf("pad-1"),
            btProfile = profile,
        )

    private fun moonlightSummary(
        live: LinkState = LinkState.Connected,
        type: Int = NINTENDO,
    ) = ConnectionSummary(
        id = "ml-1",
        kind = ConnectionKind.MOONLIGHT,
        label = "Office PC",
        detail = "192.168.1.50",
        live = live,
        boundSlotIds = listOf("pad-1"),
        satelliteControllerTypes = mapOf("pad-1" to type),
    )

    private fun slot(
        id: String = "pad-1",
        inputType: SlotInputType = SlotInputType.PHYSICAL,
        name: String = "DualSense",
        bound: ConnectionSummary? = satSummary(slotId = id),
        battery: BatteryUi? = BatteryUi(level = 78, charging = false),
        isDisconnecting: Boolean = false,
    ) = ControllerSlot(
        id = id,
        inputType = inputType,
        name = name,
        physicalDeviceId = if (inputType == SlotInputType.PHYSICAL) 1 else -1,
        boundConnectionId = bound?.id,
        boundStatus = bound,
        battery = battery,
        isDisconnecting = isDisconnecting,
    )

    private fun path(
        transport: Transport = Transport.Usb,
        mode: InputPathMode = InputPathMode.Direct,
        directAvailable: Boolean = true,
        risk: PathRisk = PathRisk.None,
        standard: PathCapabilities = PathCapabilities(rumble = true, motion = false),
        direct: PathCapabilities = PathCapabilities(rumble = true, motion = true),
        directPollHz: Int = 250,
        suggestDirectForTouch: Boolean = false,
        failure: DirectClaimFailure? = null,
    ) = PathCard(
        transport = transport,
        currentMode = mode,
        selected = if (mode == InputPathMode.Direct) PathChoice.Direct else PathChoice.Standard,
        directAvailable = directAvailable,
        recognized = true,
        risk = risk,
        standard = standard,
        direct = direct,
        directPollHz = directPollHz,
        suggestDirectForTouch = suggestDirectForTouch,
        restoring = false,
        failure = failure,
    )

    private fun capsWith(
        enabled: Set<Feature> = emptySet(),
        runtimeDown: Set<Feature> = emptySet(),
    ) = SlotCapabilities(
        controller = CapabilitySet(enabled),
        transport = CapabilitySet(enabled),
        type = CapabilitySet(enabled),
        host = CapabilitySet(enabled),
        userEnabled = CapabilitySet(enabled),
        runtimeDown = CapabilitySet(runtimeDown),
    )

    @Test
    fun `streaming usb direct physical pad shows hardware status on Controller card and live route facts on Binding card`() {
        val row =
            ControllerRow(
                slot = slot(),
                connections = emptyList(),
                motionCap = capsWith(enabled = setOf(Feature.MOTION, Feature.RUMBLE, Feature.MIC)),
                pathCard = path(transport = Transport.Usb, mode = InputPathMode.Direct, directPollHz = 250),
                inputRates = SlotInputRates(controllerHz = 240, gyroHz = 250),
                slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
            )

        val ctrl = mapControllerCard(row)
        assertEquals(R.drawable.ic_gamepad, ctrl.tileIconRes)
        assertEquals(R.string.dish_usb_direct, ctrl.connectionRes)
        assertEquals(78, ctrl.battery?.percent)
        assertFalse(ctrl.battery?.isLow ?: true)
        assertEquals(StatusMarkKind.RING, ctrl.status.mark)
        assertEquals(StatusTone.PRIMARY, ctrl.status.tone)
        assertEquals(R.string.dish_connected, ctrl.status.text.resId)
        assertEquals(
            listOf(R.string.dish_motion, R.string.dish_rumble, R.string.dish_microphone),
            ctrl.supportedGlyphs.map { it.labelRes },
        )
        assertEquals(StatusMarkKind.DOT, ctrl.bindingFact.mark)
        assertEquals(StatusTone.SUCCESS, ctrl.bindingFact.markTone)
        assertEquals(R.string.dish_streaming, ctrl.bindingFact.prefixRes)
        assertEquals("Living Room PC", ctrl.bindingFact.hostName)
        assertEquals(R.string.dish_open_binding, ctrl.actionBar?.primaryLabelRes)
        assertEquals(CardButtonEmphasis.TONAL, ctrl.actionBar?.emphasis)
        assertEquals(ControllerPrimaryTarget.OPEN_BINDING, ctrl.actionBar?.primaryTarget)

        val binding = mapBindingCard(row, rttMs = 4L)
        assertNotNull(binding)
        assertEquals(StatusMarkKind.DOT, binding!!.status.mark)
        assertEquals(StatusTone.SUCCESS, binding.status.tone)
        assertEquals(R.string.dish_streaming, binding.status.text.resId)
        assertEquals("Living Room PC", binding.destinationName)
        assertEquals(
            EmulateAsDisplay.ResourceLabel(bundledControllerTypeLabelRes(CONTROLLER_TYPE_DUALSENSE)),
            binding.emulateAs,
        )
        assertEquals(R.string.dish_n_of_n, binding.slotFact.text.resId)
        assertEquals(1, binding.slotFact.text.intArg1)
        assertEquals(4, binding.slotFact.text.intArg2)
        val rates = binding.rates as BindingRatesDisplay.Live
        assertEquals(RateValueDisplay.Measured(250), rates.input)
        assertEquals(4L, rates.rttMs)
        assertNull(binding.primaryAction)
    }

    @Test
    fun `virtual pad offers Open gamepad on Binding card and Open binding on Controller card`() {
        val bound = satSummary(slotId = VIRTUAL_SLOT_ID, type = CONTROLLER_TYPE_XBOX)
        val row =
            ControllerRow(
                slot =
                    slot(
                        id = VIRTUAL_SLOT_ID,
                        inputType = SlotInputType.VIRTUAL,
                        name = "On-screen controller",
                        bound = bound,
                        battery = BatteryUi(level = 50, charging = false),
                    ),
                connections = listOf(bound),
                screenPeakHz = 120,
                slotAssignment = SlotAssignment(slotNumber = 2, maxSlots = 4, registered = true),
            )

        val ctrl = mapControllerCard(row)
        assertEquals(R.drawable.ic_phone, ctrl.tileIconRes)
        assertEquals(R.string.dish_this_phone, ctrl.connectionRes)
        assertNull(ctrl.battery)
        assertEquals(R.string.dish_open_binding, ctrl.actionBar?.primaryLabelRes)
        assertEquals(ControllerPrimaryTarget.OPEN_BINDING, ctrl.actionBar?.primaryTarget)

        val binding = mapBindingCard(row, rttMs = 3L)!!
        assertNull(binding.battery)
        val rates = binding.rates as BindingRatesDisplay.Live
        assertEquals(RateValueDisplay.Peak(120), rates.input)
        assertEquals(R.string.dish_open_gamepad, binding.primaryAction?.labelRes)
        assertEquals(CardButtonEmphasis.TONAL, binding.primaryAction?.emphasis)
        assertEquals(BindingPrimaryTarget.OPEN_GAMEPAD, binding.primaryAction?.target)
    }

    @Test
    fun `physical pad with phone touchpad openable offers Open touchpad on Binding card only`() {
        val row =
            ControllerRow(
                slot = slot(),
                connections = emptyList(),
                pointer = PointerSlotUi(mode = "ds4", touchpadOpenable = true, mouseOpenable = true),
                slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
            )

        val ctrl = mapControllerCard(row)
        assertEquals(R.string.dish_open_binding, ctrl.actionBar?.primaryLabelRes)

        val binding = mapBindingCard(row)!!
        assertEquals(R.string.dish_open_touchpad, binding.primaryAction?.labelRes)
        assertEquals(CardButtonEmphasis.TONAL, binding.primaryAction?.emphasis)
        assertEquals(BindingPrimaryTarget.OPEN_TOUCHPAD, binding.primaryAction?.target)
    }

    @Test
    fun `unbound Bluetooth pad filters audio glyphs shows Not bound and filled Bind button`() {
        val row =
            ControllerRow(
                slot = slot(bound = null),
                connections = emptyList(),
                motionCap = capsWith(enabled = setOf(Feature.MOTION, Feature.RUMBLE, Feature.MIC, Feature.SPEAKER)),
                pathCard = path(transport = Transport.Bluetooth, mode = InputPathMode.Standard, directAvailable = false),
            )

        assertNull(mapBindingCard(row))
        val ctrl = mapControllerCard(row)
        assertEquals(R.string.dish_bluetooth, ctrl.connectionRes)
        assertEquals(StatusMarkKind.RING, ctrl.status.mark)
        assertEquals(StatusTone.PRIMARY, ctrl.status.tone)
        assertEquals(R.string.dish_connected, ctrl.status.text.resId)
        assertEquals(
            listOf(R.string.dish_motion, R.string.dish_rumble),
            ctrl.supportedGlyphs.map { it.labelRes },
        )
        assertNull(ctrl.bindingFact.mark)
        assertEquals(R.string.dish_not_bound, ctrl.bindingFact.prefixRes)
        assertTrue(ctrl.bindingFact.muted)
        assertEquals(R.string.dish_bind, ctrl.actionBar?.primaryLabelRes)
        assertEquals(CardButtonEmphasis.FILLED, ctrl.actionBar?.emphasis)
    }

    @Test
    fun `disconnecting pad hides battery collapses Controller action bar and pauses Binding card`() {
        val row =
            ControllerRow(
                slot = slot(isDisconnecting = true, battery = BatteryUi(level = 42, charging = false)),
                connections = emptyList(),
                slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
            )

        val ctrl = mapControllerCard(row)
        assertNull(ctrl.battery)
        assertEquals(StatusMarkKind.RING, ctrl.status.mark)
        assertEquals(StatusTone.MUTED, ctrl.status.tone)
        assertEquals(R.string.dish_not_connected, ctrl.status.text.resId)
        assertFalse(ctrl.status.banded)
        assertNull(ctrl.actionBar)

        val binding = mapBindingCard(row)!!
        assertNull(binding.battery)
        assertEquals(R.string.dish_waiting_for_controller, binding.status.text.resId)
        assertEquals(R.string.dish_waiting, binding.slotFact.text.resId)
        assertEquals(BindingRatesDisplay.Paused, binding.rates)
    }

    @Test
    fun `charging at 100 percent shows Full text and low uncharged flags warning`() {
        val full =
            mapControllerCard(
                ControllerRow(
                    slot = slot(battery = BatteryUi(level = 100, charging = true)),
                    connections = emptyList(),
                ),
            )
        assertTrue(full.battery?.showFullText == true)
        assertFalse(full.battery?.isLow ?: true)

        val low =
            mapControllerCard(
                ControllerRow(
                    slot = slot(battery = BatteryUi(level = 12, charging = false)),
                    connections = emptyList(),
                ),
            )
        assertFalse(low.battery?.showFullText ?: true)
        assertTrue(low.battery?.isLow == true)
    }

    @Test
    fun `the battery's spoken state is low, then charging, then discharging`() {
        assertEquals(R.string.battery_state_low, batteryStateRes(BatteryUi(level = 5, charging = false)))
        assertEquals(R.string.battery_state_charging, batteryStateRes(BatteryUi(level = 5, charging = true)))
        assertEquals(R.string.battery_state_discharging, batteryStateRes(BatteryUi(level = 50, charging = false)))
        assertEquals(R.string.battery_state_discharging, batteryStateRes(BatteryUi(level = null, charging = false)))
    }

    @Test
    fun `hardware failure outranks guessed layout and Direct warnings with error band`() {
        val row =
            ControllerRow(
                slot = slot(),
                connections = emptyList(),
                pathCard = path(risk = PathRisk.GuessedLayout).copy(needsReplug = true),
            )
        val ctrl = mapControllerCard(row)
        assertEquals(StatusMarkKind.CROSS, ctrl.status.mark)
        assertEquals(StatusTone.ERROR, ctrl.status.tone)
        assertEquals(R.string.dish_not_responding, ctrl.status.text.resId)
        assertTrue(ctrl.status.banded)
        assertNull(ctrl.status.fix)
        assertNull(ctrl.actionBar)

        val binding = mapBindingCard(row)!!
        assertEquals(StatusMarkKind.CROSS, binding.status.mark)
        assertEquals(StatusTone.ERROR, binding.status.tone)
        assertEquals(R.string.dish_not_responding, binding.status.text.resId)
        assertEquals(BindingRatesDisplay.Paused, binding.rates)
    }

    @Test
    fun `Direct permission denied and Direct available emit inline Allow and Switch fixes`() {
        val denied =
            mapControllerCard(
                ControllerRow(
                    slot = slot(bound = null),
                    connections = emptyList(),
                    pathCard = path(mode = InputPathMode.Standard, failure = DirectClaimFailure.PermissionDenied),
                ),
            )
        assertEquals(R.string.dish_needs_direct, denied.status.text.resId)
        assertEquals(R.string.dish_allow, denied.status.fix?.labelRes)
        assertEquals(ControllerFixTarget.USE_DIRECT, denied.status.fix?.target)

        val optional =
            mapControllerCard(
                ControllerRow(
                    slot = slot(bound = null),
                    connections = emptyList(),
                    pathCard =
                        path(
                            mode = InputPathMode.Standard,
                            standard = PathCapabilities(rumble = true, motion = true),
                            direct = PathCapabilities(rumble = true, motion = true),
                        ),
                ),
            )
        assertEquals(R.string.dish_direct_available, optional.status.text.resId)
        assertEquals(R.string.dish_switch, optional.status.fix?.labelRes)
        assertEquals(ControllerFixTarget.USE_DIRECT, optional.status.fix?.target)
    }

    @Test
    fun `runtime down features and host audio off surface on Binding card worst-first`() {
        val micDown =
            mapBindingCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap = capsWith(enabled = setOf(Feature.MIC), runtimeDown = setOf(Feature.MIC)),
                ),
            )!!
        assertEquals(R.string.dish_microphone_needs_access, micDown.status.text.resId)
        assertEquals(R.string.dish_allow, micDown.status.fix?.labelRes)
        assertEquals(BindingFixTarget.ALLOW_MIC, micDown.status.fix?.target)

        val micOffOnPc =
            mapBindingCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap = capsWith(enabled = setOf(Feature.MIC)),
                ),
                hostFeatures = HostFeatureSet.SATELLITE_DEFAULT.copy(controllerMic = false),
            )!!
        assertEquals(R.string.dish_microphone_off_on_the_pc, micOffOnPc.status.text.resId)

        val multiple =
            mapBindingCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap =
                        capsWith(
                            enabled = setOf(Feature.MIC, Feature.SPEAKER),
                            runtimeDown = setOf(Feature.MIC, Feature.SPEAKER),
                        ),
                ),
            )!!
        assertEquals(R.plurals.dish_n_problems, multiple.status.text.resId)
        assertEquals(2, multiple.status.text.intArg1)
        assertEquals(R.string.dish_see_all, multiple.status.fix?.labelRes)
        assertEquals(BindingFixTarget.EDIT_BINDING, multiple.status.fix?.target)
    }

    @Test
    fun `slots full and generic apply errors drive filled escalation buttons on Binding card`() {
        val full =
            mapBindingCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = false, applyError = "slots_full"),
                ),
            )!!
        assertEquals(R.string.dish_no_free_slot, full.status.text.resId)
        assertEquals(R.string.dish_pc_full_n_of_n, full.slotFact.text.resId)
        assertEquals(4, full.slotFact.text.intArg1)
        assertEquals(R.string.dish_bind_elsewhere, full.primaryAction?.labelRes)
        assertEquals(CardButtonEmphasis.FILLED, full.primaryAction?.emphasis)
        assertEquals(BindingPrimaryTarget.EDIT_BINDING, full.primaryAction?.target)

        val otherError =
            mapBindingCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = false, applyError = "backend_error"),
                ),
            )!!
        assertEquals(R.string.dish_couldn_t_apply, otherError.status.text.resId)
        assertEquals(R.string.dish_try_again, otherError.primaryAction?.labelRes)
        assertEquals(BindingPrimaryTarget.RETRY_BIND, otherError.primaryAction?.target)
        assertEquals(CardButtonEmphasis.FILLED, otherError.primaryAction?.emphasis)
    }

    @Test
    fun `bluetooth destination reports 1 pad Bluetooth slot and Direct link rates`() {
        val binding =
            mapBindingCard(
                ControllerRow(
                    slot = slot(bound = btSummary(profile = "PlayStation")),
                    connections = emptyList(),
                ),
            )!!

        assertEquals("Steam Deck", binding.destinationName)
        assertEquals(EmulateAsDisplay.RawLabel("PlayStation"), binding.emulateAs)
        assertEquals(R.string.dish_one_pad_bluetooth, binding.slotFact.text.resId)
        assertEquals(BindingRatesDisplay.DirectLink, binding.rates)
    }

    @Test
    fun `moonlight destination resolves moonlight emulated controller type label`() {
        val binding =
            mapBindingCard(
                ControllerRow(
                    slot = slot(bound = moonlightSummary(type = NINTENDO)),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
                ),
                rttMs = 6L,
            )!!

        assertEquals(
            EmulateAsDisplay.ResourceLabel(moonlightTypeLabelRes(NINTENDO)),
            binding.emulateAs,
        )
        val rates = binding.rates as? BindingRatesDisplay.Live
        assertNotNull(rates)
        assertEquals(6L, rates?.rttMs)
    }
}
