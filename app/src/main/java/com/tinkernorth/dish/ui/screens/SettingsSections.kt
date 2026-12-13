// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun SettingsPlatformAndInputSection(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.settings_section_platform_input))
        DishCard {
            Text(text = stringResource(id = R.string.settings_usb_path_title), style = DishType.heading)
            Text(text = stringResource(id = R.string.settings_usb_path_body), style = DishType.caption, color = DishTheme.colors.muted)
            Spacer(modifier = Modifier.height(DishSpace.s3))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
                FilterChip(
                    selected = ui.usbPreferences.defaultPath == UsbDefaultPath.DIRECT,
                    onClick = { onIntent(SettingsIntent.SetUsbDefaultPath(UsbDefaultPath.DIRECT)) },
                    label = { Text(text = stringResource(id = R.string.binding_mode_direct)) },
                )
                FilterChip(
                    selected = ui.usbPreferences.defaultPath == UsbDefaultPath.STANDARD,
                    onClick = { onIntent(SettingsIntent.SetUsbDefaultPath(UsbDefaultPath.STANDARD)) },
                    label = { Text(text = stringResource(id = R.string.binding_mode_standard)) },
                )
            }
            Spacer(modifier = Modifier.height(DishSpace.s3))
            SettingsSwitchItem(
                title = stringResource(id = R.string.settings_usb_auto_claim_title),
                subtitle = stringResource(id = R.string.settings_usb_auto_claim_body),
                checked = ui.usbPreferences.autoClaim,
                onCheckedChange = { onIntent(SettingsIntent.SetUsbAutoClaim(it)) },
            )
            SettingsSwitchItem(
                title = stringResource(id = R.string.settings_pad_title_bar_title),
                subtitle = stringResource(id = R.string.settings_pad_title_bar_body),
                checked = ui.padTitleBarShown,
                onCheckedChange = { onIntent(SettingsIntent.SetPadTitleBar(it)) },
            )
            Spacer(modifier = Modifier.height(DishSpace.s3))
            OutlinedButton(onClick = { onIntent(SettingsIntent.OpenPadArrange) }) {
                Text(text = stringResource(id = R.string.pad_arrange_title))
            }
        }
    }
}

@Composable
internal fun SettingsUpdatesAndDbSection(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.settings_section_updates_and_db))
        if (ui.appUpdatesSupported) {
            DishCard {
                SettingsSwitchItem(
                    title = stringResource(id = R.string.settings_update_checks_title),
                    subtitle = stringResource(id = R.string.settings_update_checks_body),
                    checked = ui.appUpdateChecksEnabled,
                    onCheckedChange = { onIntent(SettingsIntent.SetAppUpdateChecks(it)) },
                )
                Spacer(modifier = Modifier.height(DishSpace.s3))
                OutlinedButton(
                    onClick = { onIntent(SettingsIntent.CheckOrDownloadAppUpdate) },
                    enabled = ui.appUpdateActionable,
                ) {
                    Text(text = ui.appUpdateTitle)
                }
                Text(text = ui.appUpdateBody, style = DishType.caption, color = DishTheme.colors.muted)
            }
        }
        DishCard {
            SettingsSwitchItem(
                title = stringResource(id = R.string.settings_controller_db_checks_title),
                subtitle = stringResource(id = R.string.settings_controller_db_checks_body),
                checked = ui.controllerDbChecksEnabled,
                onCheckedChange = { onIntent(SettingsIntent.SetControllerDbChecks(it)) },
            )
            Spacer(modifier = Modifier.height(DishSpace.s3))
            OutlinedButton(
                onClick = { onIntent(SettingsIntent.CheckControllerDbNow) },
                enabled = ui.controllerDbCheckActionable,
            ) {
                Text(text = stringResource(id = R.string.settings_controller_db_check_now_title))
            }
            Text(text = ui.controllerDbStatusText, style = DishType.caption, color = DishTheme.colors.muted)
        }
    }
}

@Composable
internal fun SettingsSetupAndHelpSection(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.settings_section_setup))
        SettingsActionCard(
            title = stringResource(id = R.string.settings_setup_wizard_title),
            subtitle = stringResource(id = R.string.settings_setup_wizard_body),
            onClick = { onIntent(SettingsIntent.OpenSetupWizard) },
        )
        SettingsActionCard(
            title = stringResource(id = R.string.settings_help_title),
            subtitle = stringResource(id = R.string.settings_help_body),
            onClick = { onIntent(SettingsIntent.OpenHelp) },
        )
        DishCard {
            Text(text = stringResource(id = R.string.settings_notifications_title), style = DishType.heading)
            Text(text = ui.notificationsStateText, style = DishType.caption, color = DishTheme.colors.muted)
            Spacer(modifier = Modifier.height(DishSpace.s3))
            OutlinedButton(onClick = { onIntent(SettingsIntent.TurnOnNotifications) }) {
                Text(text = ui.notificationsActionText)
            }
        }
    }
}

@Composable
internal fun SettingsDiagnosticsSection(
    crashReportingEnabled: Boolean,
    onIntent: (SettingsIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.settings_section_diagnostics))
        SettingsActionCard(
            title = stringResource(id = R.string.settings_diagnostics_title),
            subtitle = stringResource(id = R.string.settings_diagnostics_body),
            onClick = { onIntent(SettingsIntent.OpenDiagnostics) },
        )
        DishCard {
            SettingsSwitchItem(
                title = stringResource(id = R.string.settings_crash_reporting_title),
                subtitle = stringResource(id = R.string.settings_crash_reporting_body),
                checked = crashReportingEnabled,
                onCheckedChange = { onIntent(SettingsIntent.SetCrashReporting(it)) },
            )
        }
    }
}

@Composable
internal fun SettingsAboutAndSupportSection(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.settings_section_about_and_support))
        SettingsActionCard(
            title = stringResource(id = R.string.menu_privacy_policy),
            subtitle = ui.privacyPolicyHost,
            onClick = { onIntent(SettingsIntent.OpenPrivacyPolicy) },
        )
        SettingsActionCard(
            title = stringResource(id = R.string.settings_open_source_licenses_title),
            subtitle = stringResource(id = R.string.settings_open_source_licenses_body),
            onClick = { onIntent(SettingsIntent.OpenLicenses) },
        )
        DishCard {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(id = R.string.settings_version_label), style = DishType.caption, color = DishTheme.colors.muted)
                Text(text = ui.versionText, style = DishType.monoDetail, color = DishTheme.colors.onSurface)
            }
        }
        // D-63 / D-72: Support Dish is strictly LAST in Settings › About and Support Dish,
        // and omitted completely on builds where TIP_OFFER is TipOffer.None (Amazon).
        if (ui.supportDishBody != null) {
            SettingsActionCard(
                title = stringResource(id = R.string.settings_support_title),
                subtitle = ui.supportDishBody,
                onClick = { onIntent(SettingsIntent.OpenSupportDish) },
            )
        }
    }
}

@Composable
internal fun SettingsSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(vertical = DishSpace.s2),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = DishType.detail, color = DishTheme.colors.onSurface)
            Text(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun SettingsActionCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    DishCard(onClick = onClick) {
        Text(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
        Spacer(modifier = Modifier.height(DishSpace.s1))
        Text(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
    }
}
