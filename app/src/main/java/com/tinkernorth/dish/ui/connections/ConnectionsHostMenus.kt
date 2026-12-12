// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import androidx.annotation.StringRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.common.DishNavigator

internal enum class HostMenuAction {
    CONNECT,
    DISCONNECT,
    QUIT_SESSION,
    PAIR_AGAIN,
    INSPECT,
    FORGET,
    CANCEL,
}

internal data class HostMenuItem(
    @StringRes val labelRes: Int,
    val action: HostMenuAction,
)

internal interface HostMenuListener {
    fun onAction(action: HostMenuAction)
}

internal fun Context.showProtocolUpdateDialog(
    title: String,
    body: String,
    nav: DishNavigator,
    hostId: String,
    hostLabel: String,
) {
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setMessage(body)
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(R.string.pc_menu_inspect) { _, _ -> nav.toHostInspector(hostId, hostLabel) }
        .show()
}

internal fun Context.showHostActionMenu(
    title: String,
    items: List<HostMenuItem>,
    listener: HostMenuListener,
) {
    val labels = items.map { getString(it.labelRes) }.toTypedArray()
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setItems(labels) { _, which -> listener.onAction(items[which].action) }
        .show()
}

internal fun satelliteMenuItems(row: SatelliteRow.Known): List<HostMenuItem> =
    buildList {
        val live = row.summary.live
        if (live == LinkState.Connected || live == LinkState.Unstable) {
            add(HostMenuItem(R.string.pc_menu_disconnect, HostMenuAction.DISCONNECT))
        } else if (live != LinkState.Connecting) {
            add(HostMenuItem(R.string.pc_action_connect, HostMenuAction.CONNECT))
        }
        add(HostMenuItem(R.string.pc_menu_pair_again, HostMenuAction.PAIR_AGAIN))
        add(HostMenuItem(R.string.pc_menu_inspect, HostMenuAction.INSPECT))
        add(HostMenuItem(R.string.pc_menu_forget, HostMenuAction.FORGET))
    }

internal fun moonlightMenuItems(row: MoonlightRow.Known): List<HostMenuItem> =
    buildList {
        if (row.controllerCount > 0 || row.summary.live == LinkState.Connected) {
            add(HostMenuItem(R.string.pc_menu_quit_session, HostMenuAction.QUIT_SESSION))
        }
        add(HostMenuItem(R.string.pc_menu_pair_again, HostMenuAction.PAIR_AGAIN))
        add(HostMenuItem(R.string.pc_menu_inspect, HostMenuAction.INSPECT))
        add(HostMenuItem(R.string.pc_menu_forget, HostMenuAction.FORGET))
    }

internal fun bluetoothMenuItems(
    live: LinkState,
    remembered: Boolean,
): List<HostMenuItem> =
    buildList {
        if (live == LinkState.Connected) {
            add(HostMenuItem(R.string.pc_menu_disconnect, HostMenuAction.DISCONNECT))
        }
        if (remembered) {
            add(HostMenuItem(R.string.pc_menu_pair_again, HostMenuAction.PAIR_AGAIN))
            add(HostMenuItem(R.string.pc_menu_inspect, HostMenuAction.INSPECT))
            add(HostMenuItem(R.string.pc_menu_forget, HostMenuAction.FORGET))
        } else {
            add(HostMenuItem(R.string.pc_action_cancel, HostMenuAction.CANCEL))
        }
    }
