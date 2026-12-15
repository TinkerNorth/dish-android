// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor

/** Owns the satellite PIN exchange dialog and its active pairing target. */
internal class SatellitePairingHost(
    private val activity: Activity,
    private val satellite: SatelliteConnectionManager,
) {
    private var dialog: PairPinDialog? = null
    private var server: DiscoveredServer? = null
    private var activeClientPin: String? = null

    val serverName: String? get() = server?.name

    fun show(target: DiscoveredServer) {
        dialog?.dismiss()
        server = target
        // This dish's own PIN for the reverse direction: the operator can accept it on the
        // satellite instead of the user typing the server's PIN.
        val clientPin = generatePin()
        activeClientPin = clientPin
        val built = build(target, clientPin)
        dialog = built
        built.show()
        // Sent immediately so the operator is notified the moment the user taps Connect, with
        // no extra "Accept on satellite" tap. The satellite-PIN field stays a fallback.
        built.setAwaitingApproval(true)
        satellite.requestApproval(target, clientPin)
    }

    /** Answers whether a pairing was in flight to take the error. */
    fun showError(message: String): Boolean {
        val live = dialog ?: return false
        if (server == null) return false
        live.setBusy(false)
        live.setAwaitingApproval(false)
        live.showError(message)
        return true
    }

    fun dismissIfPaired(state: ConnectionsUiState) {
        val pairing = server ?: return
        val pid = satelliteConnectionIdFor(pairing)
        val connected =
            state.satelliteRows.any {
                it is SatelliteRow.Known && it.summary.id == pid && it.summary.live == LinkState.Connected
            }
        if (connected) dialog?.dismiss()
    }

    private fun build(
        target: DiscoveredServer,
        clientPin: String,
    ): PairPinDialog =
        PairPinDialog(
            activity,
            clientPin = clientPin,
            onRequestApproval = ::requestApprovalAgain,
            onCancel = ::cancelActivePairing,
        ) { pin -> submitServerPin(target, pin) }
            .apply {
                dishTitle = activity.getString(R.string.pair_dialog_title)
                dishSubtitle = subtitleFor(target)
                setOnDismissListener { forget(this) }
            }

    private fun cancelActivePairing() {
        val current = dialog ?: return
        forget(current)
    }

    private fun requestApprovalAgain() {
        val target = server ?: return
        val clientPin = activeClientPin ?: return
        dialog?.setAwaitingApproval(true)
        dialog?.showError(null)
        satellite.requestApproval(target, clientPin)
    }

    private fun submitServerPin(
        target: DiscoveredServer,
        pin: String,
    ) {
        dialog?.setBusy(true)
        dialog?.showError(null)
        satellite.pairWithPin(target, pin)
    }

    private fun subtitleFor(target: DiscoveredServer): String = activity.getString(pairSubtitleRes(target.name), target.name)

    // Only the dialog still on screen may clear the fields; a late dismiss from a replaced one
    // must not wipe the new attempt.
    private fun forget(dismissed: PairPinDialog) {
        if (dialog !== dismissed) return
        val target = server
        dialog = null
        server = null
        activeClientPin = null
        target?.let { satellite.cancelPairing(satelliteConnectionIdFor(it)) }
    }
}

/** Owns the Moonlight pairing PIN dialog following the ViewModel prompt flow. */
internal class MoonlightPinDialogHost(
    private val activity: Activity,
    private val onCancel: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var shownPrompt: MoonlightPinPrompt? = null

    fun render(prompt: MoonlightPinPrompt?) {
        if (prompt == shownPrompt) return
        shownPrompt = prompt
        dialog?.dismiss()
        if (prompt != null) show(prompt)
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun show(prompt: MoonlightPinPrompt) {
        val message =
            activity.getString(R.string.ml_pair_pin_body, prompt.pin, prompt.hostName) +
                "\n\n" +
                activity.getString(R.string.ml_pair_waiting)
        dialog =
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.moonlight_pin_title, prompt.hostName))
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel) { _, _ -> onCancel() }
                // Back, or a tap beside the dialog, is the same Cancel: a pairing left running behind a
                // closed dialog would hold phase 1 open for the PIN window with no way to end it.
                .setOnCancelListener { onCancel() }
                .setOnDismissListener { dialog = null }
                .show()
    }
}
