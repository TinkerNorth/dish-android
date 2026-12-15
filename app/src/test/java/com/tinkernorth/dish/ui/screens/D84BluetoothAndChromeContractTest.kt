// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.ConnectionsComposer
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.mapBluetoothHostCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class D84BluetoothAndChromeContractTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private fun fakeContext(): Context =
        mockk<Context>(relaxed = true).also { ctx ->
            every { ctx.getString(any()) } answers { "str:${firstArg<Int>()}" }
            every { ctx.getString(any(), *anyVararg()) } returns "formatted"
        }

    private fun buildShellController(
        satellite: SatelliteConnectionManager = mockk(relaxed = true),
        btRegistry: BluetoothGamepadRegistry = mockk(relaxed = true),
        hub: ConnectionCoordinator = mockk(relaxed = true),
        connectionsUi: ConnectionsUiState = ConnectionsUiState.Empty,
    ): MainShellController {
        val deps =
            MainShellDeps(
                context = fakeContext(),
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections =
                            mockk<ConnectionsViewModel>(relaxed = true) {
                                every { ui } returns MutableStateFlow(connectionsUi)
                            },
                        detail = mockk<ControllerDetailViewModel>(relaxed = true),
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = mockk<ConfigureBindingsViewModel>(relaxed = true),
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = satellite,
                moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
                btRegistry = btRegistry,
                hub = hub,
                notifications = mockk<DishNotifications>(relaxed = true),
                nav = mockk<DishNavigator>(relaxed = true),
            )
        return MainShellController(
            deps = deps,
            navViewModel = MainShellNavigationViewModel(SavedStateHandle()),
            hooks = mockk<MainShellActivityHooks>(relaxed = true),
        )
    }

    @Test
    fun `MainShellController Cancel and Disconnect clean up Bluetooth registry and abort reverse pairing polls`() {
        val btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true)
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val btSummary =
            ConnectionSummary(
                id = "bt-pending-123",
                kind = ConnectionKind.BLUETOOTH,
                label = "Xbox",
                detail = "Waiting",
                live = LinkState.Connecting,
                boundSlotIds = emptyList(),
            )
        val controller =
            buildShellController(
                satellite = satellite,
                btRegistry = btRegistry,
                connectionsUi =
                    ConnectionsUiState(
                        satelliteRows = emptyList(),
                        moonlightRows = emptyList(),
                        bluetoothSummaries = listOf(btSummary),
                        rememberedBtIds = emptySet(),
                        scanning = false,
                        moonlightScanning = false,
                        lastScanAtMs = null,
                    ),
            )

        controller.handle(ShellIntent.ConnectionPrimary("bt-pending-123"))
        verify(exactly = 1) { btRegistry.stop("bt-pending-123") }

        controller.handle(ShellIntent.PcDetail("bt:AA:BB", PcDetailIntent.Disconnect))
        verify(exactly = 1) { btRegistry.disconnect("bt:AA:BB") }

        val server = DiscoveredServer(name = "Desk", ip = "192.168.1.5", machineId = "sat-1")
        controller.openPairing(server)
        controller.handle(ShellIntent.DismissPairingSheet)
        verify(exactly = 1) { satellite.cancelPairing(satelliteConnectionIdFor(server)) }
    }

    @Test
    fun `ConnectionCoordinator forgetConnection stops and clears stale Bluetooth registry entries`() {
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val bt = mockk<BluetoothGamepadRegistry>(relaxed = true)
        val moonlight = mockk<MoonlightConnectionManager>(relaxed = true)
        val store = mockk<ConnectionStore>(relaxed = true)
        val bindingStore = mockk<SlotBindingStore>(relaxed = true)
        val typeStore = mockk<ControllerTypeStore>(relaxed = true)
        val hostFacts = mockk<SatelliteHostFacts>(relaxed = true)
        val composer = mockk<ConnectionsComposer>(relaxed = true) { every { state } returns MutableStateFlow(emptyList()) }
        val coordinator =
            ConnectionCoordinator(
                satellite = satellite,
                bt = bt,
                moonlight = moonlight,
                store = store,
                bindingStore = bindingStore,
                typeStore = typeStore,
                hostFacts = hostFacts,
                composer = composer,
                gamepadRegistry = mockk<PhysicalGamepadRegistry>(relaxed = true),
            )

        coordinator.forgetConnection("bt:11:22:33:44:55:66")

        verify(exactly = 1) { bt.stop("bt:11:22:33:44:55:66") }
        verify(exactly = 1) { bt.clearStale("bt:11:22:33:44:55:66") }
        verify(exactly = 1) { store.forgetBt("bt:11:22:33:44:55:66") }
    }

    @Test
    fun `Bluetooth offline card shows Not connected and detail screen enables Cancel while Connecting`() {
        val offlineSummary =
            ConnectionSummary(
                id = "bt:AA:BB",
                kind = ConnectionKind.BLUETOOTH,
                label = "Living Room PC",
                detail = "Xbox · AA:BB",
                live = LinkState.Saved,
                boundSlotIds = emptyList(),
            )
        val offlineCard = mapBluetoothHostCard(BtRowUi(offlineSummary, connectingLabel = null, secondaryIsForget = true))
        assertEquals(R.string.dish_not_connected, offlineCard.session.text?.resId)

        val connectingSummary = offlineSummary.copy(live = LinkState.Connecting)
        val ctx = fakeContext()
        val connectingDetail =
            pcDetailUiFor(
                context = ctx,
                state =
                    ConnectionsUiState(
                        satelliteRows = emptyList(),
                        moonlightRows = emptyList(),
                        bluetoothSummaries = listOf(connectingSummary),
                        rememberedBtIds = setOf("bt:AA:BB"),
                        scanning = false,
                        moonlightScanning = false,
                        lastScanAtMs = null,
                    ),
                connectionId = "bt:AA:BB",
            )
        assertNotNull(connectingDetail)
        assertTrue(connectingDetail!!.canDisconnect)
        assertEquals(R.string.dish_cancel, connectingDetail.disconnectLabelRes)

        val connectedSummary = offlineSummary.copy(live = LinkState.Connected)
        val connectedDetail =
            pcDetailUiFor(
                context = ctx,
                state =
                    ConnectionsUiState(
                        satelliteRows = emptyList(),
                        moonlightRows = emptyList(),
                        bluetoothSummaries = listOf(connectedSummary),
                        rememberedBtIds = setOf("bt:AA:BB"),
                        scanning = false,
                        moonlightScanning = false,
                        lastScanAtMs = null,
                    ),
                connectionId = "bt:AA:BB",
            )
        assertTrue(connectedDetail!!.canDisconnect)
        assertEquals(R.string.dish_disconnect, connectedDetail.disconnectLabelRes)
    }

    @Test
    fun `Home zero-duplication policy hides Manage connections and See all when empty and shows when populated`() {
        val emptyUi = HomeScreenUi(controllers = emptyList(), connections = emptyList(), showNoControllersEmpty = true)
        assertFalse(homeShowsManageConnections(emptyUi))
        assertFalse(homeShowsSeeAllControllers(emptyUi))

        val populatedUi =
            HomeScreenUi(
                controllers = listOf(dummyControllerCard()),
                connections = listOf(dummyPcCard("sat:1", "PC")),
                showNoControllersEmpty = false,
            )
        assertTrue(homeShowsManageConnections(populatedUi))
        assertTrue(homeShowsSeeAllControllers(populatedUi))
    }

    @Test
    fun `DishTheme, tokens, and DishButtons enforce 10dp control shape with zero iconless OutlinedButton capsules`() {
        val themeSource = File(mainDir, "java/com/tinkernorth/dish/ui/theme/DishTheme.kt").readText()
        assertTrue(themeSource.contains("small = RoundedCornerShape(10.dp)"))
        assertTrue(themeSource.contains("val control = RoundedCornerShape(10.dp)"))

        val tokensXml = File(mainDir, "res/values/dish_tokens.xml").readText()
        assertTrue(tokensXml.contains("<dimen name=\"dish_radius_control\">10dp</dimen>"))

        val buttonsSource = File(mainDir, "java/com/tinkernorth/dish/ui/kit/DishButtons.kt").readText()
        assertTrue(buttonsSource.contains("fun DishPrimaryButton"))
        assertTrue(buttonsSource.contains("fun DishTonalButton"))
        assertTrue(buttonsSource.contains("fun DishSecondaryButton"))
        assertTrue(buttonsSource.contains("shape = DishShape.control"))
        assertTrue(buttonsSource.contains("containerColor = DishTheme.colors.surfaceDim"))

        val screenFiles = File(mainDir, "java/com/tinkernorth/dish/ui/screens").listFiles().orEmpty()
        for (file in screenFiles) {
            if (!file.name.endsWith(".kt")) continue
            val content = file.readText()
            assertFalse("${file.name} must not use raw capsule OutlinedButton", content.contains("OutlinedButton("))
        }
    }

    @Test
    fun `all 6 locales have full D-84 string parity without em dashes, exclamations, or misused ellipses`() {
        val locales = listOf("values", "values-es", "values-de", "values-fr", "values-pt-rBR", "values-bs")
        val progressKeys = setOf("bt_sheet_connecting_host", "bt_sheet_scanning_devices")
        val nonProgressKeys =
            setOf(
                "dish_found_on_network",
                "dish_pair_bluetooth",
                "dish_paired",
                "dish_scan_again",
                "bt_permission_denied_settings_body",
                "bt_sheet_allow_bluetooth",
                "bt_sheet_connect_dropped",
                "bt_sheet_connect_timed_out",
                "bt_sheet_device_unnamed",
                "bt_sheet_discoverable_active",
                "bt_sheet_discoverable_dropped",
                "bt_sheet_discoverable_hint",
                "bt_sheet_host_subtitle",
                "bt_sheet_make_discoverable",
                "bt_sheet_nearby_devices",
                "bt_sheet_paired_devices",
                "bt_sheet_pairing_failed",
                "bt_sheet_profile_ps_subtitle",
                "bt_sheet_profile_subtitle",
                "bt_sheet_profile_xbox_subtitle",
                "bt_sheet_turn_on",
                "connections_discovery_helper",
                "connections_discovery_helper_no_bt",
                "connections_no_connections_found_yet",
                "connections_no_new_connections_found",
                "setup_bth_error_stopped",
            )
        val stringPattern = Regex("""<string name="([^"]+)">(.*?)</string>""")
        for (locale in locales) {
            val found = linkedMapOf<String, String>()
            listOf("dish_strings.xml", "strings_dish10.xml").forEach { fileName ->
                val text = File(mainDir, "res/$locale/$fileName").readText()
                stringPattern.findAll(text).forEach { match ->
                    found[match.groupValues[1]] = match.groupValues[2]
                }
            }
            for (key in progressKeys + nonProgressKeys) {
                val value = checkNotNull(found[key]) { "Missing key $key in $locale" }
                assertFalse("Unexpected em dash in $locale/$key: $value", value.contains('—'))
                assertFalse("Unexpected exclamation mark in $locale/$key: $value", value.contains('!'))
                if (key in progressKeys) {
                    assertTrue("Progress copy $locale/$key should contain ellipsis: $value", value.contains('…'))
                } else {
                    assertFalse("Non-progress copy $locale/$key must not contain ellipsis: $value", value.contains('…'))
                }
            }
        }
    }

    @Test
    fun `connections activity does not wire legacy banner hosts alongside compose blocker cards`() {
        val connectionsActivity =
            File(mainDir, "java/com/tinkernorth/dish/ui/connections/ConnectionsActivity.kt").readText()
        assertFalse(connectionsActivity.contains("ConnectionsBannerHost"))
        assertFalse(connectionsActivity.contains("BtPermissionBannerHost"))
        assertFalse(File(mainDir, "java/com/tinkernorth/dish/ui/connections/ConnectionsBannersHost.kt").exists())
    }

    @Test
    fun `compose modal bottom sheets isolate scrollable bodies from sheet swipe nested scroll`() {
        val stepTwo =
            File(mainDir, "java/com/tinkernorth/dish/ui/screens/BluetoothHostStepTwoSections.kt").readText()
        assertTrue(stepTwo.contains("LazyColumn("))
        assertTrue(stepTwo.contains("dishIsolateSheetScroll("))

        for (sheetFile in listOf("BluetoothHostSheet.kt", "AddByAddressSheet.kt", "PairingSheet.kt")) {
            val source = File(mainDir, "java/com/tinkernorth/dish/ui/screens/$sheetFile").readText()
            assertTrue("$sheetFile must isolate vertical scroll overflow", source.contains("dishIsolateSheetScroll("))
        }
    }

    private fun dummyControllerCard(): DishControllerCardUi =
        DishControllerCardUi(
            id = "0",
            name = "Pad",
            transportLabel = "USB",
            glyphRes = R.drawable.ic_ctrl_xbox,
            status = DishStatusUi(mark = DishMarkKind.DOT, tone = DishTone.PRIMARY, label = "Ready", banded = false),
            sendsTo = DishFactRowUi(label = "Sends to", value = "PC", tone = DishTone.MUTED),
            emulateAs = DishFactRowUi(label = "Emulate as", value = "Xbox", tone = DishTone.MUTED),
        )

    private fun dummyPcCard(
        id: String,
        name: String,
    ): DishPcCardUi =
        DishPcCardUi(
            id = id,
            name = name,
            kindLabel = "Satellite",
            address = "192.168.1.5",
            glyphRes = R.drawable.ic_satellite,
            status = DishStatusUi(mark = DishMarkKind.DOT, tone = DishTone.PRIMARY, label = "Ready", banded = false),
            sessionFact = DishFactRowUi(label = "Session", value = "Ready", tone = DishTone.MUTED),
            pointerFact = DishFactRowUi(label = "Pointer", value = "Free", tone = DishTone.MUTED),
        )
}
