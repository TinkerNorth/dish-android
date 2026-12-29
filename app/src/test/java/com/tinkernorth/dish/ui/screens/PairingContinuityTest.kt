// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionsComposer
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.nextDistinctPairingPin
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.SlotBindingStore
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
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PairingContinuityTest {
    private val discovered =
        DiscoveredServer(
            name = "Desk PC",
            ip = "192.168.1.42",
            udpPort = 9876,
            pairPort = 9443,
            httpPort = 9443,
            machineId = "desk-mid",
        )
    private val discoveredId = satelliteConnectionIdFor(discovered)

    private fun buildController(
        satellite: SatelliteConnectionManager = mockk(relaxed = true),
        connectionsUi: MutableStateFlow<ConnectionsUiState> = MutableStateFlow(ConnectionsUiState.Empty),
    ): MainShellController {
        val deps =
            MainShellDeps(
                context = mockk<Context>(relaxed = true),
                viewModels =
                    MainShellViewModels(
                        main = mockk<MainViewModel>(relaxed = true) { every { uiState } returns MutableStateFlow(MainUiState()) },
                        connections = mockk<ConnectionsViewModel>(relaxed = true) { every { ui } returns connectionsUi },
                        detail = mockk<ControllerDetailViewModel>(relaxed = true),
                        settings = mockk<DishSettingsViewModel>(relaxed = true),
                        binding = mockk<ConfigureBindingsViewModel>(relaxed = true),
                        btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                    ),
                satellite = satellite,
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
    fun `tapping Pair on a discovered PC opens pairing directly without redundant connect round-trip`() {
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val ui = ConnectionsUiState.Empty.copy(satelliteRows = listOf(SatelliteRow.Discovered(discovered)))
        val controller = buildController(satellite = satellite, connectionsUi = MutableStateFlow(ui))

        controller.handle(ShellIntent.ConnectionPrimary(discoveredId))

        val active = controller.state.value.activePairing
        assertEquals(discovered, active?.server)
        assertEquals(4, active?.clientPin?.length)
        assertTrue(active?.awaitingApproval == true)
        verify(exactly = 0) { satellite.connect(any(), any()) }
        verify(exactly = 1) { satellite.requestApproval(discovered, active!!.clientPin) }
    }

    private fun buildComposer(
        scope: TestScope,
        satConns: MutableStateFlow<Map<String, SatelliteConnection>>,
        keyProvider: () -> String?,
    ): ConnectionsComposer {
        val satellite =
            mockk<SatelliteConnectionManager>(relaxed = true) {
                every { connections } returns satConns
                every { discoveredServers } returns MutableStateFlow(listOf(discovered))
                every { staleSatelliteIds } returns MutableStateFlow(emptySet())
                every { closedByThePerson } returns MutableStateFlow(emptySet())
            }
        val bt =
            mockk<BluetoothGamepadRegistry>(relaxed = true) {
                every { states } returns MutableStateFlow(emptyMap())
                every { staleBtIds } returns MutableStateFlow(emptyMap())
                every { closedByThePerson } returns MutableStateFlow(emptySet())
            }
        val moonlight =
            mockk<MoonlightConnectionManager>(relaxed = true) {
                every { connections } returns MutableStateFlow(emptyMap())
                every { discovered } returns MutableStateFlow(emptyList())
                every { remembered } returns MutableStateFlow(emptyList())
            }
        val store =
            mockk<ConnectionStore>(relaxed = true) {
                every { rememberedSatellitesFlow } returns MutableStateFlow(emptyList())
                every { rememberedBtFlow } returns MutableStateFlow(emptyList())
                every { satelliteSharedKey(discoveredId) } answers { keyProvider() }
            }
        return ConnectionsComposer(
            context = mockk(relaxed = true),
            satellite = satellite,
            bt = bt,
            moonlight = moonlight,
            store = store,
            bindingStore = SlotBindingStore(),
            typeStore = ControllerTypeStore(),
            scope = scope,
        )
    }

    @Test
    fun `unpaired in-flight pairing connection stays out of Paired until a sharedKey exists or link goes Live`() =
        runTest {
            val scope = TestScope(StandardTestDispatcher(testScheduler))
            val satConns = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
            val connState = MutableStateFlow(SatelliteSessionState.Linking)
            val pairingConn =
                mockk<SatelliteConnection>(relaxed = true) {
                    every { id } returns discoveredId
                    every { state } returns connState
                    every { server } returns MutableStateFlow(discovered)
                    every { slots } returns MutableStateFlow(emptyMap())
                }
            var savedKey: String? = null
            val composer = buildComposer(scope, satConns) { savedKey }

            satConns.value = mapOf(discoveredId to pairingConn)
            scope.testScheduler.runCurrent()
            assertTrue(
                "unpaired Linking connection must NOT be promoted into Paired summaries",
                composer.state.value.none { it.id == discoveredId },
            )

            savedKey = "a".repeat(64)
            connState.value = SatelliteSessionState.Live
            scope.testScheduler.runCurrent()
            assertTrue(
                "paired Live connection must promote cleanly into Paired summaries",
                composer.state.value.any { it.id == discoveredId },
            )
        }

    @Test
    fun `wrong Path A PIN preserves Path B countdown and code while Path B terminal errors stop it`() {
        val active =
            ActivePairingState(
                server = discovered,
                clientPin = "4821",
                expiresAtElapsedMs = 999_000L,
                awaitingApproval = true,
                submittingPin = true,
            )

        val afterWrongPin = reducePairingError(active, "Wrong PIN", ConnectionError.PairingRefused("Wrong PIN"))
        assertEquals("4821", afterWrongPin.clientPin)
        assertTrue(afterWrongPin.awaitingApproval)
        assertEquals(999_000L, afterWrongPin.expiresAtElapsedMs)
        assertFalse(afterWrongPin.submittingPin)
        assertEquals(1, afterWrongPin.wrongPinCount)
        assertEquals("Wrong PIN", afterWrongPin.errorMessage)

        val afterTimeout = reducePairingError(afterWrongPin, "Timed out", ConnectionError.ApprovalTimedOut)
        assertFalse(afterTimeout.awaitingApproval)
        assertNull(afterTimeout.expiresAtElapsedMs)
        assertEquals("Timed out", afterTimeout.errorMessage)
    }

    @Test
    fun `Path B 403 pairingWindowClosed and 429 rateLimited stop countdown while keeping Path A usable`() {
        val awaiting =
            ActivePairingState(
                server = discovered,
                clientPin = "4821",
                expiresAtElapsedMs = 999_000L,
                awaitingApproval = true,
                submittingPin = false,
            )

        val closed = reducePairingError(awaiting, "Click Pair a device on the PC first", ConnectionError.PairingWindowClosed)
        assertFalse(closed.awaitingApproval)
        assertNull(closed.expiresAtElapsedMs)
        assertFalse(closed.submittingPin)
        assertEquals(0, closed.wrongPinCount)
        assertEquals("Click Pair a device on the PC first", closed.errorMessage)

        val limited = reducePairingError(awaiting, "Too many pairing attempts", ConnectionError.PairingRateLimited(30))
        assertFalse(limited.awaitingApproval)
        assertNull(limited.expiresAtElapsedMs)
        assertFalse(limited.submittingPin)
        assertEquals(0, limited.wrongPinCount)
        assertEquals("Too many pairing attempts", limited.errorMessage)
    }

    @Test
    fun `retryPairingApproval mints a fresh distinct 4-digit code`() {
        assertNotEquals("4242", nextDistinctPairingPin("4242") { "4242" })
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val controller = buildController(satellite = satellite)
        controller.openPairing(discovered)
        val firstPin =
            controller.state.value.activePairing!!
                .clientPin

        controller.retryPairingApproval()
        val secondPin =
            controller.state.value.activePairing!!
                .clientPin

        assertNotEquals("retry must mint a brand-new 4-digit PIN", firstPin, secondPin)
        assertEquals(4, secondPin.length)
        verify(exactly = 1) { satellite.requestApproval(discovered, secondPin) }
    }

    @Test
    fun `withActivePairingPin surfaces inline 4-digit code only for matching active PC detail`() {
        val baseDetail =
            PcDetailUi(
                id = discoveredId,
                name = "Desk PC",
                kindLabel = "Satellite",
                address = "192.168.1.42:9876",
                status = mockk(relaxed = true),
                sessionSummary = "",
                pointerSummary = "",
                ownSlots = 0,
                otherSlots = 0,
                maxSlots = 0,
                showSlotMeter = false,
                boundControllerNames = emptyList(),
            )
        val active = ActivePairingState(server = discovered, clientPin = "7391", awaitingApproval = true)
        assertEquals("7391", baseDetail.withActivePairingPin(active).activePairingPin)

        val other = ActivePairingState(server = discovered.copy(machineId = "other"), clientPin = "7391", awaitingApproval = true)
        assertNull(baseDetail.withActivePairingPin(other).activePairingPin)
        assertNull(baseDetail.withActivePairingPin(active.copy(awaitingApproval = false)).activePairingPin)
    }
}
