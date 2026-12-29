// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.GlobalLightBarMode
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.fakes.FakeSatellitePairingPort
import com.tinkernorth.dish.fakes.FakeShellPlatformBridge
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.PadSkinPreferenceStore
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.visibleBindingGlyphs
import com.tinkernorth.dish.ui.main.APPLY_ERROR_OK
import com.tinkernorth.dish.ui.main.APPLY_ERROR_SLOTS_FULL
import com.tinkernorth.dish.ui.main.BindingFixTarget
import com.tinkernorth.dish.ui.main.BindingPrimaryTarget
import com.tinkernorth.dish.ui.main.BindingRatesDisplay
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.CardTextSpec
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.PathCapabilities
import com.tinkernorth.dish.ui.main.PathCard
import com.tinkernorth.dish.ui.main.PathRisk
import com.tinkernorth.dish.ui.main.PointerSlotUi
import com.tinkernorth.dish.ui.main.SlotAssignment
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.mapBindingCard
import com.tinkernorth.dish.ui.main.mapControllerCard
import com.tinkernorth.dish.ui.main.parseDishDeepLinkParts
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class D88FourObjectIaTest {
    private val context: Context = stubContext()

    private val sourceRoot: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main/java/com/tinkernorth/dish"), File(it, "app/src/main/java/com/tinkernorth/dish")) }
            .first { it.isDirectory }

    // -------------------------------------------------------------------------
    // 1. Place 1 Home: Binding Card Status, Facts, Actions, Context Menu
    // -------------------------------------------------------------------------

    @Test
    fun `mapBindingCard returns null for unbound controller and maps live streaming binding card cleanly`() {
        val unboundRow = row(slot = slot(id = "pad-1", bound = null))
        assertNull(mapBindingCard(unboundRow))

        val sat =
            connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected, mapOf("pad-1" to CONTROLLER_TYPE_PLAYSTATION))
        val liveRow =
            row(
                slot = slot(id = "pad-1", name = "DualSense", bound = sat),
                assignment = SlotAssignment(slotNumber = 2, maxSlots = 16, registered = true, applyError = APPLY_ERROR_OK),
                inputRates = SlotInputRates(controllerHz = 500, controllerPeakHz = 500, gyroHz = 250),
                pathCard = usbDirectPath(directPollHz = 500),
            )
        val display = requireNotNull(mapBindingCard(liveRow, rttMs = 4L))
        assertEquals("DualSense", display.name)
        assertEquals("Den PC", display.destinationName)
        assertEquals(R.drawable.ic_gamepad, display.tileIconRes)
        assertEquals(StatusMarkKind.DOT, display.status.mark)
        assertEquals(StatusTone.SUCCESS, display.status.tone)
        assertEquals(CardTextSpec.Text(R.string.dish_streaming), display.status.text)
        assertEquals(CardTextSpec.Text(R.string.dish_n_of_n, 2, 16), display.slotFact.text)
        assertTrue(display.rates is BindingRatesDisplay.Live)
        assertNull(display.primaryAction)

        val ui = requireNotNull(bindingCardUiFrom(context, liveRow, rttMs = 4L))
        assertEquals("500 Hz · 4 ms", ui.rates.value)
        assertEquals(DishTone.ON_SURFACE, ui.rates.tone)
        assertEquals("res:${R.string.dish_edit_binding}", ui.editActionLabel)
    }

    @Test
    fun `Home keeps play in the binding menu and shows motion input and round trip together`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val capabilities = CapabilitySet(setOf(Feature.MOTION, Feature.GAMEPAD))
        val row =
            row(
                slot = slot(VIRTUAL_SLOT_ID, "On-screen", SlotInputType.VIRTUAL, sat),
                assignment = SlotAssignment(slotNumber = 1, registered = true),
                inputRates = SlotInputRates(gyroHz = 250),
                motionCap = SlotCapabilities(capabilities, capabilities, capabilities, capabilities, capabilities, CapabilitySet.EMPTY),
            )
        val ui = requireNotNull(bindingCardUiFrom(context, row, rttMs = 4L))
        assertTrue(ui.rates.value.contains("250 Hz"))
        assertTrue(ui.rates.value.contains("≤120 Hz"))
        assertTrue(ui.rates.value.contains("4 ms"))
        assertTrue(resolveBindingCardMenuItems(context, row).any { it.id == MENU_BINDING_PRIMARY })
    }

    @Test
    fun `Home shares the other places' actual cards and has no readiness strips`() {
        val source = File(sourceRoot, "ui/screens/HomeScreenSections.kt").readText()
        assertFalse(source.contains("HomeReadinessStripRow"))
        assertTrue(source.contains("ControllerCardListItem("))
        assertTrue(source.contains("ConnectionsCardRow("))
    }

    @Test
    fun `active directions exclude stopped or disabled features and paused routes exclude every live feature`() {
        val sat = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val all = CapabilitySet(Feature.entries.toSet())
        val enabled = CapabilitySet(all.features - Feature.MIC)
        val stopped = CapabilitySet(setOf(Feature.SPEAKER, Feature.LIGHTBAR))
        val row =
            row(
                slot = slot("1", bound = sat),
                assignment = SlotAssignment(slotNumber = 1, registered = true),
                motionCap = SlotCapabilities(all, all, all, all, enabled, stopped),
                pointer = PointerSlotUi(mode = "ds4", touchpadOpenable = true, mouseOpenable = true),
                inputRates = SlotInputRates(controllerHz = 200),
            )
        val ui = requireNotNull(bindingCardUiFrom(context, row))
        assertEquals(
            listOf(R.drawable.ic_gamepad, R.drawable.ic_motion, R.drawable.ic_touchpad, R.drawable.ic_gamepad_virtual),
            ui.toDestination.glyphs.map { it.iconRes },
        )
        assertEquals(
            listOf(
                R.drawable.ic_rumble,
                R.drawable.ic_trigger_rumble,
                R.drawable.ic_trigger_effects,
                R.drawable.ic_player_leds,
                R.drawable.ic_rumble,
            ),
            ui.fromDestination.glyphs.map { it.iconRes },
        )
        assertTrue(ui.rates.value.contains("200 Hz"))
        assertFalse(ui.rates.value.contains("· 0 Hz"))
        val measured = row.copy(inputRates = SlotInputRates(controllerHz = 200, gyroHz = 90))
        val measuredRates = requireNotNull(bindingCardUiFrom(context, measured)).rates.value
        assertTrue(measuredRates.contains("200 Hz"))
        assertTrue(measuredRates.contains("90 Hz"))
        val paused = requireNotNull(bindingCardUiFrom(context, row.copy(slot = row.slot.copy(isDisconnecting = true))))
        assertTrue(paused.paused)
        assertTrue(paused.toDestination.glyphs.isEmpty())
        assertTrue(paused.fromDestination.glyphs.isEmpty())
        assertEquals("res:${R.string.dish_paused}", paused.rates.value)
    }

    @Test
    fun `a mouse routed trackpad and a denied microphone are absent while hardware buttons remain live`() {
        val sat = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val all = CapabilitySet(setOf(Feature.TOUCHPAD, Feature.MIC, Feature.EXTENDED_BUTTONS))
        val switches = CapabilitySet(setOf(Feature.TOUCHPAD, Feature.MIC))
        val row =
            row(
                slot = slot("1", bound = sat),
                assignment = SlotAssignment(slotNumber = 1, registered = true),
                motionCap = SlotCapabilities(all, all, all, all, switches, CapabilitySet.EMPTY),
                pointer = PointerSlotUi(mode = "mouse", touchpadOpenable = true, mouseOpenable = true),
            )
        val card = requireNotNull(mapBindingCard(row))
        assertEquals(setOf(Feature.EXTENDED_BUTTONS), card.liveFeatures.features)
        val granted = requireNotNull(mapBindingCard(row, micPermissionGranted = true))
        assertEquals(setOf(Feature.MIC, Feature.EXTENDED_BUTTONS), granted.liveFeatures.features)
    }

    @Test
    fun `a connected PC pending registration has no measurements before its first assignment`() {
        val sat =
            connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
                .copy(boundSlotIds = listOf("1"), unregisteredSlotIds = setOf("1"))
        val card = requireNotNull(mapBindingCard(row(slot = slot("1", bound = sat))))
        assertEquals(BindingRatesDisplay.Paused, card.rates)
        assertEquals(CardTextSpec.Text(R.string.dish_checking), card.status.text)
    }

    @Test
    fun `a binding stays on Home while its destination summary loads`() {
        val pending = row(slot = slot("1").copy(boundConnectionId = "sat"))
        val card = requireNotNull(bindingCardUiFrom(context, pending))
        assertEquals("1", card.id)
        assertTrue(card.paused)
        assertEquals("res:${R.string.dish_checking}", card.status.label)
        assertTrue(availableControllerRows(listOf(pending)).isEmpty())
        assertTrue(card.toDestination.glyphs.isEmpty())
        assertTrue(card.fromDestination.glyphs.isEmpty())
    }

    @Test
    fun `mic feedback only appears on the on-screen pad and a Direct pad with a lamp`() {
        val sat = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val mic = CapabilitySet(setOf(Feature.MIC))
        val row =
            row(
                slot = slot("1", bound = sat),
                assignment = SlotAssignment(slotNumber = 1, registered = true),
                motionCap = SlotCapabilities(mic, mic, mic, mic, mic, CapabilitySet.EMPTY),
            )
        val virtual = row.copy(slot = slot(VIRTUAL_SLOT_ID, "On-screen", SlotInputType.VIRTUAL, sat))
        val direct = row.copy(pathCard = usbDirectPath().copy(direct = PathCapabilities(true, true, micMuteLed = true)))
        val standard = requireNotNull(bindingCardUiFrom(context, row, micPermissionGranted = true))
        assertTrue(standard.fromDestination.glyphs.isEmpty())
        listOf(virtual, direct).forEach { source ->
            val card = requireNotNull(bindingCardUiFrom(context, source, micPermissionGranted = true))
            assertTrue(card.fromDestination.description.contains("res:${R.string.feature_mic_mute_led}"))
            val denied = requireNotNull(bindingCardUiFrom(context, source))
            assertTrue(denied.fromDestination.glyphs.isEmpty())
        }
    }

    @Test
    fun `missing measurements do not repeat the live status or invent a measured rate`() {
        val pc = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val pending = row(slot = slot("1", bound = pc), assignment = SlotAssignment(slotNumber = 1, registered = true))
        val ui = requireNotNull(bindingCardUiFrom(context, pending))
        assertEquals("res:${R.string.dish_streaming}", ui.status.label)
        assertEquals("–", ui.rates.value)
    }

    @Test
    fun `direction overflow keeps every complete glyph or reserves room for the ellipsis`() {
        assertEquals(3, visibleBindingGlyphs(3, 60, 16, 6, 12))
        assertEquals(2, visibleBindingGlyphs(3, 59, 16, 6, 12))
        assertEquals(0, visibleBindingGlyphs(3, 9, 16, 6, 12))
        assertEquals(0, visibleBindingGlyphs(0, 36, 16, 6, 12))
    }

    @Test
    fun `mapBindingCard worst-first statuses cover Stale, Unstable, full PC, and apply error`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)

        val stale = requireNotNull(mapBindingCard(row(slot = slot("1", bound = sat.copy(live = LinkState.Stale)))))
        assertEquals(CardTextSpec.Text(R.string.dish_needs_pairing), stale.status.text)
        assertEquals(BindingFixTarget.PAIR_HOST, stale.status.fix?.target)

        val unstable = requireNotNull(mapBindingCard(row(slot = slot("1", bound = sat.copy(live = LinkState.Unstable)))))
        assertEquals(CardTextSpec.Text(R.string.dish_stopped_responding), unstable.status.text)
        assertEquals(BindingFixTarget.RECONNECT_HOST, unstable.status.fix?.target)

        val full = requireNotNull(mapBindingCard(row(slot("1", bound = sat), SlotAssignment(0, 16, false, APPLY_ERROR_SLOTS_FULL))))
        assertEquals(CardTextSpec.Text(R.string.dish_no_free_slot), full.status.text)
        assertEquals(CardTextSpec.Text(R.string.dish_pc_full_n_of_n, 16, 16), full.slotFact.text)
        assertEquals(R.string.dish_bind_elsewhere, full.primaryAction?.labelRes)
        assertEquals(CardButtonEmphasis.FILLED, full.primaryAction?.emphasis)

        val failed = requireNotNull(mapBindingCard(row(slot("1", bound = sat), SlotAssignment(0, 16, false, "driver_error"))))
        assertEquals(CardTextSpec.Text(R.string.dish_couldn_t_apply), failed.status.text)
        assertEquals(BindingPrimaryTarget.RETRY_BIND, failed.primaryAction?.target)
    }

    @Test
    fun `mapBindingCard feature statuses cover multi-problem, host update required, and mic off on PC`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val micAndMotion = CapabilitySet(setOf(Feature.MIC, Feature.MOTION))
        val multi =
            requireNotNull(
                mapBindingCard(
                    row(
                        slot = slot("1", bound = sat),
                        pathCard =
                            usbStandardPath(failure = DirectClaimFailure.PermissionDenied).copy(
                                standard = PathCapabilities(rumble = true, motion = false),
                                direct = PathCapabilities(rumble = true, motion = true),
                            ),
                        motionCap =
                            SlotCapabilities(
                                controller = micAndMotion,
                                transport = CapabilitySet(setOf(Feature.MIC)),
                                type = micAndMotion,
                                host = micAndMotion,
                                userEnabled = micAndMotion,
                                runtimeDown = CapabilitySet(setOf(Feature.MIC)),
                            ),
                    ),
                ),
            )
        assertEquals(CardTextSpec.Plural(R.plurals.dish_n_problems, quantity = 2), multi.status.text)
        assertEquals(BindingFixTarget.EDIT_BINDING, multi.status.fix?.target)

        val update =
            requireNotNull(mapBindingCard(row(slot = slot("1", bound = sat), hostCompat = DishProtocolCompat.SATELLITE_UPDATE_REQUIRED)))
        assertEquals(CardTextSpec.Text(R.string.dish_update_needed), update.status.text)

        val micSet = CapabilitySet(setOf(Feature.MIC))
        val noMicHost =
            HostFeatureSet(hasCatalog = true, mouseControl = true, keyboardControl = true, rumbleReturn = true, controllerMic = false)
        val micOff =
            requireNotNull(
                mapBindingCard(
                    row =
                        row(
                            slot = slot("1", bound = sat),
                            motionCap = SlotCapabilities(micSet, micSet, micSet, micSet, micSet, CapabilitySet.EMPTY),
                        ),
                    hostFeatures = noMicHost,
                ),
            )
        assertEquals(CardTextSpec.Text(R.string.dish_microphone_off_on_the_pc), micOff.status.text)
    }

    @Test
    fun `mapBindingCard maps virtual gamepad, lent touchpad, and Bluetooth Direct link or waiting states`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val bt = connection("bt-1", "Living Room TV", ConnectionKind.BLUETOOTH, LinkState.Connected, btProfile = "Xbox")

        val virt =
            requireNotNull(
                mapBindingCard(
                    row(
                        slot = slot(VIRTUAL_SLOT_ID, "On-screen controller", SlotInputType.VIRTUAL, bound = sat),
                        assignment = SlotAssignment(slotNumber = 1, maxSlots = 16, registered = true),
                    ),
                ),
            )
        assertEquals(R.drawable.ic_phone, virt.tileIconRes)
        assertEquals(BindingPrimaryTarget.OPEN_GAMEPAD, virt.primaryAction?.target)
        assertEquals(CardButtonEmphasis.TONAL, virt.primaryAction?.emphasis)

        val lentPad =
            requireNotNull(
                mapBindingCard(
                    row(
                        slot = slot("1", bound = sat),
                        assignment = SlotAssignment(slotNumber = 1, maxSlots = 16, registered = true),
                        pointer = PointerSlotUi(mode = "touchpad", touchpadOpenable = true, mouseOpenable = false),
                    ),
                ),
            )
        assertEquals(BindingPrimaryTarget.OPEN_TOUCHPAD, lentPad.primaryAction?.target)

        val btStreaming = requireNotNull(mapBindingCard(row(slot = slot("1", bound = bt))))
        assertEquals(CardTextSpec.Text(R.string.dish_one_pad_bluetooth), btStreaming.slotFact.text)
        assertEquals(BindingRatesDisplay.DirectLink, btStreaming.rates)

        val btWaiting = requireNotNull(mapBindingCard(row(slot = slot("1", bound = bt.copy(live = LinkState.Saved)))))
        assertEquals(CardTextSpec.Text(R.string.dish_waiting_to_connect), btWaiting.status.text)
        assertEquals(BindingRatesDisplay.Paused, btWaiting.rates)
    }

    @Test
    fun `binding context menu keeps 3-group hierarchy with Open, Fix or Primary, Edit binding, and Unbind`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val virtRow =
            row(
                slot = slot(VIRTUAL_SLOT_ID, "On-screen controller", SlotInputType.VIRTUAL, bound = sat),
                assignment = SlotAssignment(slotNumber = 1, maxSlots = 16, registered = true),
            )
        val items = resolveBindingCardMenuItems(context, virtRow)
        assertEquals(
            listOf(MENU_BINDING_OPEN, MENU_BINDING_PRIMARY, MENU_BINDING_EDIT, MENU_BINDING_UNBIND),
            items.map { it.id },
        )
        assertTrue(items.last().destructive)
    }

    // -------------------------------------------------------------------------
    // 2. Place 2 Controllers: Hardware-Only Controller Card Contract
    // -------------------------------------------------------------------------

    @Test
    fun `mapControllerCard stays hardware-only and excludes Bluetooth audio glyphs while keeping USB audio glyphs`() {
        val allHardware =
            CapabilitySet(
                setOf(
                    Feature.MOTION,
                    Feature.TOUCHPAD,
                    Feature.RUMBLE,
                    Feature.TRIGGER_EFFECTS,
                    Feature.LIGHTBAR,
                    Feature.MIC,
                    Feature.SPEAKER,
                ),
            )
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val btStreamingRow =
            row(
                slot = slot("1", "DualSense", bound = sat),
                pathCard = bluetoothPath(),
                motionCap = SlotCapabilities(allHardware, allHardware, allHardware, allHardware, allHardware, CapabilitySet.EMPTY),
                assignment = SlotAssignment(slotNumber = 1, maxSlots = 16, registered = true),
                pointer = PointerSlotUi(mode = "touchpad", touchpadOpenable = true, mouseOpenable = false),
            )
        val btCard = mapControllerCard(btStreamingRow)
        assertEquals(CardTextSpec.Text(R.string.dish_connected), btCard.status.text)
        assertFalse(btCard.supportedGlyphs.any { it.feature == Feature.MIC || it.feature == Feature.SPEAKER })
        assertEquals(5, btCard.supportedGlyphs.size)
        assertEquals(R.string.dish_streaming, btCard.bindingFact.prefixRes)
        assertEquals("Den PC", btCard.bindingFact.hostName)
        assertEquals(R.string.dish_open_binding, btCard.actionBar?.primaryLabelRes)
        assertEquals(ControllerPrimaryTarget.OPEN_BINDING, btCard.actionBar?.primaryTarget)

        val usbRow = btStreamingRow.copy(slot = slot("1", "DualSense", bound = null), pathCard = usbDirectPath())
        val usbCard = mapControllerCard(usbRow)
        assertEquals(7, usbCard.supportedGlyphs.size)
        assertTrue(usbCard.supportedGlyphs.any { it.feature == Feature.MIC })
        assertTrue(usbCard.supportedGlyphs.any { it.feature == Feature.SPEAKER })
        assertEquals(R.string.dish_not_bound, usbCard.bindingFact.prefixRes)
        assertEquals(R.string.dish_bind, usbCard.actionBar?.primaryLabelRes)
        assertEquals(CardButtonEmphasis.FILLED, usbCard.actionBar?.emphasis)
    }

    @Test
    fun `mapControllerCard falls back to Sticks and buttons, hides play buttons on virtual, and collapses when offline`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)

        val basicUi = controllerCardUiFrom(context, row(slot = slot("2", "Basic Pad", bound = null)))
        assertTrue(basicUi.capabilityGlyphs.isEmpty())
        assertEquals("res:${R.string.dish_sticks_buttons}", basicUi.supportsFallbackText)

        val boundVirtual = mapControllerCard(row(slot = slot(VIRTUAL_SLOT_ID, "On-screen", SlotInputType.VIRTUAL, bound = sat)))
        assertEquals(R.string.dish_open_binding, boundVirtual.actionBar?.primaryLabelRes)

        val offline = mapControllerCard(row(slot = slot("3", "Offline Pad", disconnecting = true)))
        assertNull(offline.actionBar)
        assertEquals(CardTextSpec.Text(R.string.dish_not_connected), offline.status.text)
    }

    // -------------------------------------------------------------------------
    // 3. Shared inventories on Home

    @Test
    fun `Home shows only unbound physical controllers and moves disconnecting controllers behind connected ones`() {
        val pc = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Saved)
        val rows =
            listOf(
                row(slot("absent", disconnecting = true)),
                row(slot("bound", bound = pc)),
                row(slot(VIRTUAL_SLOT_ID, inputType = SlotInputType.VIRTUAL)),
                row(slot("live")),
                row(slot("pending").copy(boundConnectionId = "delayed")),
                row(slot("second")),
            )
        val available = availableControllerRows(rows)
        assertEquals(listOf("live", "second", "absent"), available.map { it.slot.id })
        val cards = available.map { controllerCardUiFrom(context, it) }.toDishList()
        assertTrue(homeShowsHeaderAddBinding(HomeScreenUi(controllers = cards)))
        assertFalse(homeShowsHeaderAddBinding(HomeScreenUi()))
    }

    @Test
    fun `Home ranks only confirmed live slots and excludes full online or newly found PCs`() {
        val sat = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val saved = sat.copy(id = "saved", live = LinkState.Saved, boundSlotIds = listOf("stale"))
        val ready = sat.copy(id = "ready", live = LinkState.Ready)
        val waiting = sat.copy(id = "pending", boundSlotIds = listOf("3"), unregisteredSlotIds = setOf("3"))
        val one = sat.copy(id = "one", boundSlotIds = listOf("1"))
        val two = sat.copy(id = "two", boundSlotIds = listOf("2", "4"))
        val rows =
            listOf(
                SatelliteRow.Known(saved, maxSlots = 1),
                SatelliteRow.Known(ready),
                SatelliteRow.Known(sat.copy(live = LinkState.Found)),
                SatelliteRow.Known(one, otherSlots = 8),
                SatelliteRow.Known(waiting),
                SatelliteRow.Known(two),
                SatelliteRow.Known(one.copy(id = "full"), otherSlots = 1, maxSlots = 2),
            )
        val state = ConnectionsUiState.Empty.copy(satelliteRows = rows)
        val controllers =
            listOf(
                row(slot("1", bound = one), SlotAssignment(slotNumber = 1, registered = true)),
                row(slot("2", bound = two), SlotAssignment(slotNumber = 1, registered = true)),
                row(slot("3", bound = waiting)),
                row(slot("4", bound = two), SlotAssignment(slotNumber = 2, registered = true)),
            ).associateBy { it.slot.id }
        val cards = availableConnectionCards(context, state, controllers)
        assertEquals(listOf("two", "one", "ready", "pending", "saved"), cards.map { it.id })
        assertTrue(homeShowsHeaderAddBinding(HomeScreenUi(connections = cards)))
        assertEquals(6, partitionedPcCardsFrom(context, state).paired.size)
    }

    @Test
    fun `Home counts only live local Moonlight assignments and skips disconnecting or moved pads`() {
        val pc = connection("sat", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val moon = pc.copy(id = "moon", kind = ConnectionKind.MOONLIGHT, boundSlotIds = listOf("1", "2", "3"))
        val state =
            ConnectionsUiState.Empty.copy(
                satelliteRows = listOf(SatelliteRow.Known(pc)),
                moonlightRows = listOf(MoonlightRow.Known(moon, MoonlightTrustState.PAIRED, controllerCount = 3)),
            )
        val active = SlotAssignment(slotNumber = 1, registered = true)
        val rows =
            mapOf(
                "1" to row(slot("1", bound = moon)),
                "2" to row(slot("2", bound = moon, disconnecting = true), active),
                "3" to row(slot("3", bound = pc), active),
            )
        assertEquals(listOf("sat", "moon"), availableConnectionCards(context, state, rows).map { it.id })
        val playing = rows + ("1" to row(slot("1", bound = moon), active))
        assertEquals(listOf("moon", "sat"), availableConnectionCards(context, state, playing).map { it.id })
    }

    @Test
    fun `Home respects one pad Bluetooth capacity and Moonlight pairing`() {
        val bt = connection("bt", "Living Room TV", ConnectionKind.BLUETOOTH, LinkState.Connected)
        val moon = bt.copy(id = "moon", kind = ConnectionKind.MOONLIGHT)
        val state =
            ConnectionsUiState.Empty.copy(
                bluetoothSummaries =
                    listOf(
                        bt,
                        bt.copy(id = "full", boundSlotIds = listOf("1")),
                        bt.copy(id = "found", live = LinkState.Found),
                    ),
                moonlightRows =
                    listOf(
                        MoonlightRow.Known(moon, MoonlightTrustState.PAIRED, controllerCount = 0),
                        MoonlightRow.Known(moon.copy(id = "busy"), MoonlightTrustState.PAIRED, controllerCount = 4),
                    ),
            )
        val cards = availableConnectionCards(context, state, emptyMap())
        assertEquals(listOf("moon", "bt"), cards.map { it.id })
    }

    @Test
    fun `Settings removes PadArrange and PadTitleBar`() {
        val settingsSource = File(sourceRoot, "ui/screens/SettingsScreen.kt").readText()
        val settingsSectionsSource = File(sourceRoot, "ui/screens/SettingsSections.kt").readText()
        assertFalse(settingsSource.contains("PadArrange"))
        assertFalse(settingsSource.contains("padTitleBar"))
        assertFalse(settingsSectionsSource.contains("PadArrange"))
        assertFalse(settingsSectionsSource.contains("padTitleBar"))
        assertTrue(settingsSource.contains("SetGlobalLightBar"))
    }

    // -------------------------------------------------------------------------
    // 4. Per-Controller Hardware Stores (LightBar + PadSkin)
    // -------------------------------------------------------------------------

    @Test
    fun `LightBarEnabledStore combines with GlobalFeatureSettingsStore master and PadSkinPreferenceStore supports Auto plus 5 skins`() {
        val lightBar = LightBarEnabledStore(prefs = null)
        val global = GlobalFeatureSettingsStore(prefs = null)
        assertTrue(lightBar.isEnabled("pad-1"))
        assertTrue(global.state.value.effectiveLightBar(perController = lightBar.isEnabled("pad-1")))

        lightBar.setEnabled("pad-1", false)
        assertFalse(lightBar.isEnabled("pad-1"))
        assertTrue(lightBar.isEnabled("pad-2"))
        assertFalse(global.state.value.effectiveLightBar(perController = lightBar.isEnabled("pad-1")))
        assertTrue(global.state.value.effectiveLightBar(perController = lightBar.isEnabled("pad-2")))

        global.setLightBarMode(GlobalLightBarMode.OFF)
        assertFalse(global.state.value.effectiveLightBar(perController = lightBar.isEnabled("pad-2")))

        val skinStore = PadSkinPreferenceStore(prefs = null)
        assertNull(skinStore.preferredSkin)
        for (skin in GamepadSkin.entries) {
            skinStore.setPreferredSkin(skin)
            assertEquals(skin, skinStore.preferredSkin)
        }
        skinStore.setPreferredSkin(null)
        assertNull(skinStore.preferredSkin)
    }

    // -------------------------------------------------------------------------
    // 5. Place 3 Connections: PcDetail Bind, Edit Address, Live Telemetry Flags
    // -------------------------------------------------------------------------

    @Test
    fun `pcDetailUiFor sets Bind, Edit address, and Live telemetry capabilities accurately per host kind`() {
        val sat = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Connected, boundSlotIds = listOf("pad-1"))
        val moon = connection("ml-1", "Apollo Box", ConnectionKind.MOONLIGHT, LinkState.Connected)
        val btConnecting = connection("bt-1", "Living Room TV", ConnectionKind.BLUETOOTH, LinkState.Connecting)
        val discServer = DiscoveredServer(name = "New PC", ip = "192.168.1.99", udpPort = 9876)

        val state =
            ConnectionsUiState.Empty.copy(
                satelliteRows =
                    listOf(
                        SatelliteRow.Known(summary = sat, maxSlots = 16, boundPadNames = listOf("DualSense")),
                        SatelliteRow.Discovered(server = discServer),
                    ),
                moonlightRows =
                    listOf(
                        MoonlightRow.Known(summary = moon, trust = MoonlightTrustState.PAIRED, controllerCount = 0, maxSlots = 4),
                    ),
                bluetoothSummaries = listOf(btConnecting),
                rememberedBtIds = setOf("bt-1"),
                padNames = mapOf("pad-1" to "DualSense"),
            )

        val satDetail = requireNotNull(pcDetailUiFor(context, state, "sat-1"))
        assertTrue(satDetail.canBindController)
        assertTrue(satDetail.canEditAddress)
        assertTrue(satDetail.showLiveTelemetry)
        assertEquals(listOf("pad-1"), satDetail.boundControllers.map { it.slotId })

        val moonDetail = requireNotNull(pcDetailUiFor(context, state, "ml-1"))
        assertTrue(moonDetail.canBindController)
        assertTrue(moonDetail.canEditAddress)
        assertTrue(moonDetail.showLiveTelemetry)

        val btDetail = requireNotNull(pcDetailUiFor(context, state, "bt-1"))
        assertTrue(btDetail.canBindController)
        assertFalse(btDetail.canEditAddress)
        assertFalse(btDetail.showLiveTelemetry)
        assertEquals(R.string.dish_cancel, btDetail.disconnectLabelRes)

        val discId = satelliteConnectionIdFor(discServer)
        val discDetail = requireNotNull(pcDetailUiFor(context, state, discId))
        assertFalse(discDetail.canBindController)
        assertFalse(discDetail.canEditAddress)
        assertFalse(discDetail.showLiveTelemetry)
    }

    // -------------------------------------------------------------------------
    // 6. Deep Links: dish://binding/<id> & dish://bindings
    // -------------------------------------------------------------------------

    @Test
    fun `dish binding deep links parse safely, require hydration, open Edit Binding, and fall back calmly when missing`() {
        assertEquals(DishDeepLink.BindingDetail("pad-1"), parseDishDeepLinkParts("dish", "binding", listOf("pad-1")))
        assertEquals(DishDeepLink.BindingDetail("pad-1"), parseDishDeepLinkParts("dish", "bindings", listOf("pad-1")))
        assertEquals(DishDeepLink.Home, parseDishDeepLinkParts("dish", "bindings", emptyList()))
        assertNull(parseDishDeepLinkParts("dish", "binding", emptyList()))
        assertNull(parseDishDeepLinkParts("dish", "binding", listOf("..")))
        assertNull(parseDishDeepLinkParts("dish", "binding", listOf("pad-1", "extra")))

        val link = DishDeepLink.BindingDetail("pad-1")
        assertTrue(deepLinkNeedsHydration(link))
        assertFalse(isDeepLinkStateHydrated(link, MainUiState(), ConnectionsUiState.Empty))
        val hydratedMain = MainUiState(slots = listOf(slot("pad-1", "DualSense")))
        assertTrue(isDeepLinkStateHydrated(link, hydratedMain, ConnectionsUiState.Empty))

        val hooks = mockk<MainShellActivityHooks>(relaxed = true)
        val mainFlow = MutableStateFlow(hydratedMain)
        val bindingVm = mockk<ConfigureBindingsViewModel>(relaxed = true) { every { ui } returns MutableStateFlow(ConfigUiState()) }
        val controller =
            ShellCommandDispatcher(
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns mainFlow },
                        connections =
                            mockk<ConnectionsViewModel>(relaxed = true) {
                                every { ui } returns MutableStateFlow(ConnectionsUiState.Empty)
                            },
                        detail = mockk<ControllerDetailViewModel>(relaxed = true),
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = bindingVm,
                        btPairing = mockk(relaxed = true),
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
                        btRegistry = mockk(relaxed = true),
                        hub = mockk<ConnectionCoordinator>(relaxed = true),
                        notifications = mockk(relaxed = true),
                        nav = mockk(relaxed = true),
                    ),
                hooks = hooks,
                platform = FakeShellPlatformBridge(),
            )

        controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.BindingDetail("pad-1")))
        assertEquals("pad-1", controller.state.value.editingBindingSlotId)

        controller.handle(ShellIntent.CloseEditBinding)
        controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.BindingDetail("missing-pad")))
        assertEquals(DishPlace.HOME, controller.state.value.place)
        assertNull(controller.state.value.editingBindingSlotId)
        verify(exactly = 1) {
            hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.deep_link_binding_missing))
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun connection(
        id: String,
        label: String,
        kind: ConnectionKind,
        live: LinkState,
        types: Map<String, Int> = emptyMap(),
        boundSlotIds: List<String> = emptyList(),
        btProfile: String? = null,
    ): ConnectionSummary =
        ConnectionSummary(
            id = id,
            kind = kind,
            label = label,
            detail = "192.168.1.10",
            live = live,
            boundSlotIds = boundSlotIds,
            satelliteControllerTypes = types,
            btProfile = btProfile,
        )

    private fun slot(
        id: String,
        name: String = "DualSense",
        inputType: SlotInputType = SlotInputType.PHYSICAL,
        bound: ConnectionSummary? = null,
        disconnecting: Boolean = false,
    ): ControllerSlot =
        ControllerSlot(
            id = id,
            inputType = inputType,
            name = name,
            boundConnectionId = bound?.id,
            boundStatus = bound,
            isDisconnecting = disconnecting,
        )

    private fun row(
        slot: ControllerSlot,
        assignment: SlotAssignment? = null,
        pathCard: PathCard? = null,
        motionCap: SlotCapabilities = SlotCapabilities.NONE,
        pointer: PointerSlotUi? = null,
        inputRates: SlotInputRates? = null,
        hostCompat: DishProtocolCompat = DishProtocolCompat.CURRENT,
    ): ControllerRow =
        ControllerRow(
            slot = slot,
            connections = listOfNotNull(slot.boundStatus),
            motionCap = motionCap,
            pointer = pointer,
            pathCard = pathCard,
            inputRates = inputRates,
            screenPeakHz = 120,
            hostCompat = hostCompat,
            slotAssignment = assignment,
        )

    private fun bluetoothPath(): PathCard =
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
        )

    private fun usbDirectPath(directPollHz: Int = 500): PathCard =
        PathCard(
            currentMode = InputPathMode.Direct,
            selected = PathChoice.Direct,
            transport = Transport.Usb,
            directAvailable = true,
            recognized = true,
            restoring = false,
            standard = PathCapabilities(true, true),
            direct = PathCapabilities(true, true),
            directPollHz = directPollHz,
            risk = PathRisk.None,
        )

    private fun usbStandardPath(failure: DirectClaimFailure? = null): PathCard =
        PathCard(
            currentMode = InputPathMode.Standard,
            selected = PathChoice.Standard,
            transport = Transport.Usb,
            directAvailable = true,
            recognized = true,
            restoring = false,
            standard = PathCapabilities(true, true),
            direct = PathCapabilities(true, true),
            directPollHz = 0,
            risk = PathRisk.None,
            failure = failure,
        )

    private fun stubContext(): Context {
        val res =
            mockk<Resources> {
                every { configuration } returns Configuration()
                every { getQuantityString(any(), any(), *anyVararg()) } answers {
                    "plural:${firstArg<Int>()}:${secondArg<Int>()}"
                }
            }
        val pm = mockk<PackageManager>(relaxed = true)
        return mockk {
            every { resources } returns res
            every { packageManager } returns pm
            every { getString(any()) } answers { "res:${firstArg<Int>()}" }
            every { getString(any(), *anyVararg()) } answers {
                val args = secondArg<Array<Any?>>().joinToString(":")
                "res:${firstArg<Int>()}:$args"
            }
        }
    }
}
