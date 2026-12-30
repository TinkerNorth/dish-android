// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.MoonlightPinPrompt

/** Owns the Moonlight pairing PIN dialog following the ViewModel prompt flow. */
internal class MoonlightPinDialogHost(
    private val context: Context,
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
            context.getString(R.string.ml_pair_pin_body, prompt.pin, prompt.hostName) +
                "\n\n" +
                context.getString(R.string.ml_pair_waiting)
        dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.moonlight_pin_title, prompt.hostName))
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel) { _, _ -> onCancel() }
                // Back, or a tap beside the dialog, is the same Cancel: a pairing left running behind a
                // closed dialog would hold phase 1 open for the PIN window with no way to end it.
                .setOnCancelListener { onCancel() }
                .setOnDismissListener { dialog = null }
                .show()
    }
}
