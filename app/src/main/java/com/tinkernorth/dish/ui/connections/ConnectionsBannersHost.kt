// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.app.Activity
import android.view.View
import com.google.android.material.snackbar.Snackbar
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.notification.dishSnackbar
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothPermissionBannerVariant
import com.tinkernorth.dish.source.system.NetworkState

internal interface ConnectionsBannerActions {
    fun requestEnableBt()

    fun openWifiSettings()

    fun openBluetoothDeviceDetails(mac: String)

    fun openAppDetailsSettings()
}

/** Owns the Connections screen's persistent status banners (BT adapter, network, stale BT, local network). */
internal class ConnectionsBannerHost(
    private val activity: Activity,
    private val notifications: DishNotifications,
    private val store: ConnectionStore,
    private val actions: ConnectionsBannerActions,
) {
    private var btAdapterBannerId: Long? = null
    private var localNetworkBannerId: Long? = null
    private var networkBannerId: Long? = null
    private val staleBtBannerIds = HashMap<String, Long>()

    fun applyBtAdapter(state: BluetoothAdapterState) {
        btAdapterBannerId?.let(notifications::dismiss)
        btAdapterBannerId =
            when (btAdapterBannerFor(state)) {
                null -> null
                BtAdapterBanner.UNSUPPORTED -> showBtUnsupportedBanner()
                BtAdapterBanner.OFF -> showBtOffBanner()
            }
    }

    fun applyNetwork(state: NetworkState) {
        networkBannerId?.let(notifications::dismiss)
        networkBannerId =
            when (networkBannerFor(state)) {
                null -> null
                NetworkBanner.NO_NETWORK -> showNoNetwork()
                NetworkBanner.CELLULAR_ONLY -> showCellularOnly()
            }
    }

    fun applyStaleBt(stale: Map<String, BtStaleReason>) {
        val gone = staleBtBannerIds.keys - stale.keys
        for (id in gone) {
            staleBtBannerIds.remove(id)?.let(notifications::dismiss)
        }
        for ((id, reason) in stale) {
            if (id in staleBtBannerIds) continue
            val entry = store.rememberedBt().firstOrNull { it.id == id } ?: continue
            staleBtBannerIds[id] = showStaleBt(id, reason, entry)
        }
    }

    fun showLocalNetworkBanner() {
        if (localNetworkBannerId != null) return
        localNetworkBannerId =
            notifications.warn(
                glyph = R.drawable.ic_satellite_off,
                title = activity.getString(R.string.notif_local_network_title),
                body = activity.getString(R.string.notif_local_network_body),
                action =
                    DishNotification.Action(
                        label = activity.getString(R.string.action_open_settings),
                        handler = actions::openAppDetailsSettings,
                    ),
                key = "local-network-permission",
                durationMs = DishNotification.DURATION_PERSISTENT,
            )
    }

    fun dismissLocalNetworkBanner() {
        localNetworkBannerId?.let(notifications::dismiss)
        localNetworkBannerId = null
    }

    private fun showBtUnsupportedBanner(): Long =
        notifications.info(
            glyph = R.drawable.ic_bluetooth_off,
            title = activity.getString(R.string.notif_bt_unsupported_title),
            body = activity.getString(R.string.notif_bt_unsupported_body),
            key = "bt-adapter-unsupported",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    private fun showBtOffBanner(): Long =
        notifications.warn(
            glyph = R.drawable.ic_bluetooth_off,
            title = activity.getString(R.string.notif_bt_adapter_off_title),
            body = activity.getString(R.string.notif_bt_adapter_off_body),
            action =
                DishNotification.Action(
                    label = activity.getString(R.string.action_turn_on),
                    handler = actions::requestEnableBt,
                ),
            key = "bt-adapter-off",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    private fun openWifiSettingsAction(): DishNotification.Action =
        DishNotification.Action(
            label = activity.getString(R.string.action_open_settings),
            handler = actions::openWifiSettings,
        )

    private fun showNoNetwork(): Long =
        notifications.error(
            glyph = R.drawable.ic_satellite_off,
            title = activity.getString(R.string.notif_no_network_title),
            body = activity.getString(R.string.notif_no_network_body),
            action = openWifiSettingsAction(),
            key = "network-none",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    private fun showCellularOnly(): Long =
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = activity.getString(R.string.notif_cellular_only_title),
            body = activity.getString(R.string.notif_cellular_only_body),
            action = openWifiSettingsAction(),
            key = "network-cellular",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    private fun showStaleBt(
        id: String,
        reason: BtStaleReason,
        entry: RememberedBt,
    ): Long {
        val copy = staleBtCopy(reason)
        return notifications.warn(
            glyph = R.drawable.ic_bluetooth_off,
            title = activity.getString(copy.titleRes, entry.name),
            body = activity.getString(copy.bodyRes),
            action =
                DishNotification.Action(
                    label = activity.getString(R.string.action_open_settings),
                ) { actions.openBluetoothDeviceDetails(entry.mac) },
            key = "bt-stale:$id",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )
    }
}

/** Manages the Bluetooth permission snackbar lifecycle and swipe-dismiss persistence. */
internal class BtPermissionBannerHost(
    private val activity: Activity,
    private val anchorView: View,
    private val bannerStore: BluetoothPermissionBannerStore,
    private val onGrantClicked: () -> Unit,
) {
    private var snackbar: Snackbar? = null
    private var shownVariant: BluetoothPermissionBannerVariant? = null

    private inner class DismissCallback : Snackbar.Callback() {
        override fun onDismissed(
            transientBottomBar: Snackbar?,
            event: Int,
        ) {
            if (snackbar === transientBottomBar) {
                snackbar = null
                shownVariant = null
            }
            if (event == DISMISS_EVENT_SWIPE) bannerStore.markDismissed()
        }
    }

    fun apply(variant: BluetoothPermissionBannerVariant?) {
        if (variant == null) {
            hide()
            return
        }
        if (variant == shownVariant && snackbar?.isShownOrQueued == true) return
        snackbar?.dismiss()
        show(variant)
    }

    private fun hide() {
        shownVariant = null
        snackbar?.dismiss()
        snackbar = null
    }

    private fun show(variant: BluetoothPermissionBannerVariant) {
        val copy = btPermissionBannerCopy(variant)
        val bar =
            dishSnackbar(
                anchorView,
                copy.severity,
                activity.getString(copy.titleRes),
                activity.getString(copy.bodyRes),
                DishNotification.DURATION_PERSISTENT,
            )
        bar.setAction(activity.getString(R.string.action_grant)) { onGrantClicked() }
        bar.addCallback(DismissCallback())
        shownVariant = variant
        snackbar = bar
        bar.show()
    }
}
