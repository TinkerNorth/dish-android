// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothPermissionBannerVariant
import com.tinkernorth.dish.source.system.NetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionsCopyTest {
    @Test
    fun `a radio that is on needs no adapter banner`() {
        assertNull(btAdapterBannerFor(BluetoothAdapterState.ON))
    }

    @Test
    fun `a phone without a radio gets the unsupported banner and a radio that is off the off banner`() {
        assertEquals(BtAdapterBanner.UNSUPPORTED, btAdapterBannerFor(BluetoothAdapterState.UNSUPPORTED))
        assertEquals(BtAdapterBanner.OFF, btAdapterBannerFor(BluetoothAdapterState.OFF))
    }

    @Test
    fun `wifi needs no network banner`() {
        assertNull(networkBannerFor(NetworkState.WIFI))
    }

    @Test
    fun `no network and cellular only each get their own banner`() {
        assertEquals(NetworkBanner.NO_NETWORK, networkBannerFor(NetworkState.NONE))
        assertEquals(NetworkBanner.CELLULAR_ONLY, networkBannerFor(NetworkState.CELLULAR))
    }

    @Test
    fun `a missing key asks to re-pair while a removed bond says the host was unpaired`() {
        assertEquals(
            StaleBtCopy(R.string.notif_bt_key_missing_title, R.string.notif_bt_key_missing_body),
            staleBtCopy(BtStaleReason.KEY_MISSING),
        )
        assertEquals(
            StaleBtCopy(R.string.notif_bt_bond_removed_title, R.string.notif_bt_bond_removed_body),
            staleBtCopy(BtStaleReason.BOND_REMOVED),
        )
    }

    @Test
    fun `the connect permission banner warns while the scan permission banner only informs`() {
        val connect = btPermissionBannerCopy(BluetoothPermissionBannerVariant.CONNECT)
        assertEquals(DishNotification.Severity.WARN, connect.severity)
        assertEquals(R.string.notif_bt_permission_title, connect.titleRes)
        assertEquals(R.string.notif_bt_permission_body, connect.bodyRes)
        val scan = btPermissionBannerCopy(BluetoothPermissionBannerVariant.SCAN)
        assertEquals(DishNotification.Severity.INFO, scan.severity)
        assertEquals(R.string.notif_bt_scan_permission_title, scan.titleRes)
        assertEquals(R.string.notif_bt_scan_permission_body, scan.bodyRes)
    }

    @Test
    fun `no deadline means no seconds left`() {
        assertEquals(0, secondsLeft(untilMs = null, nowMs = NOW_MS))
    }

    @Test
    fun `a deadline a whole second or more past clamps to zero`() {
        assertEquals(0, secondsLeft(untilMs = NOW_MS - ONE_SECOND_MS, nowMs = NOW_MS))
    }

    @Test
    fun `a deadline reached this instant has no seconds left`() {
        assertEquals(0, secondsLeft(untilMs = NOW_MS, nowMs = NOW_MS))
    }

    @Test
    fun `a deadline ahead counts whole seconds down`() {
        assertEquals(2, secondsLeft(untilMs = NOW_MS + 2999L, nowMs = NOW_MS))
    }

    @Test
    fun `a named server gets the named pairing subtitle and an unnamed one the plain subtitle`() {
        assertEquals(R.string.pair_dialog_subtitle_named, pairSubtitleRes("Living Room"))
        assertEquals(R.string.pair_dialog_subtitle, pairSubtitleRes(""))
    }

    private companion object {
        const val NOW_MS = 1_000_000L
        const val ONE_SECOND_MS = 1_000L
    }
}
