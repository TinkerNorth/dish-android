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
        assertTrue(connectionsScanActive(fgOnly))
        assertFalse(connectionsScanActive(ConnectionsScreenUi()))
        assertTrue(connectionsScanActive(ConnectionsScreenUi(manualScanning = true)))

        val manual = ConnectionsScreenUi(scanning = true, manualScanning = true)
        assertTrue(connectionsCanPullToRefresh(manual))
        assertTrue(connectionsPullRefreshIndicatorActive(manual))

        val needsPermission = ConnectionsScreenUi(manualScanning = true, localNetworkNeedsPermission = true)
        assertFalse(connectionsCanPullToRefresh(needsPermission))
        assertFalse(connectionsPullRefreshIndicatorActive(needsPermission))

        val deniedPermission = ConnectionsScreenUi(manualScanning = true, localNetworkDenied = true)
        assertFalse(connectionsCanPullToRefresh(deniedPermission))
        assertFalse(connectionsPullRefreshIndicatorActive(deniedPermission))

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

        for (blocked in listOf(needsPermission, deniedPermission, offline, cellular)) {
            val stale = blocked.copy(scanning = true, manualScanning = true)
            assertFalse(connectionsScanActive(stale))
            assertFalse(connectionsHeaderActionsFor(stale).scanningInProgress)
        }
    }

    @Test
    fun `Home pull-to-refresh binds strictly to manualScanningConnections and disables when local network or connectivity is blocked`() {
        val idle = HomeScreenUi(manualScanningConnections = false)
        assertTrue(homeCanPullToRefresh(idle))
        assertFalse(homePullRefreshIndicatorActive(idle))

        val manual = idle.copy(manualScanningConnections = true)
        assertTrue(homePullRefreshIndicatorActive(manual))

        val blocked = manual.copy(localNetworkNeedsPermission = true)
        assertFalse(homeCanPullToRefresh(blocked))
        assertFalse(homePullRefreshIndicatorActive(blocked))

        val denied = manual.copy(localNetworkDenied = true)
        assertFalse(homeCanPullToRefresh(denied))
        assertFalse(homePullRefreshIndicatorActive(denied))

        val offlineOrCellular = manual.copy(discoveryBlockedByNetwork = true)
        assertFalse(homeCanPullToRefresh(offlineOrCellular))
        assertFalse(homePullRefreshIndicatorActive(offlineOrCellular))
    }

    @Test
    fun `binding context menu enforces D-49 and D-88 3-group invariants across covering states`() {
        val streamingWithFixAndTouchpad =
            bindingContextMenuSpecs(
                BindingMenuInput(
                    fixActionLabelRes = R.string.dish_allow,
                    primaryActionLabelRes = R.string.dish_open_touchpad,
                    primaryOpensEditor = false,
                ),
            )
        assertEquals(
            listOf(MENU_BINDING_OPEN, MENU_BINDING_FIX, MENU_BINDING_PRIMARY, MENU_BINDING_EDIT, MENU_BINDING_UNBIND),
            streamingWithFixAndTouchpad.map { it.id },
        )
        assertEquals(listOf(0, 1, 1, 1, 2), streamingWithFixAndTouchpad.map { it.group })
        assertEquals(R.string.dish_open, streamingWithFixAndTouchpad.first().labelRes)
        assertTrue(streamingWithFixAndTouchpad.last().destructive)
        assertTrue(streamingWithFixAndTouchpad.size <= 5)

        val pcFull =
            bindingContextMenuSpecs(
                BindingMenuInput(
                    fixActionLabelRes = null,
                    primaryActionLabelRes = R.string.dish_bind_elsewhere,
                    primaryOpensEditor = true,
                ),
            )
        assertEquals(listOf(MENU_BINDING_OPEN, MENU_BINDING_PRIMARY, MENU_BINDING_UNBIND), pcFull.map { it.id })
        assertEquals(listOf(0, 1, 2), pcFull.map { it.group })

        val plainStreaming = bindingContextMenuSpecs(BindingMenuInput())
        assertEquals(listOf(MENU_BINDING_OPEN, MENU_BINDING_EDIT, MENU_BINDING_UNBIND), plainStreaming.map { it.id })
        assertEquals(listOf(0, 1, 2), plainStreaming.map { it.group })
    }

    @Test
    fun `controller context menu enforces D-49 and D-88 3-group invariants across covering states`() {
        val unboundWithFix =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = false,
                    fixActionLabelRes = R.string.dish_switch,
                    primaryActionLabelRes = R.string.dish_bind,
                    primaryOpensConfig = true,
                ),
            )
        assertEquals(listOf(MENU_CTRL_OPEN, MENU_CTRL_FIX, MENU_CTRL_PRIMARY), unboundWithFix.map { it.id })
        assertEquals(listOf(0, 1, 1), unboundWithFix.map { it.group })
        assertEquals(R.string.dish_open, unboundWithFix.first().labelRes)
        assertTrue(unboundWithFix.none { it.destructive })
        assertTrue(unboundWithFix.size <= 5)

        val boundWithFix =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = true,
                    fixActionLabelRes = R.string.dish_switch,
                    primaryActionLabelRes = R.string.dish_open_binding,
                    primaryOpensConfig = true,
                ),
            )
        assertEquals(
            listOf(MENU_CTRL_OPEN, MENU_CTRL_FIX, MENU_CTRL_PRIMARY, MENU_CTRL_UNBIND),
            boundWithFix.map { it.id },
        )
        assertEquals(listOf(0, 1, 1, 2), boundWithFix.map { it.group })
        assertEquals(1, boundWithFix.count { it.group == 0 })
        assertEquals(1, boundWithFix.count { it.group == 2 })
        assertTrue(boundWithFix.last().destructive)
        assertTrue(boundWithFix.size <= 5)

        val offlineRememberedBound =
            controllerContextMenuSpecs(
                ControllerMenuInput(
                    isBound = true,
                    fixActionLabelRes = null,
                    primaryActionLabelRes = null,
                    primaryOpensConfig = false,
                ),
            )
        assertEquals(listOf(MENU_CTRL_OPEN, MENU_CTRL_CONFIGURE, MENU_CTRL_UNBIND), offlineRememberedBound.map { it.id })
        assertEquals(listOf(0, 1, 2), offlineRememberedBound.map { it.group })
    }

    @Test
    fun `PC context menu enforces D-49 and D-85_4 3-group invariants with hidden-never-dimmed actions`() {
        val discovered =
            pcContextMenuSpecs(
                PcMenuInput(
                    canOpenMouse = false,
                    canDisconnect = false,
                    canForget = false,
                    primaryActionLabelRes = R.string.dish_pair,
                ),
            )
        assertEquals(listOf(MENU_PC_OPEN, MENU_PC_PRIMARY), discovered.map { it.id })
        assertEquals(listOf(0, 1), discovered.map { it.group })
        assertEquals(R.string.dish_open, discovered.first().labelRes)

        val connectedSatellite =
            pcContextMenuSpecs(
                PcMenuInput(
                    canOpenMouse = true,
                    canDisconnect = true,
                    canForget = true,
                    primaryActionLabelRes = null,
                ),
            )
        assertEquals(listOf(MENU_PC_OPEN, MENU_PC_OPEN_MOUSE, MENU_PC_DISCONNECT, MENU_PC_FORGET), connectedSatellite.map { it.id })
        assertEquals(listOf(0, 1, 1, 2), connectedSatellite.map { it.group })
        assertEquals(1, connectedSatellite.count { it.group == 0 })
        assertEquals(1, connectedSatellite.count { it.group == 2 })
        assertTrue(connectedSatellite.last().destructive)
        assertTrue(connectedSatellite.size <= 5)

        val offlineRemembered =
            pcContextMenuSpecs(
                PcMenuInput(
                    canOpenMouse = false,
                    canDisconnect = false,
                    canForget = true,
                    primaryActionLabelRes = null,
                ),
            )
        assertEquals(listOf(MENU_PC_OPEN, MENU_PC_FORGET), offlineRemembered.map { it.id })
        assertEquals(listOf(0, 2), offlineRemembered.map { it.group })

        val connectingBt =
            pcContextMenuSpecs(
                PcMenuInput(
                    canOpenMouse = false,
                    canDisconnect = true,
                    disconnectIsCancel = true,
                    canForget = false,
                    primaryActionLabelRes = null,
                ),
            )
        assertEquals(listOf(MENU_PC_OPEN, MENU_PC_DISCONNECT), connectingBt.map { it.id })
        assertEquals(listOf(0, 1), connectingBt.map { it.group })
        assertEquals(R.string.dish_cancel, connectingBt[1].labelRes)
    }
}
