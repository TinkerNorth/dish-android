// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R

internal fun MainShellController.handleSettingsIntent(intent: SettingsIntent) {
    dispatchSettingsIntent(
        intent = intent,
        viewModel = deps.settingsViewModel,
        callbacks = MainShellSettingsCallbacks(this),
    )
}

private class MainShellSettingsCallbacks(
    private val controller: MainShellController,
) : SettingsNavigationCallbacks {
    override fun openUpdateDownload() = controller.openUpdateDownload()

    override fun openSetupWizard() = controller.deps.nav.toSetupInput(fromSettings = true)

    override fun openHelp() = controller.deps.nav.toHelp()

    override fun requestAddQuickSettingsTile() = controller.hooks.performSessionAction(ShellSessionAction.RequestAddQsTile)

    override fun turnOnNotifications() = controller.hooks.turnOnNotifications()

    override fun openDiagnostics() = controller.deps.nav.toDiagnostics()

    override fun openPrivacyPolicy() =
        controller.hooks.performSessionAction(
            ShellSessionAction.OpenExternalUrl(
                controller.deps.context.getString(R.string.url_privacy_policy),
                controller.deps.context.getString(R.string.menu_privacy_policy),
            ),
        )

    override fun openLicenses() = controller.deps.nav.toLicenses()

    override fun openSupportDish() = controller.deps.nav.toDonate()
}
