// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class D83CtaAndLoaderContractTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private fun testContext(): Context =
        mockk<Context>(relaxed = true).also { ctx ->
            every { ctx.getString(any()) } answers { fakeString(firstArg()) }
            every { ctx.getString(any(), *anyVararg()) } returns "formatted"
        }

    private fun fakeString(resId: Int): String =
        when (resId) {
            R.string.dish_found -> "Found"
            R.string.dish_online -> "Online"
            R.string.dish_paired_not_connected -> "Paired, not connected"
            R.string.dish_offline -> "Offline"
            R.string.pc_status_found -> "Found"
            R.string.pc_status_ready -> "Ready"
            R.string.pc_status_online -> "Online"
            R.string.pc_status_offline -> "Offline"
            R.string.pc_action_pair -> "Pair"
            else -> "str:$resId"
        }

    @Test
    fun `HomeIntent enforces unambiguous D-83 three-way routing`() {
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), mapHomeIntent(HomeIntent.AddConnection))
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), mapHomeIntent(HomeIntent.ManageConnections))
        assertEquals(ShellIntent.OpenAddAddressSheet, mapHomeIntent(HomeIntent.CustomConnection))
        assertEquals(ShellIntent.RequestLocalNetworkPermission, mapHomeIntent(HomeIntent.GrantLocalNetworkPermission))
        assertEquals(ShellIntent.OpenAppSettings, mapHomeIntent(HomeIntent.OpenLocalNetworkSettings))
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONTROLLERS), mapHomeIntent(HomeIntent.SeeAllControllers))
    }

    @Test
    fun `HomeScreenUi and ConnectionsScreenUi represent scanning loaders and permission primer cleanly`() {
        val homeScanning =
            HomeScreenUi(
                controllers = emptyList(),
                connections = emptyList(),
                showNoControllersEmpty = true,
                scanningConnections = true,
                localNetworkNeedsPermission = false,
                localNetworkDenied = false,
            )
        assertTrue(homeScanning.scanningConnections)
        assertFalse(homeScanning.localNetworkNeedsPermission)
        assertFalse(homeScanning.localNetworkDenied)

        val homePrimer =
            HomeScreenUi(
                controllers = emptyList(),
                connections = emptyList(),
                showNoControllersEmpty = false,
                scanningConnections = false,
                localNetworkNeedsPermission = true,
                localNetworkDenied = true,
            )
        assertTrue(homePrimer.localNetworkNeedsPermission)
        assertTrue(homePrimer.localNetworkDenied)
        assertFalse(homePrimer.scanningConnections)

        val connectionsUi =
            ConnectionsScreenUi(
                pairedCards = emptyList(),
                foundCards = emptyList(),
                blockers = emptyList(),
                scanning = true,
                selectedConnectionId = null,
                manualScanning = false,
                localNetworkNeedsPermission = false,
                localNetworkDenied = false,
            )
        assertTrue(connectionsUi.scanning)
        assertFalse(connectionsUi.manualScanning)
        assertFalse(connectionsUi.hasAnyCards)
    }

    @Test
    fun `ConnectionsScreen keeps consistent header actions across states`() {
        val samplePaired = dummyPcCard("sat:1", "Paired PC")
        val sampleFound = dummyPcCard("sat:2", "Found PC")

        val emptyActions = connectionsHeaderActionsFor(ConnectionsScreenUi(scanning = true, supportsBluetoothHost = true))
        assertTrue(emptyActions.showCustomConnection)
        assertTrue(emptyActions.showPairBluetooth)
        assertTrue(emptyActions.showScanAgain)
        assertTrue(emptyActions.scanEnabled)

        val preApi28Ui = ConnectionsScreenUi(scanning = true, supportsBluetoothHost = false)
        assertFalse(connectionsHeaderActionsFor(preApi28Ui).showPairBluetooth)

        val primerUi = ConnectionsScreenUi(localNetworkNeedsPermission = true, localNetworkDenied = true)
        assertTrue(connectionsHeaderActionsFor(primerUi).showCustomConnection)

        val pairedAndSearching =
            ConnectionsScreenUi(pairedCards = listOf(samplePaired), foundCards = listOf(sampleFound), scanning = true)
        assertTrue(connectionsHeaderActionsFor(pairedAndSearching).showScanAgain)
    }

    @Test
    fun `ConnectionsScreen orders paired and found sections across idle, active, and blocked states`() {
        val samplePaired = dummyPcCard("sat:1", "Paired PC")
        val sampleFound = dummyPcCard("sat:2", "Found PC")

        assertEquals(
            listOf(ConnectionsBodySectionKind.EMPTY),
            connectionsBodySectionOrder(ConnectionsScreenUi(scanning = true, supportsBluetoothHost = true)),
        )
        assertEquals(
            emptyList<ConnectionsBodySectionKind>(),
            connectionsBodySectionOrder(ConnectionsScreenUi(localNetworkNeedsPermission = true, localNetworkDenied = true)),
        )
        assertEquals(
            listOf(
                ConnectionsBodySectionKind.PAIRED_HEADER,
                ConnectionsBodySectionKind.PAIRED_CARDS,
                ConnectionsBodySectionKind.FOUND_HEADER,
                ConnectionsBodySectionKind.FOUND_CARDS,
            ),
            connectionsBodySectionOrder(
                ConnectionsScreenUi(pairedCards = listOf(samplePaired), foundCards = listOf(sampleFound), scanning = true),
            ),
        )
        assertEquals(
            listOf(
                ConnectionsBodySectionKind.PAIRED_HEADER,
                ConnectionsBodySectionKind.PAIRED_CARDS,
                ConnectionsBodySectionKind.FOUND_HEADER,
            ),
            connectionsBodySectionOrder(
                ConnectionsScreenUi(pairedCards = listOf(samplePaired), foundCards = emptyList(), scanning = false),
            ),
        )
        val pairedWithNetworkBlocker =
            ConnectionsScreenUi(
                pairedCards = listOf(samplePaired),
                foundCards = emptyList(),
                blockers = listOf(ConnectionBlockerUi(id = "network-none", title = "No network", body = "", actionLabel = "")),
                scanning = false,
            )
        assertEquals(
            listOf(ConnectionsBodySectionKind.PAIRED_HEADER, ConnectionsBodySectionKind.PAIRED_CARDS),
            connectionsBodySectionOrder(pairedWithNetworkBlocker),
        )
        val pairedWithLocalNetworkBlocker =
            ConnectionsScreenUi(
                pairedCards = listOf(samplePaired),
                foundCards = emptyList(),
                localNetworkNeedsPermission = true,
                scanning = true,
            )
        assertEquals(
            listOf(ConnectionsBodySectionKind.PAIRED_HEADER, ConnectionsBodySectionKind.PAIRED_CARDS),
            connectionsBodySectionOrder(pairedWithLocalNetworkBlocker),
        )
    }

    @Test
    fun `AddByAddressSheet stays open during probe, keeps typed address on error, and dismisses only on Done`() =
        runTest {
            val harness = FakeAddressSubmitHarness()

            // Syntax rejection skips probing and keeps sheet open.
            runAddByAddressSubmit(
                state = harness.current,
                onStateChange = harness::recordState,
                onSubmitSatellite = harness::submitSatellite,
                onSubmitMoonlight = harness::submitMoonlight,
                onDone = harness::markDone,
            )
            assertEquals(0, harness.probeCalled)
            assertEquals(0, harness.dismissed)
            assertNotNull(harness.current.hostErrorRes)

            // Probe error sets probing=true while running, then clears probing, keeps address, shows inline error, and does not dismiss.
            harness.resetForProbe("192.168.1.20", CustomConnectionSubmitResult.Error("Server unreachable"))
            runAddByAddressSubmit(
                state = harness.current,
                onStateChange = harness::recordState,
                onSubmitSatellite = harness::submitSatellite,
                onSubmitMoonlight = harness::submitMoonlight,
                onDone = harness::markDone,
            )
            assertTrue("Should emit probing=true before probe settles", harness.states.first().probing)
            assertFalse(harness.current.probing)
            assertEquals("192.168.1.20", harness.lastSubmittedHost)
            assertEquals("192.168.1.20", harness.current.hostPortText)
            assertEquals("Server unreachable", harness.current.probeErrorMessage)
            assertEquals(0, harness.dismissed)

            // Probe success clears error and dismisses cleanly while keeping the typed address intact.
            harness.satResult = CustomConnectionSubmitResult.Done
            runAddByAddressSubmit(
                state = harness.current,
                onStateChange = harness::recordState,
                onSubmitSatellite = harness::submitSatellite,
                onSubmitMoonlight = harness::submitMoonlight,
                onDone = harness::markDone,
            )
            assertEquals(1, harness.dismissed)
            assertEquals("192.168.1.20", harness.current.hostPortText)
            assertNull(harness.current.probeErrorMessage)
        }

    private class FakeAddressSubmitHarness {
        var satResult: CustomConnectionSubmitResult = CustomConnectionSubmitResult.Done
        val states = mutableListOf<AddByAddressFormState>()
        var current = AddByAddressFormState(kind = AddHostTargetKind.SATELLITE, hostPortText = "[not-ipv6]")
        var dismissed = 0
        var probeCalled = 0
        var lastSubmittedHost: String? = null

        fun resetForProbe(
            address: String,
            result: CustomConnectionSubmitResult,
        ) {
            current = AddByAddressFormState(kind = AddHostTargetKind.SATELLITE, hostPortText = address)
            states.clear()
            satResult = result
        }

        fun recordState(next: AddByAddressFormState) {
            current = next
            states += next
        }

        fun submitSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult {
            probeCalled++
            lastSubmittedHost = address.host
            return satResult
        }

        fun submitMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult {
            lastSubmittedHost = hostPort.host
            return CustomConnectionSubmitResult.Done
        }

        fun markDone() {
            dismissed++
        }
    }

    private fun dummyPcCard(
        id: String,
        name: String,
    ) = DishPcCardUi(
        id = id,
        name = name,
        kindLabel = "Satellite",
        glyphRes = R.drawable.ic_satellite,
        status = DishStatusUi(mark = DishMarkKind.DOT, tone = DishTone.PRIMARY, label = "Ready"),
        sessionFact = DishFactRowUi(label = "Session", value = "Ready"),
        pointerFact = DishFactRowUi(label = "Pointer", value = "Off"),
    )

    @Test
    fun `allPcCardsFrom sorts paired PCs above unpaired Found cards across Satellite, Moonlight, and Bluetooth`() {
        val ctx = testContext()
        val state = mixedConnectionRowsState()

        val cards = allPcCardsFrom(ctx, state)
        assertEquals(
            listOf("sat:paired", "ml:paired", "bt:aa", "satellite:mid:disc-sat", "ml:unpaired", "moonlight:10.0.0.5"),
            cards.map { it.id },
        )
        assertEquals("Found", cards[3].status.label)
        assertEquals("Pair", cards[3].primaryAction?.label)
        assertEquals("Found", cards[5].status.label)
        assertEquals("Pair", cards[5].primaryAction?.label)
        assertNotNull(pcDetailUiFor(ctx, state, "moonlight:10.0.0.5"))
    }

    private fun mixedConnectionRowsState(): ConnectionsUiState {
        val satPaired =
            SatelliteRow.Known(
                knownSummary("sat:paired", ConnectionKind.SATELLITE, "Sat Paired", "10.0.0.1:9876", LinkState.Connected),
            )
        val satDiscovered =
            SatelliteRow.Discovered(
                server = DiscoveredServer(name = "Sat Discovered", ip = "10.0.0.2", machineId = "disc-sat"),
            )
        val moonPaired =
            MoonlightRow.Known(
                summary = knownSummary("ml:paired", ConnectionKind.MOONLIGHT, "Moon Paired", "10.0.0.3", LinkState.Ready),
                trust = MoonlightTrustState.REMEMBERED,
                controllerCount = 0,
            )
        val moonUnpairedKnown =
            MoonlightRow.Known(
                summary = knownSummary("ml:unpaired", ConnectionKind.MOONLIGHT, "Moon Unpaired", "10.0.0.4", LinkState.Saved),
                trust = MoonlightTrustState.NOT_PAIRED,
                controllerCount = 0,
            )
        val moonDiscovered = MoonlightRow.Discovered(host = MoonlightHost(name = "Moon Discovered", address = "10.0.0.5"))
        val btPaired = knownSummary("bt:aa", ConnectionKind.BLUETOOTH, "BT Paired", "AA:BB", LinkState.Saved)
        return ConnectionsUiState(
            satelliteRows = listOf(satDiscovered, satPaired),
            bluetoothSummaries = listOf(btPaired),
            moonlightRows = listOf(moonUnpairedKnown, moonPaired, moonDiscovered),
            rememberedBtIds = setOf("bt:aa"),
            scanning = false,
            moonlightScanning = false,
            lastScanAtMs = null,
        )
    }

    private fun knownSummary(
        id: String,
        kind: ConnectionKind,
        label: String,
        detail: String,
        live: LinkState,
    ) = ConnectionSummary(
        id = id,
        kind = kind,
        label = label,
        detail = detail,
        live = live,
        boundSlotIds = emptyList(),
    )

    private class RecordingDetailCallbacks {
        var managedCount = 0
        var customCount = 0
        var lastTrace = ""

        fun ignoreSlot(slotId: String) {
            lastTrace = slotId
        }

        fun ignoreCheck(
            slotId: String,
            name: String,
        ) {
            lastTrace = "$slotId:$name"
        }

        fun noop() {
            lastTrace = "noop"
        }

        fun manage() {
            managedCount++
        }

        fun custom() {
            customCount++
        }
    }

    @Test
    fun `ControllerDetailIntent routes ManageConnections and CustomConnection to distinct callbacks`() {
        val recorder = RecordingDetailCallbacks()
        val detailVm = mockk<ControllerDetailViewModel>(relaxed = true)
        val bindingVm = mockk<ConfigureBindingsViewModel>(relaxed = true)
        val callbacks =
            UnifiedDetailCallbacks(
                onOpenButtonRemap = recorder::ignoreSlot,
                onCheckButtons = recorder::ignoreCheck,
                onOpenSettings = recorder::noop,
                onManageConnections = recorder::manage,
                onCustomConnection = recorder::custom,
                onRequestMicPermission = recorder::noop,
                onUnbindConfirmed = recorder::ignoreSlot,
            )

        dispatchUnifiedDetailIntent("0", "Pad", ControllerDetailIntent.ManageConnections, detailVm, bindingVm, callbacks)
        dispatchUnifiedDetailIntent("0", "Pad", ControllerDetailIntent.CustomConnection, detailVm, bindingVm, callbacks)
        dispatchUnifiedDetailIntent("0", "Pad", ControllerDetailIntent.CancelApply, detailVm, bindingVm, callbacks)

        assertEquals(1, recorder.managedCount)
        assertEquals(1, recorder.customCount)
        io.mockk.verify(exactly = 1) { bindingVm.cancelApply() }
    }

    @Test
    fun `D-83 UI sources use Manage connections, Custom connection, Add a connection, and DishLinearIndeterminateBar`() {
        val homeSections = File(mainDir, "java/com/tinkernorth/dish/ui/screens/HomeScreenSections.kt").readText()
        assertTrue(homeSections.contains("DishLinearIndeterminateBar"))
        assertTrue(homeSections.contains("R.string.connections_looking_for_network"))
        assertTrue(homeSections.contains("R.string.dish_add_a_connection"))
        assertTrue(homeSections.contains("R.string.dish_manage_connections"))
        assertTrue(homeSections.contains("R.string.dish_custom_connection"))
        assertTrue(homeSections.contains("R.string.local_network_primer_title"))
        assertTrue(homeSections.contains("R.string.local_network_open_settings"))

        val connectionsScreen = File(mainDir, "java/com/tinkernorth/dish/ui/screens/ConnectionsScreen.kt").readText()
        assertTrue(connectionsScreen.contains("DishLinearIndeterminateBar"))
        assertTrue(connectionsScreen.contains("R.string.connections_looking_for_network"))
        assertTrue(connectionsScreen.contains("R.string.connections_searching"))
        assertTrue(connectionsScreen.contains("R.string.dish_scan_again"))
        assertTrue(connectionsScreen.contains("R.string.dish_pair_bluetooth"))
        assertTrue(connectionsScreen.contains("R.string.dish_paired"))
        assertTrue(connectionsScreen.contains("R.string.dish_custom_connection"))
        assertTrue(connectionsScreen.contains("R.string.connections_get_satellite"))
        assertTrue(connectionsScreen.contains("R.string.connections_no_new_connections_found"))
        assertTrue(connectionsScreen.contains("R.string.local_network_open_settings"))
        assertFalse(
            "ConnectionsScreen empty state must never wrap in ConnectionsEmptyCard",
            connectionsScreen.contains("ConnectionsEmptyCard"),
        )
        assertFalse(
            "ConnectionsScreen empty state must never show Add a connection",
            connectionsScreen.contains("dish_add_a_connection"),
        )

        val customSheet = File(mainDir, "java/com/tinkernorth/dish/ui/screens/AddByAddressSheet.kt").readText()
        assertTrue(customSheet.contains("R.string.dish_custom_connection"))
        assertTrue(customSheet.contains("R.string.dish_connect"))
        assertTrue(customSheet.contains("R.string.dish_connecting"))

        val controllerBinding = File(mainDir, "java/com/tinkernorth/dish/ui/screens/UnifiedControllerBindingSections.kt").readText()
        assertTrue(controllerBinding.contains("R.string.dish_manage_connections"))
        assertTrue(controllerBinding.contains("R.string.dish_custom_connection"))
        assertFalse(controllerBinding.contains("binding_add_pc"))

        val configureActivity = File(mainDir, "java/com/tinkernorth/dish/ui/main/ConfigureBindingsActivity.kt").readText()
        assertTrue(configureActivity.contains("setConfigureBindingsActivityStarted(true)"))
        assertTrue(configureActivity.contains("setConfigureBindingsActivityStarted(false)"))

        val setupXml = File(mainDir, "res/layout/activity_setup_connection.xml").readText()
        assertTrue(setupXml.contains("@+id/btnCustomConnection"))
        assertTrue(setupXml.contains("@string/dish_custom_connection"))
        assertTrue(setupXml.contains("@+id/composeSetupSheet"))
        assertTrue(
            setupXml.contains("@string/setup_conn_scanning_eyebrow") ||
                setupXml.contains("@string/connections_found_on_network"),
        )

        val setupActivity = File(mainDir, "java/com/tinkernorth/dish/ui/setup/SetupConnectionActivity.kt").readText()
        assertTrue(setupActivity.contains("binding.btnCustomConnection.visibility = View.VISIBLE"))
        assertTrue(setupActivity.contains("R.string.local_network_open_settings"))
        assertTrue(setupActivity.contains("R.string.dish_custom_connection"))
    }

    @Test
    fun `all 6 locales have full D-83 string parity with zero em dashes, zero exclamations, and ellipsis only on progress copy`() {
        val locales = listOf("values", "values-es", "values-de", "values-fr", "values-pt-rBR", "values-bs")
        val progressKeys = setOf("connections_looking_for_network", "connections_searching")
        val actionKeys =
            setOf(
                "dish_add_a_connection",
                "dish_manage_connections",
                "dish_custom_connection",
                "dish_scan_again",
                "action_continue",
                "connections_get_satellite",
                "connections_found_on_network",
                "local_network_primer_title",
                "local_network_primer_body",
                "local_network_open_settings",
                "local_network_denied_body",
                "setup_conn_scanning_eyebrow",
                "binding_destination_empty",
                "ml_dest_empty_body",
            )
        val allRequired = progressKeys + actionKeys

        val stringPattern = Regex("""<string name="([^"]+)">(.*?)</string>""")
        for (locale in locales) {
            val found = linkedMapOf<String, String>()
            listOf("dish_strings.xml", "strings_dish10.xml", "strings_setup.xml", "strings.xml").forEach { fileName ->
                val text = File(mainDir, "res/$locale/$fileName").readText()
                stringPattern.findAll(text).forEach { match ->
                    found[match.groupValues[1]] = match.groupValues[2]
                }
            }
            for (key in allRequired) {
                val value = found[key]
                assertNotNull("Missing key $key in $locale", value)
                assertFalse("Unexpected em dash in $locale/$key: $value", value!!.contains('—'))
                assertFalse("Unexpected exclamation mark in $locale/$key: $value", value.contains('!'))
                if (key in progressKeys) {
                    assertTrue("Progress copy $locale/$key should end with ellipsis: $value", value.contains('…'))
                } else {
                    assertFalse("Non-progress copy $locale/$key must not contain ellipsis: $value", value.contains('…'))
                }
            }
            assertEquals(found["connections_found_on_network"], found["setup_conn_scanning_eyebrow"])
        }
    }
}
