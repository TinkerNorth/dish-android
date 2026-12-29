// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.content.DialogInterface
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.rewindSetupToStart

// The single blocking sheet for any "your input or destination is gone" failure
// across the flow: Retry re-runs the caller's recovery, Start over rewinds to
// the first screen, Exit marks welcome complete so first-run cannot loop and drops
// cleanly to the dashboard (NAV-AND-27).
internal fun showSetupError(
    activity: AppCompatActivity,
    nav: DishNavigator,
    onboarding: OnboardingPreferenceStore,
    message: String? = null,
    onRetry: () -> Unit,
): AlertDialog {
    val fromSettings = activity.intent.getBooleanExtra(DishNavigator.EXTRA_LAUNCHED_FROM_SETTINGS, false)
    val dialog =
        MaterialAlertDialogBuilder(activity)
            .setMessage(message ?: activity.getString(R.string.setup_error_body))
            .setCancelable(false)
            .setPositiveButton(R.string.setup_error_retry) { d, _ -> dismissAndRetry(d, onRetry) }
            .setNeutralButton(R.string.setup_error_start_over) { _, _ -> nav.rewindSetupToStart() }
            .setNegativeButton(R.string.setup_error_exit) { _, _ -> skipSetupToDashboard(onboarding, nav, fromSettings) }
            .create()
    val observer = SetupErrorDialogObserver(dialog, activity.lifecycle)
    activity.lifecycle.addObserver(observer)
    dialog.setOnDismissListener { activity.lifecycle.removeObserver(observer) }
    dialog.show()
    return dialog
}

private class SetupErrorDialogObserver(
    private val dialog: AlertDialog,
    private val lifecycle: Lifecycle,
) : DefaultLifecycleObserver {
    override fun onDestroy(owner: LifecycleOwner) {
        if (dialog.isShowing) dialog.dismiss()
        lifecycle.removeObserver(this)
    }
}

private fun dismissAndRetry(
    dialog: DialogInterface,
    onRetry: () -> Unit,
) {
    dialog.dismiss()
    onRetry()
}
