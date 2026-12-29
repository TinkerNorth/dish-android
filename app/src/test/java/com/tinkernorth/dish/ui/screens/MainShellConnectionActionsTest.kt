// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.fakes.FakeSatellitePairingPort
import com.tinkernorth.dish.fakes.FakeShellPlatformBridge
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainShellConnectionActionsTest {
    private fun buildController(
        hubConnections: MutableStateFlow<List<ConnectionSummary>> = MutableStateFlow(emptyList()),
        hostFeatures: MutableStateFlow<Map<String, HostFeatureSet>> = MutableStateFlow(emptyMap()),
        connectionsUi: MutableStateFlow<ConnectionsUiState> = MutableStateFlow(ConnectionsUiState.Empty),
        bindingUi: MutableStateFlow<ConfigUiState> = MutableStateFlow(ConfigUiState()),
        nav: DishNavigator = mockk(relaxed = true),
    ): ShellCommandDispatcher {
        val mainVm =
            mockk<MainViewModel>(relaxed = true) {
                every { uiState } returns MutableStateFlow(MainUiState())
                every { currentHostFeatures() } answers { hostFeatures.value }
                every { rowFor(any()) } returns null
            }
        val connVm =
            mockk<ConnectionsViewModel>(relaxed = true) {
                every { ui } returns connectionsUi
            }
        val detailVm =
            mockk<ControllerDetailViewModel>(relaxed = true) {
                every { devices } returns MutableStateFlow(emptyMap())
                every { identityFor(any()) } answers { LogicalControllerIdentity(slotId = firstArg()) }
            }
        val bindingVm =
            mockk<ConfigureBindingsViewModel>(relaxed = true) {
                every { ui } returns bindingUi
            }
        val hub =
            mockk<ConnectionCoordinator>(relaxed = true) {
                every { connections } returns hubConnections
            }
        return ShellCommandDispatcher(
            viewModels =
                MainShellViewModels(
                    main = mainVm,
                    connections = connVm,
                    detail = detailVm,
                    settings = mockk<DishSettingsViewModel>(relaxed = true),
                    binding = bindingVm,
                    btPairing = mockk<BluetoothHostPairingViewModel>(relaxed = true),
                ),
            sessionVms =
                MainShellSessionViewModels(
                    nav = MainShellNavigationViewModel(SavedStateHandle()),
                    pairing = SatellitePairingViewModel(FakeSatellitePairingPort()),
                ),
            hostServices =
                ShellHostServices(
                    satellite = mockk<SatelliteConnectionManager>(relaxed = true),
                    moonlight = mockk<MoonlightConnectionManager>(relaxed = true),
                    btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true),
                    hub = hub,
                    notifications = mockk<DishNotifications>(relaxed = true),
                    nav = nav,
                ),
            hooks = mockk<MainShellActivityHooks>(relaxed = true),
            platform = FakeShellPlatformBridge(),
        )
    }

    @Test
    fun `OpenSessionMouse and PlayMouse deep link resolve live hub connections even when connectionsUi is Empty`() {
        val nav = mockk<DishNavigator>(relaxed = true)
        val boundSat =
            ConnectionSummary(
                id = "sat:1",
                kind = ConnectionKind.SATELLITE,
                label = "Desk",
                detail = "10.0.0.2",
                live = LinkState.Connected,
                boundSlotIds = listOf("pad-1"),
            )
        val sessionPointerSat =
            ConnectionSummary(
                id = "sat:2",
                kind = ConnectionKind.SATELLITE,
                label = "Living Room",
                detail = "10.0.0.3",
                live = LinkState.Connected,
                boundSlotIds = emptyList(),
            )
        val features =
            MutableStateFlow(
                mapOf(
                    "sat:2" to
                        HostFeatureSet(
                            hasCatalog = true,
                            mouseControl = true,
                            keyboardControl = false,
                            rumbleReturn = true,
                            protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                        ),
                ),
            )
        val controller =
            buildController(
                hubConnections = MutableStateFlow(listOf(boundSat, sessionPointerSat)),
                hostFeatures = features,
                connectionsUi = MutableStateFlow(ConnectionsUiState.Empty),
                nav = nav,
            )

        controller.handle(ShellIntent.OpenSessionMouse("sat:1"))
        verify(exactly = 1) { nav.toMouse(connectionId = "sat:1", slotId = "pad-1") }

        controller.handle(ShellIntent.OpenSessionMouse("sat:2"))
        verify(exactly = 1) { nav.toMouse(connectionId = "sat:2", slotId = MouseOverlayActivity.SLOT_SESSION_POINTER) }

        controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.PlayMouse(connectionId = null)))
        verify(exactly = 2) { nav.toMouse(connectionId = "sat:1", slotId = "pad-1") }
    }

    @Test
    fun `OpenSessionMouse and PlayMouse obey live hostFeatures and link state over stale connectionsUi`() {
        val nav = mockk<DishNavigator>(relaxed = true)
        val liveSat =
            ConnectionSummary(
                id = "sat:1",
                kind = ConnectionKind.SATELLITE,
                label = "Desk",
                detail = "10.0.0.2",
                live = LinkState.Connected,
                boundSlotIds = listOf("pad-1"),
            )
        val staleUi =
            ConnectionsUiState.Empty.copy(
                satelliteRows = listOf(SatelliteRow.Known(summary = liveSat, mouseControlSupported = true)),
            )
        val hubConnections = MutableStateFlow(listOf(liveSat))
        val hostFeatures =
            MutableStateFlow(
                mapOf(
                    "sat:1" to
                        HostFeatureSet(
                            hasCatalog = true,
                            mouseControl = false,
                            keyboardControl = false,
                            rumbleReturn = true,
                            protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                        ),
                ),
            )
        val controller =
            buildController(
                hubConnections = hubConnections,
                hostFeatures = hostFeatures,
                connectionsUi = MutableStateFlow(staleUi),
                nav = nav,
            )

        controller.handle(ShellIntent.OpenSessionMouse("sat:1"))
        controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.PlayMouse("sat:1")))
        verify(exactly = 0) { nav.toMouse(any(), any()) }

        // Enable mouse in hostFeatures, but mark the live connection disconnected while connectionsUi remains stale.
        hostFeatures.value = mapOf("sat:1" to hostFeatures.value.getValue("sat:1").copy(mouseControl = true))
        hubConnections.value = listOf(liveSat.copy(live = LinkState.Saved))

        controller.handle(ShellIntent.OpenSessionMouse("sat:1"))
        controller.handle(ShellIntent.OpenDeepLink(DishDeepLink.PlayMouse("sat:1")))
        verify(exactly = 0) { nav.toMouse(any(), any()) }
    }

    @Test
    fun `ControllerDetail OpenSettings switches immediately while dirty EditBinding ManageConnections triggers N-14 guard`() {
        val dirtyState = mockk<ConfigUiState>(relaxed = true) { every { isDirty } returns true }
        val bindingUi = MutableStateFlow(dirtyState)
        val controller = buildController(bindingUi = bindingUi)

        // Controller Detail (D-88) is 100% immediate-apply: switches directly to Settings & clears remap.
        controller.handle(ShellIntent.SelectController("pad-1"))
        controller.openButtonRemap("pad-1")
        assertEquals("pad-1", controller.state.value.showingRemapForSlotId)

        controller.handle(ShellIntent.Detail("pad-1", ControllerDetailIntent.OpenSettingsForwardedFeatures))
        assertEquals(DishPlace.SETTINGS, controller.state.value.place)
        assertNull(controller.state.value.showingRemapForSlotId)
        assertNull(controller.state.value.pendingNavigation)

        // Edit Binding (D-88) enforces N-14 dirty-draft guard when ManageConnections attempts to switch places.
        controller.handle(ShellIntent.OpenEditBinding("pad-1"))
        controller.handle(ShellIntent.EditBinding("pad-1", EditBindingIntent.ManageConnections))
        assertEquals(DishPlace.SETTINGS, controller.state.value.place)
        assertEquals("pad-1", controller.state.value.editingBindingSlotId)
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), controller.state.value.pendingNavigation)

        controller.handle(ShellIntent.ConfirmDiscardNavigation)
        assertEquals(DishPlace.CONNECTIONS, controller.state.value.place)
        assertNull(controller.state.value.editingBindingSlotId)
        assertNull(controller.state.value.pendingNavigation)
    }
}
