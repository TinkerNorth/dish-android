// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardGroupPosition
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun SettingsPlatformSection(
    usbPreferences: UsbInputPreferences,
    onIntent: (SettingsIntent) -> Unit,
) {
    val directLabel = stringResource(id = R.string.binding_mode_direct)
    val standardLabel = stringResource(id = R.string.binding_mode_standard)
    val usbPathOptions =
        remember(directLabel, standardLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(UsbDefaultPath.DIRECT, directLabel),
                DishSegmentOption(UsbDefaultPath.STANDARD, standardLabel),
            )
        }
    DishCard {
        DishText(text = stringResource(id = R.string.settings_usb_path_title), style = DishType.heading)
        DishText(text = stringResource(id = R.string.settings_usb_path_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSegmentedChoice(
            options = usbPathOptions,
            selected = usbPreferences.defaultPath,
            onSelect = { onIntent(SettingsIntent.SetUsbDefaultPath(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        SettingsSwitchItem(
            title = stringResource(id = R.string.settings_usb_auto_claim_title),
            subtitle = stringResource(id = R.string.settings_usb_auto_claim_body),
            checked = usbPreferences.autoClaim,
            onCheckedChange = { onIntent(SettingsIntent.SetUsbAutoClaim(it)) },
        )
    }
}

@Composable
internal fun SettingsAppUpdatesCard(
    appUpdateChecksEnabled: Boolean,
    appUpdateTitle: String,
    appUpdateBody: String,
    appUpdateActionable: Boolean,
    onIntent: (SettingsIntent) -> Unit,
    groupPosition: DishCardGroupPosition = DishCardGroupPosition.SINGLE,
) {
    DishCard(groupPosition = groupPosition, modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        SettingsSwitchItem(
            title = stringResource(id = R.string.settings_update_checks_title),
            subtitle = stringResource(id = R.string.settings_update_checks_body),
            checked = appUpdateChecksEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetAppUpdateChecks(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSecondaryButton(
            text = appUpdateTitle,
            onClick = { onIntent(SettingsIntent.CheckOrDownloadAppUpdate) },
            enabled = appUpdateActionable,
        )
        DishText(text = appUpdateBody, style = DishType.caption, color = DishTheme.colors.muted)
    }
}

@Composable
internal fun SettingsControllerDbCard(
    controllerDbChecksEnabled: Boolean,
    controllerDbStatusText: String,
    controllerDbCheckActionable: Boolean,
    onIntent: (SettingsIntent) -> Unit,
    groupPosition: DishCardGroupPosition = DishCardGroupPosition.SINGLE,
) {
    DishCard(groupPosition = groupPosition) {
        SettingsSwitchItem(
            title = stringResource(id = R.string.settings_controller_db_checks_title),
            subtitle = stringResource(id = R.string.settings_controller_db_checks_body),
            checked = controllerDbChecksEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetControllerDbChecks(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSecondaryButton(
            text = stringResource(id = R.string.settings_controller_db_check_now_title),
            onClick = { onIntent(SettingsIntent.CheckControllerDbNow) },
            enabled = controllerDbCheckActionable,
        )
        DishText(text = controllerDbStatusText, style = DishType.caption, color = DishTheme.colors.muted)
    }
}

internal fun settingsSetupAndHelpItems(
    scope: LazyListScope,
    notificationsStateText: String,
    notificationsActionText: String,
    onIntent: (SettingsIntent) -> Unit,
    canRequestQuickSettingsTile: Boolean = false,
) = settingsSetupAndHelpItemsForPlatform(
    scope = scope,
    notificationsStateText = notificationsStateText,
    notificationsActionText = notificationsActionText,
    onIntent = onIntent,
    canRequestQuickSettingsTile = canRequestQuickSettingsTile,
    isTelevision = false,
)

internal fun settingsSetupAndHelpItemsForPlatform(
    scope: LazyListScope,
    notificationsStateText: String,
    notificationsActionText: String,
    onIntent: (SettingsIntent) -> Unit,
    canRequestQuickSettingsTile: Boolean = false,
    isTelevision: Boolean = false,
) {
    if (!isTelevision) {
        scope.item(key = "s7_setup_wizard_card", contentType = "settings_action_card") {
            SettingsActionCard(
                title = stringResource(id = R.string.settings_setup_wizard_title),
                subtitle = stringResource(id = R.string.settings_setup_wizard_body),
                intent = SettingsIntent.OpenSetupWizard,
                onIntent = onIntent,
                groupPosition = DishCardGroupPosition.TOP,
            )
        }
    }
    scope.item(key = "s7_help_card", contentType = "settings_action_card") {
        SettingsActionCard(
            title = stringResource(id = R.string.settings_help_title),
            subtitle = stringResource(id = R.string.settings_help_body),
            intent = SettingsIntent.OpenHelp,
            onIntent = onIntent,
            groupPosition = if (isTelevision) DishCardGroupPosition.SINGLE else DishCardGroupPosition.MIDDLE,
        )
    }
    if (!isTelevision && canRequestQuickSettingsTile) {
        scope.item(key = "s7_qs_tile_card", contentType = "settings_action_card") {
            SettingsActionCard(
                title = stringResource(id = R.string.settings_qs_tile_title),
                subtitle = stringResource(id = R.string.settings_qs_tile_body),
                intent = SettingsIntent.RequestAddQuickSettingsTile,
                onIntent = onIntent,
                groupPosition = DishCardGroupPosition.MIDDLE,
            )
        }
    }
    if (!isTelevision) {
        scope.item(key = "s7_notifications_card", contentType = "settings_notifications_card") {
            SettingsNotificationsCard(
                notificationsStateText = notificationsStateText,
                notificationsActionText = notificationsActionText,
                groupPosition = DishCardGroupPosition.BOTTOM,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun SettingsNotificationsCard(
    notificationsStateText: String,
    notificationsActionText: String,
    groupPosition: DishCardGroupPosition,
    onIntent: (SettingsIntent) -> Unit,
) {
    DishCard(groupPosition = groupPosition) {
        DishText(text = stringResource(id = R.string.settings_notifications_title), style = DishType.heading)
        DishText(text = notificationsStateText, style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSecondaryButton(
            text = notificationsActionText,
            onClick = { onIntent(SettingsIntent.TurnOnNotifications) },
        )
    }
}

internal fun settingsDiagnosticsItems(
    scope: LazyListScope,
    crashReportingEnabled: Boolean,
    onIntent: (SettingsIntent) -> Unit,
) {
    scope.item(key = "s8_bundle_card", contentType = "settings_action_card") {
        SettingsActionCard(
            title = stringResource(id = R.string.settings_diagnostics_title),
            subtitle = stringResource(id = R.string.settings_diagnostics_body),
            intent = SettingsIntent.OpenDiagnostics,
            onIntent = onIntent,
            groupPosition = DishCardGroupPosition.TOP,
        )
    }
    scope.item(key = "s8_crash_card", contentType = "settings_single_switch_card") {
        SettingsCrashReportingCard(
            crashReportingEnabled = crashReportingEnabled,
            groupPosition = DishCardGroupPosition.BOTTOM,
            onIntent = onIntent,
        )
    }
}

@Composable
private fun SettingsCrashReportingCard(
    crashReportingEnabled: Boolean,
    groupPosition: DishCardGroupPosition,
    onIntent: (SettingsIntent) -> Unit,
) {
    DishCard(groupPosition = groupPosition, modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        SettingsSwitchItem(
            title = stringResource(id = R.string.settings_crash_reporting_title),
            subtitle = stringResource(id = R.string.settings_crash_reporting_body),
            checked = crashReportingEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetCrashReporting(it)) },
        )
    }
}

internal fun settingsAboutAndSupportItems(
    scope: LazyListScope,
    privacyPolicyHost: String,
    versionText: String,
    supportDishBody: String?,
    onIntent: (SettingsIntent) -> Unit,
) {
    scope.item(key = "s9_privacy_card", contentType = "settings_action_card") {
        SettingsActionCard(
            title = stringResource(id = R.string.menu_privacy_policy),
            subtitle = privacyPolicyHost,
            intent = SettingsIntent.OpenPrivacyPolicy,
            onIntent = onIntent,
            groupPosition = DishCardGroupPosition.TOP,
        )
    }
    scope.item(key = "s9_licenses_card", contentType = "settings_action_card") {
        SettingsActionCard(
            title = stringResource(id = R.string.settings_open_source_licenses_title),
            subtitle = stringResource(id = R.string.settings_open_source_licenses_body),
            intent = SettingsIntent.OpenLicenses,
            onIntent = onIntent,
            groupPosition = DishCardGroupPosition.MIDDLE,
        )
    }
    scope.item(key = "s9_version_card", contentType = "settings_kv_card") {
        DishCard(
            groupPosition = if (supportDishBody != null) DishCardGroupPosition.MIDDLE else DishCardGroupPosition.BOTTOM,
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishText(
                    text = stringResource(id = R.string.settings_version_label),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
                DishText(text = versionText, style = DishType.monoDetail, color = DishTheme.colors.onSurface)
            }
        }
    }
    // D-63 / D-72: Support Dish is strictly LAST in Settings › About and Support Dish,
    // and omitted completely on builds where TIP_OFFER is TipOffer.None (Amazon).
    if (supportDishBody != null) {
        scope.item(key = "s9_support_card", contentType = "settings_action_card") {
            SettingsActionCard(
                title = stringResource(id = R.string.settings_support_title),
                subtitle = supportDishBody,
                intent = SettingsIntent.OpenSupportDish,
                onIntent = onIntent,
                groupPosition = DishCardGroupPosition.BOTTOM,
            )
        }
    }
}

@Composable
internal fun SettingsActionCard(
    title: String,
    subtitle: String,
    intent: SettingsIntent,
    onIntent: (SettingsIntent) -> Unit,
    groupPosition: DishCardGroupPosition = DishCardGroupPosition.SINGLE,
) {
    Box(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishCard(onClick = { onIntent(intent) }, groupPosition = groupPosition) {
            DishText(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Spacer(modifier = Modifier.height(DishSpace.s1))
            DishText(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
        }
    }
}
