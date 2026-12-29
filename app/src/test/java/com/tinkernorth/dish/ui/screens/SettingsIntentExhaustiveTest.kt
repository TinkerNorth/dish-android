// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.system.LayoutModePreference
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsIntentExhaustiveTest {
    @Test
    fun `dispatchSettingsIntent routes every SettingsIntent including layout mode and stream defaults`() {
        val vm = mockk<DishSettingsViewModel>(relaxed = true)
        val navCalls = mutableListOf<String>()
        val callbacks = RecordingSettingsNavCallbacks(navCalls)
        val streamSettings = StreamQuickSettings(bitrateMbps = 150)

        val allIntents: List<SettingsIntent> =
            listOf(
                SettingsIntent.SetDeviceName("Shield"),
                SettingsIntent.ResetDeviceName,
                SettingsIntent.SetThemeMode(ThemeMode.DARK),
                SettingsIntent.SetLayoutMode(LayoutModePreference.HANDHELD),
                SettingsIntent.SetGlobalStreamSettings(streamSettings),
                SettingsIntent.ResetGlobalStreamSettings,
                SettingsIntent.SetGlobalMotion(true),
                SettingsIntent.SetGlobalRumble(false),
                SettingsIntent.SetGlobalTouchpad(true),
                SettingsIntent.SetGlobalLightBar(GlobalLightBarMode.OFF),
                SettingsIntent.SetDimTimeout(DimTimeout.MIN_2),
                SettingsIntent.SetLeaveBehavior(LeaveBehavior.BACKGROUND),
                SettingsIntent.SetUsbDefaultPath(UsbDefaultPath.DIRECT),
                SettingsIntent.SetUsbAutoClaim(true),
                SettingsIntent.SetAppUpdateChecks(true),
                SettingsIntent.CheckOrDownloadAppUpdate,
                SettingsIntent.SetControllerDbChecks(true),
                SettingsIntent.CheckControllerDbNow,
                SettingsIntent.OpenSetupWizard,
                SettingsIntent.OpenHelp,
                SettingsIntent.RequestAddQuickSettingsTile,
                SettingsIntent.TurnOnNotifications,
                SettingsIntent.OpenDiagnostics,
                SettingsIntent.SetCrashReporting(false),
                SettingsIntent.OpenPrivacyPolicy,
                SettingsIntent.OpenLicenses,
                SettingsIntent.OpenSupportDish,
            )

        for (intent in allIntents) {
            dispatchSettingsIntent(intent, vm, callbacks)
        }

        verify(exactly = 1) { vm.setLayoutMode(LayoutModePreference.HANDHELD) }
        verify(exactly = 1) { vm.setGlobalStreamSettings(streamSettings) }
        verify(exactly = 1) { vm.resetGlobalStreamSettings() }
        verify(exactly = 1) { vm.setDeviceName("Shield") }
        verify(exactly = 1) { vm.resetDeviceName() }
        assertEquals(
            listOf("update", "setup", "help", "qs", "notif", "diag", "privacy", "licenses", "support"),
            navCalls,
        )
    }
}

private class RecordingSettingsNavCallbacks(
    private val calls: MutableList<String>,
) : SettingsNavigationCallbacks {
    override fun openUpdateDownload() {
        calls += "update"
    }

    override fun openSetupWizard() {
        calls += "setup"
    }

    override fun openHelp() {
        calls += "help"
    }

    override fun requestAddQuickSettingsTile() {
        calls += "qs"
    }

    override fun turnOnNotifications() {
        calls += "notif"
    }

    override fun openDiagnostics() {
        calls += "diag"
    }

    override fun openPrivacyPolicy() {
        calls += "privacy"
    }

    override fun openLicenses() {
        calls += "licenses"
    }

    override fun openSupportDish() {
        calls += "support"
    }
}
