// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState

internal fun Context.showProtocolUpdateDialog(
    title: String,
    body: String,
    onInspect: () -> Unit,
) {
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setMessage(body)
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(R.string.pc_menu_inspect) { _, _ -> onInspect() }
        .show()
}

internal fun Context.showHostActionMenu(
    title: String,
    actions: List<Pair<Int, () -> Unit>>,
) {
    val labels = actions.map { getString(it.first) }.toTypedArray()
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setItems(labels) { _, which -> actions[which].second() }
        .show()
}

internal fun satelliteMenuActions(
    row: SatelliteRow.Known,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRepair: () -> Unit,
    onInspect: () -> Unit,
    onForget: () -> Unit,
): List<Pair<Int, () -> Unit>> =
    buildList {
        val live = row.summary.live
        if (live == LinkState.Connected || live == LinkState.Unstable) {
            add(R.string.pc_menu_disconnect to onDisconnect)
        } else if (live != LinkState.Connecting) {
            add(R.string.pc_action_connect to onConnect)
        }
        add(R.string.pc_menu_pair_again to onRepair)
        add(R.string.pc_menu_inspect to onInspect)
        add(R.string.pc_menu_forget to onForget)
    }

internal fun moonlightMenuActions(
    row: MoonlightRow.Known,
    onQuitSession: () -> Unit,
    onPairAgain: () -> Unit,
    onInspect: () -> Unit,
    onForget: () -> Unit,
): List<Pair<Int, () -> Unit>> =
    buildList {
        if (row.controllerCount > 0 || row.summary.live == LinkState.Connected) {
            add(R.string.pc_menu_quit_session to onQuitSession)
        }
        add(R.string.pc_menu_pair_again to onPairAgain)
        add(R.string.pc_menu_inspect to onInspect)
        add(R.string.pc_menu_forget to onForget)
    }

internal fun bluetoothMenuActions(
    live: LinkState,
    remembered: Boolean,
    onDisconnect: () -> Unit,
    onRepair: () -> Unit,
    onInspect: () -> Unit,
    onForget: () -> Unit,
    onCancel: () -> Unit,
): List<Pair<Int, () -> Unit>> =
    buildList {
        if (live == LinkState.Connected) {
            add(R.string.pc_menu_disconnect to onDisconnect)
        }
        if (remembered) {
            add(R.string.pc_menu_pair_again to onRepair)
            add(R.string.pc_menu_inspect to onInspect)
            add(R.string.pc_menu_forget to onForget)
        } else {
            add(R.string.pc_action_cancel to onCancel)
        }
    }
