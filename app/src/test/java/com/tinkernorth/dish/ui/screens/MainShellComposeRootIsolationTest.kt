// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.SlotInputType
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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

    private fun buildController(
        bindingUi: MutableStateFlow<ConfigUiState> = MutableStateFlow(ConfigUiState()),
        mainUi: MutableStateFlow<MainUiState> = MutableStateFlow(MainUiState()),
        connectionsUi: MutableStateFlow<ConnectionsUiState> = MutableStateFlow(ConnectionsUiState.Empty),
        detailVm: ControllerDetailViewModel = mockk(relaxed = true),
        hooks: MainShellActivityHooks = mockk(relaxed = true),
        nav: DishNavigator = mockk(relaxed = true),
        localNetworkNeedsPermission: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): MainShellController {
        val deps =
            MainShellDeps(
                context = mockk<Context>(relaxed = true),
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns mainUi },
                        connections =
                            mockk<ConnectionsViewModel>(relaxed = true) {
                                every { ui } returns connectionsUi
                            },
                        detail = detailVm,
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = mockk<ConfigureBindingsViewModel>(relaxed = true) { every { ui } returns bindingUi },
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = mockk<SatelliteConnectionManager>(relaxed = true),
                moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
                btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true),
                hub = mockk<ConnectionCoordinator>(relaxed = true),
                notifications = mockk<DishNotifications>(relaxed = true),
                nav = nav,
                localNetworkNeedsPermission = localNetworkNeedsPermission,
            )
        return MainShellController(
            deps = deps,
            navViewModel = MainShellNavigationViewModel(SavedStateHandle()),
            hooks = hooks,
        )
    }

    @Test
    fun `active tab re-tap pops pushed detail or remap before emitting scrollToTopEvents`() =
        runTest(dispatcher) {
            val controller = buildController()
            val scrollEvents = mutableListOf<DishPlace>()
            val job = backgroundScope.launch { controller.scrollToTopEvents.collect(scrollEvents::add) }
            dispatcher.scheduler.runCurrent()

            // Already at root HOME -> re-tap emits scroll-to-top.
            controller.handle(ShellIntent.SelectPlace(DishPlace.HOME))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(DishPlace.HOME), scrollEvents)

            // Push controller detail, then re-tap CONTROLLERS -> pops detail without emitting scroll-to-top.
            controller.handle(ShellIntent.SelectController("pad-1"))
            dispatcher.scheduler.runCurrent()
            assertEquals(DishPlace.CONTROLLERS, controller.state.value.place)
            assertEquals("pad-1", controller.state.value.selectedSlotId)

            controller.handle(ShellIntent.SelectPlace(DishPlace.CONTROLLERS))
            dispatcher.scheduler.runCurrent()
            assertNull(controller.state.value.selectedSlotId)
            assertEquals(1, scrollEvents.size)

            // Second re-tap at CONTROLLERS root emits scroll-to-top.
            controller.handle(ShellIntent.SelectPlace(DishPlace.CONTROLLERS))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(DishPlace.HOME, DishPlace.CONTROLLERS), scrollEvents)

            // Push PC detail, re-tap CONNECTIONS pops detail; second re-tap scrolls to top.
            controller.handle(ShellIntent.SelectConnection("pc-1"))
            dispatcher.scheduler.runCurrent()
            assertEquals("pc-1", controller.state.value.selectedConnectionId)

            controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
            dispatcher.scheduler.runCurrent()
            assertNull(controller.state.value.selectedConnectionId)
            assertEquals(2, scrollEvents.size)

            controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(DishPlace.HOME, DishPlace.CONTROLLERS, DishPlace.CONNECTIONS), scrollEvents)
            job.cancel()
        }

    @Test
    fun `active tab re-tap triggers N-14 discard guard on dirty edit binding and pops immediately on hardware detail`() =
        runTest(dispatcher) {
            val dirtyState = mockk<ConfigUiState>(relaxed = true) { every { isDirty } returns true }
            val controller = buildController(MutableStateFlow(dirtyState))

            // Hardware Controller Detail (D-88) is 100% immediate-apply: never triggers N-14 leave guard.
            controller.handle(ShellIntent.SelectController("pad-1"))
            assertEquals("pad-1", controller.state.value.selectedSlotId)
            controller.handle(ShellIntent.SelectPlace(DishPlace.CONTROLLERS))
            assertNull(controller.state.value.selectedSlotId)
            assertNull(controller.state.value.pendingNavigation)

            // Edit Binding (D-88) strictly enforces N-14 dirty-draft guard on tab switch and active-tab re-tap.
            controller.handle(ShellIntent.OpenEditBinding("pad-1"))
            assertEquals("pad-1", controller.state.value.editingBindingSlotId)
            controller.handle(ShellIntent.SelectPlace(DishPlace.CONTROLLERS))
            assertEquals("pad-1", controller.state.value.editingBindingSlotId)
            assertEquals(ShellIntent.SelectPlace(DishPlace.CONTROLLERS), controller.state.value.pendingNavigation)
        }

    @Test
    fun `deep link unknown IDs calmly fall back to place root and post calm snackbar notice`() =
        runTest(dispatcher) {
            val hooks = mockk<MainShellActivityHooks>(relaxed = true)
            val controller = buildController(hooks = hooks)

            controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.ControllerDetail("missing-pad")))
            assertEquals(DishPlace.CONTROLLERS, controller.state.value.place)
            assertNull(controller.state.value.selectedSlotId)
            verify(exactly = 1) {
                hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.deep_link_controller_missing))
            }

            controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.PcDetail("missing-pc")))
            assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
            assertNull(controller.state.value.selectedConnectionId)
            verify(exactly = 1) {
                hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.deep_link_pc_missing))
            }
        }

    @Test
    fun `cold-launch deep links wait for hydrated connectionsUi before replaying pc and play mouse`() =
        runTest(dispatcher) {
            val mainFlow = MutableStateFlow(MainUiState())
            val connFlow = MutableStateFlow(ConnectionsUiState.Empty)
            val nav = mockk<DishNavigator>(relaxed = true)
            val controller = buildController(mainUi = mainFlow, connectionsUi = connFlow, nav = nav)
            val hydratedConn =
                ConnectionsUiState.Empty.copy(
                    padNames = mapOf(VIRTUAL_SLOT_ID to "On-screen controller"),
                    satelliteRows =
                        listOf(
                            SatelliteRow.Known(
                                summary =
                                    ConnectionSummary(
                                        id = "sat-1",
                                        kind = ConnectionKind.SATELLITE,
                                        label = "Desk",
                                        detail = "",
                                        live = LinkState.Connected,
                                        boundSlotIds = listOf("pad-1"),
                                    ),
                                mouseControlSupported = true,
                            ),
                        ),
                )

            controller.queuePendingDeepLink(DishDeepLink.PcDetail("sat-1"))
            val pcPending = controller.state.value.pendingDeepLink!!
            val pcJob = backgroundScope.launch { awaitAndReplayPendingDeepLink(pcPending, mainFlow, connFlow, controller) }
            dispatcher.scheduler.runCurrent()
            assertNull(controller.state.value.selectedConnectionId)

            connFlow.value = hydratedConn
            dispatcher.scheduler.runCurrent()
            assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
            assertEquals("sat-1", controller.state.value.selectedConnectionId)
            assertNull(controller.state.value.pendingDeepLink)
            pcJob.cancel()

            connFlow.value = ConnectionsUiState.Empty
            controller.queuePendingDeepLink(DishDeepLink.PlayMouse("sat-1"))
            val mousePending = controller.state.value.pendingDeepLink!!
            val mouseJob = backgroundScope.launch { awaitAndReplayPendingDeepLink(mousePending, mainFlow, connFlow, controller) }
            dispatcher.scheduler.runCurrent()
            verify(exactly = 0) { nav.toMouse(any(), any()) }

            connFlow.value = hydratedConn
            dispatcher.scheduler.runCurrent()
            verify(exactly = 1) { nav.toMouse(connectionId = "sat-1", slotId = "pad-1") }
            mouseJob.cancel()
        }

    @Test
    fun `cold-launch controller deep link waits for hydrated mainUi before selecting detail`() =
        runTest(dispatcher) {
            val mainFlow = MutableStateFlow(MainUiState())
            val connFlow = MutableStateFlow(ConnectionsUiState.Empty)
            val controller = buildController(mainUi = mainFlow, connectionsUi = connFlow)

            controller.queuePendingDeepLink(DishDeepLink.ControllerDetail("pad-1"))
            val ctrlPending = controller.state.value.pendingDeepLink!!
            val ctrlJob = backgroundScope.launch { awaitAndReplayPendingDeepLink(ctrlPending, mainFlow, connFlow, controller) }
            dispatcher.scheduler.runCurrent()
            assertNull(controller.state.value.selectedSlotId)

            mainFlow.value =
                MainUiState(
                    slots =
                        listOf(
                            ControllerSlot(id = VIRTUAL_SLOT_ID, inputType = SlotInputType.VIRTUAL, name = "On-screen"),
                            ControllerSlot(id = "pad-1", inputType = SlotInputType.PHYSICAL, name = "DualSense"),
                        ),
                )
            dispatcher.scheduler.runCurrent()
            assertEquals(DishPlace.CONTROLLERS, controller.state.value.place)
            assertEquals("pad-1", controller.state.value.selectedSlotId)
            ctrlJob.cancel()
        }

    @Test
    fun `OpenDeepLink enforces N-14 dirty-draft guard uniformly and Scan respects unprimed local network permission`() =
        runTest(dispatcher) {
            val dirtyFlow = MutableStateFlow(mockk<ConfigUiState>(relaxed = true) { every { isDirty } returns true })
            val hooks = mockk<MainShellActivityHooks>(relaxed = true)
            val nav = mockk<DishNavigator>(relaxed = true)
            val needsLocalNet = MutableStateFlow(true)
            val controller =
                buildController(
                    bindingUi = dirtyFlow,
                    hooks = hooks,
                    nav = nav,
                    localNetworkNeedsPermission = needsLocalNet,
                )

            controller.handle(ShellIntent.OpenEditBinding("pad-1"))
            val guardedLinks =
                listOf(
                    DishDeepLink.BindingDetail("pad-2"),
                    DishDeepLink.PcDetail("sat-1"),
                    DishDeepLink.CustomConnection(host = "192.168.1.5"),
                    DishDeepLink.Diagnostics,
                    DishDeepLink.Setup,
                    DishDeepLink.Scan,
                    DishDeepLink.PlayGamepad("sat-1"),
                    DishDeepLink.PlayTouchpad("pad-1"),
                    DishDeepLink.PlayMouse("sat-1"),
                    DishDeepLink.Dim,
                )
            for (link in guardedLinks) {
                controller.handle(ShellIntent.OpenDeepLink(link))
                assertEquals(ShellIntent.OpenDeepLink(link), controller.state.value.pendingNavigation)
                assertEquals("pad-1", controller.state.value.editingBindingSlotId)
            }
            verify(exactly = 0) { nav.toDiagnostics() }
            verify(exactly = 0) { nav.toSetupInput() }
            verify(exactly = 0) { hooks.requestConnectionDiscovery(any()) }

            // Clean draft + unprimed Local Network permission -> Scan lands on Connections without firing OS dialog.
            dirtyFlow.value = ConfigUiState()
            controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.Scan))
            assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
            verify(exactly = 0) { hooks.requestConnectionDiscovery(any()) }

            // Once Local Network permission is primed -> Scan starts discovery.
            needsLocalNet.value = false
            controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.Scan))
            verify(exactly = 1) { hooks.requestConnectionDiscovery(promptPermissionOnly = false) }
        }

    @Test
    fun `context menu Unbind shows idle Undo toast vs streaming confirmation dialog per D-85_4`() =
        runTest(dispatcher) {
            val slot = ControllerSlot(id = "pad-1", inputType = SlotInputType.PHYSICAL, name = "DualSense", boundConnectionId = "pc-1")
            val undoToken = UnboundUndoToken(slotId = "pad-1", connectionId = "pc-1", emulatedType = 0)
            val detailVm = mockk<ControllerDetailViewModel>(relaxed = true)
            val hooks = mockk<MainShellActivityHooks>(relaxed = true)
            val idleDetail = mockk<ControllerDetailUi>(relaxed = true) { every { isStreaming } returns false }
            val streamingDetail =
                mockk<ControllerDetailUi>(relaxed = true) {
                    every { isStreaming } returns true
                    every { boundHostLabel } returns "Desk PC"
                }
            every { detailVm.unbindWithUndo("pad-1") } returns undoToken
            val controller =
                buildController(
                    mainUi = MutableStateFlow(MainUiState(slots = listOf(slot))),
                    detailVm = detailVm,
                    hooks = hooks,
                )

            every { detailVm.detailFor(any()) } returns idleDetail
            controller.handle(ShellIntent.ControllerContextMenu("pad-1", MENU_CTRL_UNBIND))
            assertNull(controller.state.value.pendingContextUnbind)
            verify(exactly = 1) { hooks.showUnbindUndoToast(undoToken) }

            every { detailVm.detailFor(any()) } returns streamingDetail
            controller.handle(ShellIntent.ControllerContextMenu("pad-1", MENU_CTRL_UNBIND))
            val pendingUnbind = controller.state.value.pendingContextUnbind
            assertEquals("Desk PC", pendingUnbind?.hostName)
            verify(exactly = 1) { hooks.showUnbindUndoToast(undoToken) }
        }

    @Test
    fun `pairing deadline and overlay updates isolate activePairing and overlayState from chromeState`() =
        runTest(dispatcher) {
            val controller = buildController()
            val chromeStates = mutableListOf<ShellNavigationState>()
            val pairings = mutableListOf<ActivePairingState?>()
            val overlays = mutableListOf<ShellOverlayState>()
            val cJob = backgroundScope.launch { controller.chromeState.collect(chromeStates::add) }
            val pJob = backgroundScope.launch { controller.activePairing.collect(pairings::add) }
            val oJob = backgroundScope.launch { controller.overlayState.collect(overlays::add) }
            dispatcher.scheduler.runCurrent()

            val chromeAfterInitial = chromeStates.size
            val server = DiscoveredServer(name = "Desk", ip = "10.0.0.4", machineId = "sat-1")
            controller.openPairing(server)
            dispatcher.scheduler.runCurrent()
            assertTrue((pairings.last()?.expiresAtElapsedMs ?: 0L) > 0L)
            assertEquals(chromeAfterInitial, chromeStates.size)

            controller.onPairingError("Wrong PIN", ConnectionError.PairingRefused("Wrong PIN"))
            dispatcher.scheduler.runCurrent()
            assertTrue("Path A PIN error must preserve Path B countdown", (pairings.last()?.expiresAtElapsedMs ?: 0L) > 0L)
            assertTrue("Path A PIN error must keep awaitingApproval", pairings.last()?.awaitingApproval == true)
            assertEquals(chromeAfterInitial, chromeStates.size)

            controller.onPairingError("Timed out", ConnectionError.ApprovalTimedOut)
            dispatcher.scheduler.runCurrent()
            assertNull(pairings.last()?.expiresAtElapsedMs)
            assertFalse(pairings.last()?.awaitingApproval == true)
            assertEquals(chromeAfterInitial, chromeStates.size)

            controller.handle(ShellIntent.OpenAddAddressSheet)
            dispatcher.scheduler.runCurrent()
            assertTrue(overlays.last().showAddAddressSheet)
            assertEquals(chromeAfterInitial, chromeStates.size)

            controller.handle(ShellIntent.SelectPlace(DishPlace.CONNECTIONS))
            dispatcher.scheduler.runCurrent()
            assertEquals(chromeAfterInitial + 1, chromeStates.size)

            controller.dismissPairingOnConnect()
            dispatcher.scheduler.runCurrent()
            assertNull(pairings.last())
            assertEquals(chromeAfterInitial + 1, chromeStates.size)
            cJob.cancel()
            pJob.cancel()
            oJob.cancel()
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
        assertTrue(rootSource.contains("ShellOverlaysLeaf("))
        assertTrue(rootSource.contains("ShellChromeAndContentLeaf("))
    }

    @Test
    fun `DishMainShell and MainShellPlaces enforce retained tabs, structural state, lazy menus, and leaf telemetry`() {
        val shellSource = File(sourceRoot, "ui/screens/DishMainShell.kt").readText()
        val listStatesSource = File(sourceRoot, "ui/screens/ShellListStates.kt").readText().replace("\r\n", "\n")
        assertTrue(listStatesSource.contains("@Stable\ninternal class ShellListStates"))
        assertTrue(shellSource.contains("remember(listStates) { listStates::forPlace }"))

        val placesSource = File(sourceRoot, "ui/screens/MainShellPlaces.kt").readText()
        assertTrue(placesSource.contains("DishRetainedTabHost("))

        val sessionLeaf = placesSource.substringAfter("fun SessionBarLeaf(").substringBefore("fun ShellPlaceRouter(")
        assertTrue(sessionLeaf.contains(".connections.collectAsStateWithLifecycle()"))
        assertTrue(sessionLeaf.contains("sources.viewModels.settings.canFloatTile"))
        assertFalse(sessionLeaf.contains("main.uiState"))
        assertFalse(sessionLeaf.contains("settings.ui"))

        val homeHost = placesSource.substringAfter("fun HomePlaceHost(").substringBefore("fun ControllersPlaceHost(")
        assertTrue(homeHost.contains("mainVm.structuralUiState.collectAsStateWithLifecycle()"))
        assertTrue(homeHost.contains("sources.blockerFeed.isNetworkBlocked.collectAsStateWithLifecycle()"))
        assertTrue(homeHost.contains("remember(context, rows, hostFeatures, micPermissionGranted)"))
        assertTrue(homeHost.contains("bindingCardUiFrom("))
        assertTrue(homeHost.contains("availableControllerRows("))
        assertTrue(homeHost.contains("availableConnectionCards("))
        assertTrue(homeHost.contains("BindingRateLeaf("))
        assertFalse(homeHost.contains("buildControllerMenuMap"))
        assertFalse(homeHost.contains("buildPcMenuMap"))

        val detailPane = placesSource.substringAfter("fun ControllersDetailPane(").substringBefore("fun ConnectionsPlaceHost(")
        assertTrue(detailPane.contains("collectSlotDetailStoreSnapshot("))
        assertTrue(detailPane.contains("DirectPollRateLeaf("))
        assertTrue(detailPane.contains("ControllerRateLeaf("))
        assertTrue(detailPane.contains("remember(detailRow, detailStores, vms.detail)"))

        val editBindingPlace = File(sourceRoot, "ui/screens/MainShellEditBindingPlace.kt").readText()
        assertTrue(editBindingPlace.contains("buildEditBindingUi("))
        assertTrue(editBindingPlace.contains("BindingRateLeaf("))
    }

    @Test
    fun `standalone activities isolate themeMode above DishTheme and remember detail mappers`() {
        val connCompose = File(sourceRoot, "ui/connections/ConnectionsActivityCompose.kt").readText()
        val connBeforeTheme =
            connCompose
                .substringAfter("fun ConnectionsActivityComposeBody(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(connBeforeTheme).count())
        assertTrue(connBeforeTheme.contains("themePreferenceStore.state.collectAsStateWithLifecycle()"))
        assertTrue(connCompose.contains("ConnectionsPairingSheetLeaf("))
        assertTrue(connCompose.contains("ConnectionsBluetoothSheetLeaf("))
        assertTrue(connCompose.contains("partitionedPcCardsFrom(context, state, selectedId, includeLiveTelemetry = false)"))
        assertTrue(connCompose.contains("val canPinShortcut = remember(context)"))
        assertTrue(connCompose.contains("remember(context, state, animatedConnectionId, canPinShortcut)"))
        assertTrue(connCompose.contains("activePairingExpiresAtElapsedMs"))
        assertTrue(connCompose.contains("PcLiveTelemetryCardLeaf("))
        assertFalse(connCompose.contains("buildPcMenuMap"))
        assertFalse(connCompose.contains("btScanner"))

        val bindingsActivity = File(sourceRoot, "ui/main/ConfigureBindingsActivity.kt").readText()
        val bindingsBeforeTheme =
            bindingsActivity
                .substringAfter("fun ConfigureBindingsComposeRoot(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(bindingsBeforeTheme).count())
        assertTrue(bindingsBeforeTheme.contains("themePreferenceStore.state.collectAsStateWithLifecycle()"))
        assertTrue(bindingsActivity.contains("ConfigureBindingsPairingLeaf("))
        assertTrue(bindingsActivity.contains("mainViewModel.structuralUiState.collectAsStateWithLifecycle()"))
        assertTrue(bindingsActivity.contains("collectSlotDetailStoreSnapshot("))
        assertTrue(bindingsActivity.contains("DirectPollRateLeaf("))
        assertTrue(bindingsActivity.contains("ControllerRateLeaf("))
        assertTrue(bindingsActivity.contains("BindingRateLeaf("))
        assertTrue(bindingsActivity.contains("activePairingExpiresAtElapsedMs"))
        assertTrue(bindingsActivity.contains("remember(detailRow, stores, host.detailViewModel)"))
        assertTrue(bindingsActivity.contains("buildEditBindingUi("))
        assertTrue(bindingsActivity.contains("EditBindingCallbacks("))
        assertTrue(bindingsActivity.contains("ControllerDetailCallbacks("))

        val settingsActivity = File(sourceRoot, "ui/settings/SettingsActivity.kt").readText()
        val settingsBeforeTheme =
            settingsActivity
                .substringAfter("fun SettingsActivityComposeBody(")
                .substringBefore("DishTheme(")
        assertEquals(1, Regex("""collectAsStateWithLifecycle""").findAll(settingsBeforeTheme).count())
        assertTrue(settingsBeforeTheme.contains("viewModel.themeMode.collectAsStateWithLifecycle()"))
        assertFalse(settingsBeforeTheme.contains("viewModel.ui"))
        assertTrue(settingsActivity.contains("LocalDishReduceMotion provides reduceMotion"))
        assertTrue(settingsActivity.contains("SettingsActivityContentLeaf("))
    }

    @Test
    fun `core GamepadProfile stays free of Compose imports while UI and store types carry stability annotations`() {
        val gamepadProfile = File(sourceRoot, "core/input/GamepadProfile.kt").readText()
        assertFalse(gamepadProfile.contains("androidx.compose."))

        val shellHost = File(sourceRoot, "ui/screens/MainShellHost.kt").readText().replace("\r\n", "\n")
        assertTrue(shellHost.contains("@Immutable\ninternal data class ActivePairingState"))
        assertTrue(shellHost.contains("@Immutable\ninternal data class ShellNavigationState"))
    }
}
