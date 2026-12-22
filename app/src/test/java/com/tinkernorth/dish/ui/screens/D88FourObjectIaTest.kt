// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.content.res.Resources
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.GlobalLightBarMode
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
import org.junit.Assert.assertNotNull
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
        assertNull(ui.primaryAction)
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
    // 3. Place 1 Home: Readiness Strips & Pure-Bindings Architecture Guard
    // -------------------------------------------------------------------------

    @Test
    fun `buildHomeReadinessStrips handles single PC, multi PC, Bluetooth connections, streaming suppression, and unbound pads`() {
        val satA = connection("sat-1", "Den PC", ConnectionKind.SATELLITE, LinkState.Ready)
        val satB = connection("sat-2", "Desk PC", ConnectionKind.SATELLITE, LinkState.Connected)
        val bt = connection("bt-1", "Living Room TV", ConnectionKind.BLUETOOTH, LinkState.Ready)
        val unboundPad = slot("pad-1", "DualSense", SlotInputType.PHYSICAL, bound = null)
        val secondUnboundPad = slot("pad-2", "Xbox Pad", SlotInputType.PHYSICAL, bound = null)
        val virtualSlot = slot(VIRTUAL_SLOT_ID, "On-screen", SlotInputType.VIRTUAL, bound = null)

        val single =
            buildHomeReadinessStrips(
                context = context,
                mainUi = MainUiState(slots = listOf(virtualSlot, unboundPad), connections = listOf(satA)),
                connections = listOf(satA),
            )
        assertEquals("res:${R.string.home_ready_single}:Den PC", single.first?.label)
        assertEquals("plural:${R.plurals.home_controllers_ready_to_bind}:1", single.second?.label)
        assertEquals("pad-1", single.third)

        val multiPc =
            buildHomeReadinessStrips(
                context = context,
                mainUi = MainUiState(slots = listOf(virtualSlot, unboundPad, secondUnboundPad), connections = listOf(satA, satB)),
                connections = listOf(satA, satB),
            )
        assertEquals("plural:${R.plurals.home_pcs_ready}:2", multiPc.first?.label)
        assertEquals("plural:${R.plurals.home_controllers_ready_to_bind}:2", multiPc.second?.label)
        assertNull(multiPc.third)

        val withBt =
            buildHomeReadinessStrips(
                context = context,
                mainUi = MainUiState(slots = listOf(virtualSlot), connections = listOf(satA, bt)),
                connections = listOf(satA, bt),
            )
        assertEquals("plural:${R.plurals.home_connections_ready}:2", withBt.first?.label)
        assertNull(withBt.second)

        val boundStreaming = slot("pad-3", "Pro Controller", SlotInputType.PHYSICAL, bound = satB)
        val streaming =
            buildHomeReadinessStrips(
                context = context,
                mainUi =
                    MainUiState(
                        slots = listOf(virtualSlot, boundStreaming, unboundPad),
                        connections = listOf(satA, satB),
                        slotAssignments = mapOf("pad-3" to SlotAssignment(1, 16, registered = true)),
                    ),
                connections = listOf(satA, satB),
            )
        assertNull(streaming.first)
        assertNotNull(streaming.second)
        assertEquals("pad-1", streaming.third)
    }

    @Test
    fun `Home screens are pure Bindings only and Settings removes PadArrange and PadTitleBar`() {
        val homeSource = File(sourceRoot, "ui/screens/HomeScreen.kt").readText()
        val homeSectionsSource = File(sourceRoot, "ui/screens/HomeScreenSections.kt").readText()
        assertFalse(homeSource.contains("DishControllerCard"))
        assertFalse(homeSource.contains("DishPcCard"))
        assertFalse(homeSectionsSource.contains("DishControllerCard"))
        assertFalse(homeSectionsSource.contains("DishPcCard"))
        assertTrue(homeSectionsSource.contains("DishBindingCard"))

        assertFalse(homeShowsHeaderAddBinding(HomeScreenUi()))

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
            MainShellController(
                deps =
                    MainShellDeps(
                        context = context,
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
                        satellite = mockk(relaxed = true),
                        moonlight = mockk(relaxed = true),
                        btRegistry = mockk(relaxed = true),
                        hub = mockk<ConnectionCoordinator>(relaxed = true),
                        notifications = mockk(relaxed = true),
                        nav = mockk(relaxed = true),
                    ),
                navViewModel = MainShellNavigationViewModel(SavedStateHandle()),
                hooks = hooks,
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
                every { getQuantityString(any(), any(), *anyVararg()) } answers {
                    "plural:${firstArg<Int>()}:${secondArg<Int>()}"
                }
            }
        return mockk {
            every { resources } returns res
            every { getString(any()) } answers { "res:${firstArg<Int>()}" }
            every { getString(any(), *anyVararg()) } answers {
                val args = secondArg<Array<Any?>>().joinToString(":")
                "res:${firstArg<Int>()}:$args"
            }
        }
    }
}
