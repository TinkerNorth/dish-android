// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R

internal fun MainShellController.handleSettingsIntent(intent: SettingsIntent) {
    if (handleSettingsPreferenceIntent(intent)) return
    handleSettingsNavigationIntent(intent)
}

private fun MainShellController.handleSettingsPreferenceIntent(intent: SettingsIntent): Boolean {
    when (intent) {
        is SettingsIntent.SetDeviceName -> deps.settingsViewModel.setDeviceName(intent.name)
        SettingsIntent.ResetDeviceName -> deps.settingsViewModel.resetDeviceName()
        is SettingsIntent.SetThemeMode -> deps.settingsViewModel.setThemeMode(intent.mode)
        is SettingsIntent.SetLayoutMode -> deps.settingsViewModel.setLayoutMode(intent.mode)
        is SettingsIntent.SetGlobalStreamSettings -> deps.settingsViewModel.setGlobalStreamSettings(intent.settings)
        SettingsIntent.ResetGlobalStreamSettings -> deps.settingsViewModel.resetGlobalStreamSettings()
        is SettingsIntent.SetGlobalMotion -> deps.settingsViewModel.setGlobalMotion(intent.enabled)
        is SettingsIntent.SetGlobalRumble -> deps.settingsViewModel.setGlobalRumble(intent.enabled)
        is SettingsIntent.SetGlobalTouchpad -> deps.settingsViewModel.setGlobalTouchpad(intent.enabled)
        is SettingsIntent.SetGlobalLightBar -> deps.settingsViewModel.setGlobalLightBar(intent.mode)
        is SettingsIntent.SetDimTimeout -> deps.settingsViewModel.setDimTimeout(intent.timeout)
        is SettingsIntent.SetLeaveBehavior -> deps.settingsViewModel.setLeaveBehavior(intent.behavior)
        is SettingsIntent.SetUsbDefaultPath -> deps.settingsViewModel.setUsbDefaultPath(intent.path)
        is SettingsIntent.SetUsbAutoClaim -> deps.settingsViewModel.setUsbAutoClaim(intent.autoClaim)
        else -> return false
    }
    return true
}

private fun MainShellController.handleSettingsNavigationIntent(intent: SettingsIntent) {
    when (intent) {
        is SettingsIntent.SetAppUpdateChecks -> deps.settingsViewModel.setAppUpdateChecks(intent.enabled)
        SettingsIntent.CheckOrDownloadAppUpdate -> openUpdateDownload()
        is SettingsIntent.SetControllerDbChecks -> deps.settingsViewModel.setControllerDbChecks(intent.enabled)
        SettingsIntent.CheckControllerDbNow -> deps.settingsViewModel.checkControllerDbNow()
        SettingsIntent.OpenSetupWizard -> deps.nav.toSetupInput()
        SettingsIntent.OpenHelp -> deps.nav.toHelp()
        SettingsIntent.RequestAddQuickSettingsTile -> hooks.performSessionAction(ShellSessionAction.RequestAddQsTile)
        SettingsIntent.TurnOnNotifications -> hooks.turnOnNotifications()
        SettingsIntent.OpenDiagnostics -> deps.nav.toDiagnostics()
        is SettingsIntent.SetCrashReporting -> deps.settingsViewModel.setCrashReporting(intent.enabled)
        SettingsIntent.OpenPrivacyPolicy ->
            hooks.performSessionAction(
                ShellSessionAction.OpenExternalUrl(
                    deps.context.getString(R.string.url_privacy_policy),
                    deps.context.getString(R.string.menu_privacy_policy),
                ),
            )
        SettingsIntent.OpenLicenses -> deps.nav.toLicenses()
        SettingsIntent.OpenSupportDish -> deps.nav.toDonate()
        else -> Unit
    }
}
