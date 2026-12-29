// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

/**
 * Navigation & system callbacks shared by [MainShellController] and standalone [SettingsActivity]
 * so both entry points dispatch every sealed [SettingsIntent] exhaustively (AND-P1-3).
 */
internal interface SettingsNavigationCallbacks {
    fun openUpdateDownload()

    fun openSetupWizard()

    fun openHelp()

    fun requestAddQuickSettingsTile()

    fun turnOnNotifications()

    fun openDiagnostics()

    fun openPrivacyPolicy()

    fun openLicenses()

    fun openSupportDish()
}

/**
 * Compile-checked exhaustive dispatcher for every sealed [SettingsIntent] variant.
 * Zero `else` branch ensures new settings intents can never be silently dropped by standalone
 * [SettingsActivity] or the main shell.
 */
internal fun dispatchSettingsIntent(
    intent: SettingsIntent,
    viewModel: DishSettingsViewModel,
    callbacks: SettingsNavigationCallbacks,
) {
    when (intent) {
        is SettingsIntent.SetDeviceName -> viewModel.setDeviceName(intent.name)
        SettingsIntent.ResetDeviceName -> viewModel.resetDeviceName()
        is SettingsIntent.SetThemeMode -> viewModel.setThemeMode(intent.mode)
        is SettingsIntent.SetLayoutMode -> viewModel.setLayoutMode(intent.mode)
        is SettingsIntent.SetGlobalStreamSettings -> viewModel.setGlobalStreamSettings(intent.settings)
        SettingsIntent.ResetGlobalStreamSettings -> viewModel.resetGlobalStreamSettings()
        is SettingsIntent.SetGlobalMotion -> viewModel.setGlobalMotion(intent.enabled)
        is SettingsIntent.SetGlobalRumble -> viewModel.setGlobalRumble(intent.enabled)
        is SettingsIntent.SetGlobalTouchpad -> viewModel.setGlobalTouchpad(intent.enabled)
        is SettingsIntent.SetGlobalLightBar -> viewModel.setGlobalLightBar(intent.mode)
        is SettingsIntent.SetDimTimeout -> viewModel.setDimTimeout(intent.timeout)
        is SettingsIntent.SetLeaveBehavior -> viewModel.setLeaveBehavior(intent.behavior)
        is SettingsIntent.SetUsbDefaultPath -> viewModel.setUsbDefaultPath(intent.path)
        is SettingsIntent.SetUsbAutoClaim -> viewModel.setUsbAutoClaim(intent.autoClaim)
        is SettingsIntent.SetAppUpdateChecks -> viewModel.setAppUpdateChecks(intent.enabled)
        SettingsIntent.CheckOrDownloadAppUpdate -> callbacks.openUpdateDownload()
        is SettingsIntent.SetControllerDbChecks -> viewModel.setControllerDbChecks(intent.enabled)
        SettingsIntent.CheckControllerDbNow -> viewModel.checkControllerDbNow()
        SettingsIntent.OpenSetupWizard -> callbacks.openSetupWizard()
        SettingsIntent.OpenHelp -> callbacks.openHelp()
        SettingsIntent.RequestAddQuickSettingsTile -> callbacks.requestAddQuickSettingsTile()
        SettingsIntent.TurnOnNotifications -> callbacks.turnOnNotifications()
        SettingsIntent.OpenDiagnostics -> callbacks.openDiagnostics()
        is SettingsIntent.SetCrashReporting -> viewModel.setCrashReporting(intent.enabled)
        SettingsIntent.OpenPrivacyPolicy -> callbacks.openPrivacyPolicy()
        SettingsIntent.OpenLicenses -> callbacks.openLicenses()
        SettingsIntent.OpenSupportDish -> callbacks.openSupportDish()
    }
}
