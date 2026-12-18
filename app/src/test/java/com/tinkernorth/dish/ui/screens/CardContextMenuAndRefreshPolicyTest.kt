// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_CELLULAR
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_NONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardContextMenuAndRefreshPolicyTest {
    @Test
    fun `Connections pull-to-refresh binds strictly to manualScanning and disables when discovery is blocked`() {
        val fgOnly = ConnectionsScreenUi(scanning = true, manualScanning = false)
        assertTrue(connectionsCanPullToRefresh(fgOnly))
        assertFalse(connectionsPullRefreshIndicatorActive(fgOnly))

        val manual = ConnectionsScreenUi(scanning = true, manualScanning = true)
        assertTrue(connectionsCanPullToRefresh(manual))
        assertTrue(connectionsPullRefreshIndicatorActive(manual))

        val needsPermission = ConnectionsScreenUi(manualScanning = true, localNetworkNeedsPermission = true)
        assertFalse(connectionsCanPullToRefresh(needsPermission))
        assertFalse(connectionsPullRefreshIndicatorActive(needsPermission))

        val offline =
            ConnectionsScreenUi(
                manualScanning = true,
                blockers = listOf(ConnectionBlockerUi(BLOCKER_NETWORK_NONE, "Offline", "No Wi-Fi", "Open")),
            )
        assertFalse(connectionsCanPullToRefresh(offline))
        assertFalse(connectionsPullRefreshIndicatorActive(offline))

        val cellular =
            ConnectionsScreenUi(
                manualScanning = true,
                blockers = listOf(ConnectionBlockerUi(BLOCKER_NETWORK_CELLULAR, "Cellular", "Switch to Wi-Fi", "Open")),
            )
        assertFalse(connectionsCanPullToRefresh(cellular))
    }

    @Test
    fun `Home pull-to-refresh binds strictly to manualScanningConnections and disables when local network is blocked`() {
        val fgOnly =
            HomeScreenUi(
                controllers = emptyList(),
                connections = emptyList(),
                showNoControllersEmpty = true,
                scanningConnections = true,
                manualScanningConnections = false,
            )
        assertTrue(homeCanPullToRefresh(fgOnly))
        assertFalse(homePullRefreshIndicatorActive(fgOnly))

        val manual = fgOnly.copy(manualScanningConnections = true)
        assertTrue(homePullRefreshIndicatorActive(manual))

        val blocked = manual.copy(localNetworkNeedsPermission = true)
        assertFalse(homeCanPullToRefresh(blocked))
        assertFalse(homePullRefreshIndicatorActive(blocked))

        val denied = manual.copy(localNetworkDenied = true)
        assertFalse(homeCanPullToRefresh(denied))
        assertFalse(homePullRefreshIndicatorActive(denied))
    }

    @Test
    fun `controller context menu follows D-49 3-group ownership across unbound, bound, streaming, and virtual pads`() {
        val unboundPhysical =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = false,
                    isStreaming = false,
                    supportsRemap = true,
                    primaryActionLabelRes = R.string.dish_configure_binding,
                    primaryOpensConfig = true,
                ),
            )
        assertEquals(listOf(MENU_CTRL_CONFIGURE, MENU_CTRL_CHECK_BUTTONS, MENU_CTRL_REMAP), unboundPhysical.map { it.id })
        assertTrue(unboundPhysical.none { it.destructive })

        val boundStreaming =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = true,
                    isStreaming = true,
                    supportsRemap = true,
                    primaryActionLabelRes = R.string.dish_open_touchpad,
                    primaryOpensConfig = false,
                ),
            )
        assertEquals(
            listOf(MENU_CTRL_CONFIGURE, MENU_CTRL_PRIMARY, MENU_CTRL_CHECK_BUTTONS, MENU_CTRL_REMAP, MENU_CTRL_UNBIND),
            boundStreaming.map { it.id },
        )
        assertEquals(listOf(0, 0, 1, 1, 2), boundStreaming.map { it.group })
        assertTrue(boundStreaming.last().destructive)

        val virtualPad =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = true,
                    isStreaming = false,
                    supportsRemap = false,
                    primaryActionLabelRes = R.string.dish_open_gamepad,
                    primaryOpensConfig = false,
                ),
            )
        assertFalse(virtualPad.any { it.id == MENU_CTRL_REMAP })
        assertTrue(virtualPad.any { it.id == MENU_CTRL_UNBIND })
    }

    @Test
    fun `PC context menu follows D-49 3-group ownership across discovered, connected Satellite, and Bluetooth hosts`() {
        val discovered =
            pcContextMenuSpecs(
                PcMenuInput(
                    isKnown = false,
                    canOpenMouse = false,
                    canDisconnect = false,
                    canForget = false,
                    primaryActionLabelRes = R.string.dish_pair,
                ),
            )
        assertEquals(listOf(MENU_PC_PRIMARY), discovered.map { it.id })

        val connectedSatellite =
            pcContextMenuSpecs(
                PcMenuInput(
                    isKnown = true,
                    canOpenMouse = true,
                    canDisconnect = true,
                    canForget = true,
                    primaryActionLabelRes = R.string.dish_open_mouse,
                ),
            )
        assertEquals(listOf(MENU_PC_OPEN_MOUSE, MENU_PC_DISCONNECT, MENU_PC_INSPECT, MENU_PC_FORGET), connectedSatellite.map { it.id })
        assertEquals(listOf(0, 0, 1, 2), connectedSatellite.map { it.group })
        assertTrue(connectedSatellite.last().destructive)

        val connectingBt =
            pcContextMenuSpecs(
                PcMenuInput(
                    isKnown = true,
                    canOpenMouse = false,
                    canDisconnect = true,
                    disconnectIsCancel = true,
                    canForget = false,
                    primaryActionLabelRes = null,
                ),
            )
        assertEquals(listOf(MENU_PC_DISCONNECT, MENU_PC_INSPECT), connectingBt.map { it.id })
        assertEquals(R.string.dish_cancel, connectingBt.first().labelRes)
    }
}
