// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.NetworkState
import com.tinkernorth.dish.ui.kit.DishTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsBlockersTest {
    private val btOk = BluetoothPermissionState(required = true, connectGranted = true, scanGranted = true)
    private val btMissingConnect = BluetoothPermissionState(required = true, connectGranted = false, scanGranted = true)
    private val remembered =
        RememberedBt(
            id = "bt:aa",
            name = "Living PC",
            mac = "AA:BB:CC:DD:EE:FF",
            profileName = GamepadProfile.XBOX.name,
        )

    @Test
    fun `wifi on with healthy bluetooth and permissions produces no blockers`() {
        val blockers =
            buildConnectionBlockers(
                network = NetworkState.WIFI,
                btAdapter = BluetoothAdapterState.ON,
                btPermission = btOk,
                btBannerDismissed = false,
                staleBt = emptyMap(),
                rememberedBt = listOf(remembered),
            )
        assertTrue(blockers.isEmpty())
    }

    @Test
    fun `no network, cellular, bt off, bt permission, and stale bt map to distinct blockers`() {
        val noNet =
            buildConnectionBlockers(
                network = NetworkState.NONE,
                btAdapter = BluetoothAdapterState.OFF,
                btPermission = btMissingConnect,
                btBannerDismissed = false,
                staleBt = mapOf("bt:aa" to BtStaleReason.BOND_REMOVED),
                rememberedBt = listOf(remembered),
            )
        assertEquals(
            listOf(BLOCKER_NETWORK_NONE, BLOCKER_BT_PERMISSION, BLOCKER_BT_ADAPTER_OFF, "bt-stale:bt:aa"),
            noNet.map(ConnectionBlockerDescriptor::id),
        )
        assertEquals(DishTone.ERROR, noNet[0].tone)
        assertEquals("Living PC", noNet[3].titleArg)

        val cellular =
            buildConnectionBlockers(
                network = NetworkState.CELLULAR,
                btAdapter = BluetoothAdapterState.UNSUPPORTED,
                btPermission = btMissingConnect,
                btBannerDismissed = true,
                staleBt = emptyMap(),
                rememberedBt = emptyList(),
            )
        assertEquals(listOf(BLOCKER_NETWORK_CELLULAR, BLOCKER_BT_ADAPTER_UNSUPPORTED), cellular.map(ConnectionBlockerDescriptor::id))
        assertEquals(DishTone.WARNING, cellular[0].tone)
        assertNull(cellular[1].actionLabelRes)
        assertEquals(R.string.notif_bt_unsupported_title, cellular[1].titleRes)
    }

    private fun buildConnectionBlockers(
        network: NetworkState,
        btAdapter: BluetoothAdapterState,
        btPermission: BluetoothPermissionState,
        btBannerDismissed: Boolean,
        staleBt: Map<String, BtStaleReason>,
        rememberedBt: List<RememberedBt>,
    ) = buildConnectionBlockerDescriptors(
        network = network,
        btAdapter = btAdapter,
        btPermission = btPermission,
        btBannerDismissed = btBannerDismissed,
        staleBt = staleBt,
        rememberedBt = rememberedBt,
    )
}
