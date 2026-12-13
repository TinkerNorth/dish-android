// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.inputrate.SlotInputRates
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
    fun `streaming usb direct physical pad shows full metrics and configure action`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap = capsWith(enabled = setOf(Feature.MOTION)),
                    pathCard = path(transport = Transport.Usb, mode = InputPathMode.Direct, directPollHz = 250),
                    inputRates = SlotInputRates(controllerHz = 240, gyroHz = 250),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
                ),
            )

        assertEquals(R.drawable.ic_gamepad, model.tileIconRes)
        assertEquals(R.string.card_conn_usb_direct, model.connectionRes)
        assertEquals(78, model.battery?.percent)
        assertFalse(model.battery?.isLow ?: true)
        assertEquals(StatusMarkKind.DOT, model.status.mark)
        assertEquals(StatusTone.SUCCESS, model.status.tone)
        assertEquals(R.string.card_status_streaming, model.status.text.resId)
        assertFalse(model.status.banded)
        assertNull(model.status.fix)
        assertEquals(StatusMarkKind.DOT, model.sendsTo.mark)
        assertEquals(R.string.card_sends_slot_of, model.sendsTo.prefix?.resId)
        assertEquals(1, model.sendsTo.prefix?.intArg1)
        assertEquals(4, model.sendsTo.prefix?.intArg2)
        assertEquals("Living Room PC", model.sendsTo.hostName)
        assertEquals(
            EmulateAsDisplay.ResourceLabel(bundledControllerTypeLabelRes(CONTROLLER_TYPE_DUALSENSE)),
            model.emulateAs,
        )
        val rates = model.rates as RatesDisplay.Active
        assertEquals(RateValueDisplay.Measured(250), rates.input)
        assertEquals(RateValueDisplay.Measured(250), rates.motion)
        assertEquals(R.string.binding_action_configure, model.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.TONAL, model.actionBar.emphasis)
        assertFalse(model.actionBar.showConfigureIcon)
    }

    @Test
    fun `virtual pad hides battery shows screen peak rate and offers open gamepad with tune icon`() {
        val bound = satSummary(slotId = VIRTUAL_SLOT_ID, type = CONTROLLER_TYPE_XBOX)
        val model =
            mapControllerCard(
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
                ),
            )

        assertEquals(R.drawable.ic_phone, model.tileIconRes)
        assertEquals(R.string.card_conn_this_phone, model.connectionRes)
        assertNull(model.battery)
        val rates = model.rates as RatesDisplay.Active
        assertEquals(RateValueDisplay.Peak(120), rates.input)
        assertNull(rates.motion)
        assertEquals(R.string.card_action_open_gamepad, model.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.TONAL, model.actionBar.emphasis)
        assertEquals(ControllerPrimaryTarget.OPEN_GAMEPAD, model.actionBar.primaryTarget)
        assertTrue(model.actionBar.showConfigureIcon)
    }

    @Test
    fun `physical pad with phone touchpad openable offers open touchpad and tune icon`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    pointer = PointerSlotUi(mode = "ds4", touchpadOpenable = true, mouseOpenable = true),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
                ),
            )

        assertEquals(R.string.card_action_open_touchpad, model.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.TONAL, model.actionBar.emphasis)
        assertEquals(ControllerPrimaryTarget.OPEN_TOUCHPAD, model.actionBar.primaryTarget)
        assertTrue(model.actionBar.showConfigureIcon)
    }

    @Test
    fun `unbound pad shows filled bind button and muted placeholders`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(bound = null),
                    connections = emptyList(),
                    pathCard = path(transport = Transport.Bluetooth, mode = InputPathMode.Standard, directAvailable = false),
                ),
            )

        assertEquals(R.string.card_conn_bluetooth, model.connectionRes)
        assertEquals(StatusMarkKind.RING, model.status.mark)
        assertEquals(StatusTone.PRIMARY, model.status.tone)
        assertEquals(R.string.card_status_connected, model.status.text.resId)
        assertEquals(StatusMarkKind.DASH, model.sendsTo.mark)
        assertEquals(R.string.binding_card_not_bound, model.sendsTo.prefix?.resId)
        assertTrue(model.sendsTo.muted)
        assertEquals(EmulateAsDisplay.NotSet, model.emulateAs)
        assertEquals(RatesDisplay.Empty(R.string.card_value_not_streaming), model.rates)
        assertEquals(R.string.card_action_bind, model.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.FILLED, model.actionBar.emphasis)
        assertFalse(model.actionBar.showConfigureIcon)
    }

    @Test
    fun `disconnecting pad hides battery shows not connected and held slot`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(isDisconnecting = true, battery = BatteryUi(level = 42, charging = false)),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
                ),
            )

        assertNull(model.battery)
        assertEquals(StatusMarkKind.RING, model.status.mark)
        assertEquals(StatusTone.MUTED, model.status.tone)
        assertEquals(R.string.card_status_not_connected, model.status.text.resId)
        assertFalse(model.status.banded)
        assertEquals(StatusMarkKind.RING, model.sendsTo.mark)
        assertEquals(StatusTone.WARNING, model.sendsTo.tone)
        assertEquals(R.string.card_sends_slot_of_held, model.sendsTo.prefix?.resId)
        assertEquals(RatesDisplay.Empty(R.string.card_value_not_streaming), model.rates)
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
    fun `hardware failure outranks guessed layout and feature problems with error band`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    pathCard = path(risk = PathRisk.GuessedLayout).copy(needsReplug = true),
                ),
            )

        assertEquals(StatusMarkKind.CROSS, model.status.mark)
        assertEquals(StatusTone.ERROR, model.status.tone)
        assertEquals(R.string.card_status_not_responding, model.status.text.resId)
        assertTrue(model.status.banded)
        assertNull(model.status.fix)
    }

    @Test
    fun `guessed direct layout shows warning band and Check buttons fix`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    pathCard = path(mode = InputPathMode.Direct, risk = PathRisk.GuessedLayout),
                ),
            )

        assertEquals(StatusMarkKind.TRIANGLE, model.status.mark)
        assertEquals(StatusTone.WARNING, model.status.tone)
        assertEquals(R.string.card_status_layout_guessed, model.status.text.resId)
        assertTrue(model.status.banded)
        assertEquals(R.string.card_fix_check_buttons, model.status.fix?.labelRes)
        assertEquals(ControllerFixTarget.CHECK_BUTTONS, model.status.fix?.target)
    }

    @Test
    fun `single and multiple features needing Direct pick named vs counted warning with Use Direct fix`() {
        val single =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    pathCard =
                        path(
                            mode = InputPathMode.Standard,
                            standard = PathCapabilities(rumble = true, motion = false),
                            direct = PathCapabilities(rumble = true, motion = true),
                            suggestDirectForTouch = false,
                        ),
                ),
            )
        assertEquals(R.string.card_status_motion_needs_direct, single.status.text.resId)
        assertEquals(ControllerFixTarget.USE_DIRECT, single.status.fix?.target)

        val plural =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    pathCard =
                        path(
                            mode = InputPathMode.Standard,
                            standard = PathCapabilities(rumble = false, motion = false),
                            direct = PathCapabilities(rumble = true, motion = true),
                            suggestDirectForTouch = true,
                        ),
                ),
            )
        assertEquals(R.plurals.card_status_n_features_need_direct, plural.status.text.resId)
        assertEquals(3, plural.status.text.intArg1)
        assertEquals(ControllerFixTarget.USE_DIRECT, plural.status.fix?.target)
    }

    @Test
    fun `runtime down features combine into N problems with See all fix when multiple fail`() {
        val single =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap = capsWith(enabled = setOf(Feature.MIC), runtimeDown = setOf(Feature.MIC)),
                ),
            )
        assertEquals(R.string.card_status_mic_needs_access, single.status.text.resId)
        assertEquals(R.string.card_fix_allow, single.status.fix?.labelRes)

        val multiple =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    motionCap =
                        capsWith(
                            enabled = setOf(Feature.MIC, Feature.SPEAKER),
                            runtimeDown = setOf(Feature.MIC, Feature.SPEAKER),
                        ),
                ),
            )
        assertEquals(R.plurals.card_status_n_problems, multiple.status.text.resId)
        assertEquals(2, multiple.status.text.intArg1)
        assertEquals(R.string.card_fix_see_all, multiple.status.fix?.labelRes)
        assertEquals(ControllerFixTarget.OPEN_CONFIG, multiple.status.fix?.target)
    }

    @Test
    fun `slots full and generic apply errors drive filled escalation buttons`() {
        val full =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = false, applyError = "slots_full"),
                ),
            )
        assertEquals(StatusMarkKind.CROSS, full.sendsTo.mark)
        assertEquals(R.string.card_sends_no_free_slot, full.sendsTo.prefix?.resId)
        assertEquals(R.string.card_action_bind_elsewhere, full.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.FILLED, full.actionBar.emphasis)
        assertTrue(full.actionBar.showConfigureIcon)

        val otherError =
            mapControllerCard(
                ControllerRow(
                    slot = slot(),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = false, applyError = "backend_error"),
                ),
            )
        assertEquals(R.string.card_sends_couldnt_bind, otherError.sendsTo.prefix?.resId)
        assertEquals(R.string.card_action_try_again, otherError.actionBar.primaryLabelRes)
        assertEquals(ControllerPrimaryTarget.RETRY_BIND, otherError.actionBar.primaryTarget)
        assertEquals(CardButtonEmphasis.FILLED, otherError.actionBar.emphasis)
    }

    @Test
    fun `bluetooth destination omits slot count and reports Not available for rates`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(bound = btSummary(profile = "PlayStation")),
                    connections = emptyList(),
                ),
            )

        assertEquals(StatusMarkKind.DOT, model.sendsTo.mark)
        assertNull(model.sendsTo.prefix)
        assertEquals("Steam Deck", model.sendsTo.hostName)
        assertEquals(EmulateAsDisplay.RawLabel("PlayStation"), model.emulateAs)
        assertEquals(RatesDisplay.Empty(R.string.card_value_not_available), model.rates)
    }

    @Test
    fun `moonlight destination resolves moonlight emulated controller type label`() {
        val model =
            mapControllerCard(
                ControllerRow(
                    slot = slot(bound = moonlightSummary(type = NINTENDO)),
                    connections = emptyList(),
                    slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
                ),
            )

        assertEquals(
            EmulateAsDisplay.ResourceLabel(moonlightTypeLabelRes(NINTENDO)),
            model.emulateAs,
        )
        assertNotNull(model.rates as? RatesDisplay.Active)
    }
}
