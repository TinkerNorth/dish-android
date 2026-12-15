// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class MainShellComposeRootIsolationTest {
    private val dispatcher = StandardTestDispatcher()
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val sourceRoot = File(mainDir, "java/com/tinkernorth/dish")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildController(): MainShellController {
        val deps =
            MainShellDeps(
                context = mockk<Context>(relaxed = true),
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections =
                            mockk<ConnectionsViewModel>(relaxed = true) {
                                every { ui } returns MutableStateFlow(ConnectionsUiState.Empty)
                            },
                        detail = mockk<ControllerDetailViewModel>(relaxed = true),
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = mockk<ConfigureBindingsViewModel>(relaxed = true),
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = mockk<SatelliteConnectionManager>(relaxed = true),
                moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
                btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true),
                hub = mockk<ConnectionCoordinator>(relaxed = true),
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
    fun `pairing countdown ticks emit only activePairing and zero chromeState updates`() =
        runTest(dispatcher) {
            val controller = buildController()
            val chromeStates = mutableListOf<ShellNavigationState>()
            val pairings = mutableListOf<ActivePairingState?>()
            val cJob = backgroundScope.launch { controller.chromeState.collect(chromeStates::add) }
            val pJob = backgroundScope.launch { controller.activePairing.collect(pairings::add) }
            dispatcher.scheduler.runCurrent()

            val chromeAfterInitial = chromeStates.size
            val server = DiscoveredServer(name = "Desk", ip = "10.0.0.4", machineId = "sat-1")
            controller.openPairing(server)
            dispatcher.scheduler.runCurrent()
            controller.tickPairingCountdown()
            dispatcher.scheduler.runCurrent()
            controller.tickPairingCountdown()
            dispatcher.scheduler.runCurrent()

            assertEquals(chromeAfterInitial, chromeStates.size)
            assertEquals(4, pairings.size)
            assertEquals(118, pairings.last()?.remainingSec)

            controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
            dispatcher.scheduler.runCurrent()

            assertEquals(chromeAfterInitial + 1, chromeStates.size)
            assertEquals(4, pairings.size)

            controller.dismissPairingOnConnect()
            dispatcher.scheduler.runCurrent()
            assertNull(pairings.last())
            assertEquals(chromeAfterInitial + 1, chromeStates.size)
            cJob.cancel()
            pJob.cancel()
        }

    @Test
    fun `ShellListStates returns stable per-place LazyListState instances`() {
        val home = LazyListState()
        val controllers = LazyListState()
        val connections = LazyListState()
        val settings = LazyListState()
        val holder = ShellListStates(home, controllers, connections, settings)

        assertSame(home, holder.forPlace(DishPlace.HOME))
        assertSame(controllers, holder.forPlace(DishPlace.CONTROLLERS))
        assertSame(connections, holder.forPlace(DishPlace.CONNECTIONS))
        assertSame(settings, holder.forPlace(DishPlace.SETTINGS))
    }

    @Test
    fun `isSatelliteConnectedInUi matches only Connected SatelliteRow Known`() {
        val server = DiscoveredServer(name = "Desk", ip = "10.0.0.4", machineId = "sat-1")
        val id = satelliteConnectionIdFor(server)
        val saved =
            ConnectionsUiState.Empty.copy(
                satelliteRows =
                    listOf(
                        SatelliteRow.Known(
                            summary = ConnectionSummary(id, ConnectionKind.SATELLITE, "Desk", "", LinkState.Saved, emptyList()),
                        ),
                    ),
            )
        val connected =
            ConnectionsUiState.Empty.copy(
                satelliteRows =
                    listOf(
                        SatelliteRow.Known(
                            summary = ConnectionSummary(id, ConnectionKind.SATELLITE, "Desk", "", LinkState.Connected, emptyList()),
                        ),
                    ),
            )

        assertFalse(isSatelliteConnectedInUi(saved, id))
        assertTrue(isSatelliteConnectedInUi(connected, id))
    }

    @Test
    fun `MainShellComposeRoot collects only themeMode above DishTheme and isolates leaves`() {
        val rootSource = File(sourceRoot, "ui/screens/MainShellComposeRoot.kt").readText()
        val beforeTheme = rootSource.substringBefore("DishTheme(")
        val collectCallsBeforeTheme = Regex("""\.collectAsStateWithLifecycle\(""").findAll(beforeTheme).count()
        assertEquals(1, collectCallsBeforeTheme)
        assertTrue(beforeTheme.contains("vms.settings.themeMode.collectAsStateWithLifecycle()"))
        assertFalse(beforeTheme.contains("vms.settings.ui"))
        assertFalse(beforeTheme.contains("vms.btPairing.ui"))
        assertFalse(beforeTheme.contains("updateNotices.status"))
        assertFalse(rootSource.contains("ActivePairingWatcher"))
        assertTrue(rootSource.contains("BluetoothSheetLeaf("))
        assertTrue(rootSource.contains("PairingSheetLeaf("))
        assertTrue(rootSource.contains("ShellChromeAndContentLeaf("))
    }

    @Test
    fun `DishMainShell and MainShellPlaces enforce leaf collection, split remember blocks, and rate exclusion`() {
        val shellSource = File(sourceRoot, "ui/screens/DishMainShell.kt").readText()
        val listStatesSource = File(sourceRoot, "ui/screens/ShellListStates.kt").readText()
        assertTrue(listStatesSource.contains("@Stable\ninternal class ShellListStates"))
        assertTrue(shellSource.contains("remember(listStates) { listStates::forPlace }"))

        val placesSource = File(sourceRoot, "ui/screens/MainShellPlaces.kt").readText()
        val sessionLeaf = placesSource.substringAfter("fun SessionBarLeaf(").substringBefore("fun ShellPlaceRouter(")
        assertTrue(sessionLeaf.contains(".connections.collectAsStateWithLifecycle()"))
        assertTrue(sessionLeaf.contains("sources.viewModels.settings.canFloatTile"))
        assertFalse(sessionLeaf.contains("main.uiState"))
        assertFalse(sessionLeaf.contains("settings.ui"))

        val homeHost = placesSource.substringAfter("fun HomePlaceHost(").substringBefore("fun ControllersPlaceHost(")
        assertTrue(homeHost.contains("remember(context, mainUi)"))
        assertTrue(homeHost.contains("remember(context, connUi)"))

        val detailPane = placesSource.substringAfter("fun ControllersDetailPane(").substringBefore("fun ConnectionsPlaceHost(")
        assertTrue(detailPane.contains("copy(inputRates = null, screenPeakHz = 0)"))
        assertTrue(detailPane.contains("remember(context, detailRow, detailStores"))
        assertTrue(detailPane.contains("buildUnifiedControllerDetailUi("))
    }

    @Test
    fun `standalone activities isolate themeMode above DishTheme and remember detail mappers`() {
        val connActivity = File(sourceRoot, "ui/connections/ConnectionsActivity.kt").readText()
        val connBeforeTheme =
            connActivity
                .substringAfter("fun ConnectionsActivityComposeBody(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(connBeforeTheme).count())
        assertTrue(connBeforeTheme.contains("themePreferenceStore.state.collectAsStateWithLifecycle()"))
        assertTrue(connActivity.contains("ConnectionsPairingSheetLeaf("))
        assertTrue(connActivity.contains("ConnectionsBluetoothSheetLeaf("))
        assertTrue(connActivity.contains("remember(context, state, selectedId) { partitionedPcCardsFrom(context, state, selectedId) }"))
        assertTrue(connActivity.contains("remember(context, state, animatedConnectionId)"))

        val bindingsActivity = File(sourceRoot, "ui/main/ConfigureBindingsActivity.kt").readText()
        val bindingsBeforeTheme =
            bindingsActivity
                .substringAfter("fun ConfigureBindingsComposeRoot(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(bindingsBeforeTheme).count())
        assertTrue(bindingsBeforeTheme.contains("themePreferenceStore.state.collectAsStateWithLifecycle()"))
        assertTrue(bindingsActivity.contains("ConfigureBindingsPairingLeaf("))
        assertTrue(bindingsActivity.contains("copy(inputRates = null, screenPeakHz = 0)"))
        assertTrue(bindingsActivity.contains("remember(context, detailRow, stores"))
        assertTrue(bindingsActivity.contains("UnifiedDetailCallbacks("))

        val settingsActivity = File(sourceRoot, "ui/settings/SettingsActivity.kt").readText()
        val settingsBeforeTheme =
            settingsActivity
                .substringAfter("fun SettingsActivityComposeBody(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(settingsBeforeTheme).count())
        assertTrue(settingsBeforeTheme.contains("viewModel.themeMode.collectAsStateWithLifecycle()"))
        assertFalse(settingsBeforeTheme.contains("viewModel.ui"))
        assertTrue(settingsActivity.contains("SettingsActivityContentLeaf("))
    }

    @Test
    fun `core GamepadProfile stays free of Compose imports while UI and store types carry stability annotations`() {
        val gamepadProfile = File(sourceRoot, "core/input/GamepadProfile.kt").readText()
        assertFalse(gamepadProfile.contains("androidx.compose."))

        val shellHost = File(sourceRoot, "ui/screens/MainShellHost.kt").readText()
        assertTrue(shellHost.contains("@Immutable\ninternal data class ActivePairingState"))
        assertTrue(shellHost.contains("@Immutable\ninternal data class ShellNavigationState"))
    }
}
