// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Immutable UI snapshot for the 9-section Settings screen (D-4, D-72).
 */
@Immutable
data class SettingsScreenUi(
    val deviceName: String,
    val defaultDeviceName: String,
    val themeMode: ThemeMode,
    val globalFeatures: GlobalFeatureSettings,
    val anyPadHasMotion: Boolean,
    val anyPadHasRumble: Boolean,
    val anyPadHasTouchpad: Boolean,
    val anyPadHasLightBar: Boolean,
    val dimTimeout: DimTimeout,
    val leaveBehavior: LeaveBehavior,
    val canFloatTile: Boolean,
    val leaveDetailText: String,
    val usbPreferences: UsbInputPreferences,
    val padTitleBarShown: Boolean,
    val appUpdatesSupported: Boolean,
    val appUpdateChecksEnabled: Boolean,
    val appUpdateTitle: String,
    val appUpdateBody: String,
    val appUpdateActionable: Boolean,
    val controllerDbChecksEnabled: Boolean,
    val controllerDbStatusText: String,
    val controllerDbCheckActionable: Boolean,
    val notificationsStateText: String,
    val notificationsActionText: String,
    val crashReportingEnabled: Boolean,
    val privacyPolicyHost: String,
    val versionText: String,
    val supportDishBody: String?,
)

@Immutable
sealed interface SettingsIntent {
    data class SetDeviceName(
        val name: String,
    ) : SettingsIntent

    data object ResetDeviceName : SettingsIntent

    data class SetThemeMode(
        val mode: ThemeMode,
    ) : SettingsIntent

    data class SetGlobalMotion(
        val enabled: Boolean,
    ) : SettingsIntent

    data class SetGlobalRumble(
        val enabled: Boolean,
    ) : SettingsIntent

    data class SetGlobalTouchpad(
        val enabled: Boolean,
    ) : SettingsIntent

    data class SetGlobalLightBar(
        val mode: GlobalLightBarMode,
    ) : SettingsIntent

    data class SetDimTimeout(
        val timeout: DimTimeout,
    ) : SettingsIntent

    data class SetLeaveBehavior(
        val behavior: LeaveBehavior,
    ) : SettingsIntent

    data class SetUsbDefaultPath(
        val path: UsbDefaultPath,
    ) : SettingsIntent

    data class SetUsbAutoClaim(
        val autoClaim: Boolean,
    ) : SettingsIntent

    data class SetPadTitleBar(
        val shown: Boolean,
    ) : SettingsIntent

    data object OpenPadArrange : SettingsIntent

    data class SetAppUpdateChecks(
        val enabled: Boolean,
    ) : SettingsIntent

    data object CheckOrDownloadAppUpdate : SettingsIntent

    data class SetControllerDbChecks(
        val enabled: Boolean,
    ) : SettingsIntent

    data object CheckControllerDbNow : SettingsIntent

    data object OpenSetupWizard : SettingsIntent

    data object OpenHelp : SettingsIntent

    data object TurnOnNotifications : SettingsIntent

    data object OpenDiagnostics : SettingsIntent

    data class SetCrashReporting(
        val enabled: Boolean,
    ) : SettingsIntent

    data object OpenPrivacyPolicy : SettingsIntent

    data object OpenLicenses : SettingsIntent

    data object OpenSupportDish : SettingsIntent
}

/**
 * 9-section Settings place in exact D-72 order:
 * 1. This device
 * 2. Appearance
 * 3. Forwarded features (D-4: Motion, Rumble, Touchpad, Light bar — NO global Mic/Speaker)
 * 4. Power and screen (OLED dim timeout + Leave behavior)
 * 5. Platform and input (Default USB path, auto-claim, on-screen pad title bar & Arrange)
 * 6. Updates and controller database (GitHub-only app updates + Controller DB)
 * 7. Setup and help (Setup wizard, Help guide, Notifications)
 * 8. Diagnostics and support (Diagnostics bundle + opt-in crash reporting defaulting OFF)
 * 9. About and Support Dish (Privacy policy, Licenses, Version, Support Dish LAST — hidden on Amazon)
 */
@Composable
fun SettingsScreen(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    showTitle: Boolean = true,
    extraBottomPadding: Dp = DishSpace.s0,
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        SettingsLazyColumn(
            ui = ui,
            listState = listState,
            showTitle = showTitle,
            extraBottomPadding = extraBottomPadding,
            headerAccessory = headerAccessory,
            onIntent = onIntent,
        )
    }
}

@Composable
private fun SettingsLazyColumn(
    ui: SettingsScreenUi,
    listState: LazyListState,
    showTitle: Boolean,
    extraBottomPadding: Dp,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (SettingsIntent) -> Unit,
) {
    val metrics = currentDishWindowMetrics()
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
    val bottomClearance = LocalDishBottomChromeClearance.current
    LazyColumn(
        state = listState,
        contentPadding =
            PaddingValues(
                start = metrics.pageInset,
                top = verticalPad,
                end = metrics.pageInset,
                bottom = verticalPad + extraBottomPadding + bottomClearance,
            ),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
    ) {
        if (showTitle || headerAccessory != null) {
            item(key = "title", contentType = "settings_title") {
                SettingsHeaderRow(showTitle, metrics.isCompactHeight, headerAccessory)
            }
        }
        item(key = "s1_device", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_this_device) }
        item(key = "s1_device_card", contentType = "settings_device_name_card") { SettingsThisDeviceCard(ui, onIntent) }
        item(key = "s2_appearance", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_appearance) }
        item(key = "s2_appearance_card", contentType = "settings_appearance_card") { SettingsAppearanceCard(ui.themeMode, onIntent) }
        item(key = "s3_forwarded", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_forwarded_features) }
        item(key = "s3_forwarded_card", contentType = "settings_forwarded_card") { SettingsForwardedFeaturesCard(ui, onIntent) }
        item(key = "s4_power", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_power_screen) }
        item(key = "s4_dim_card", contentType = "settings_dim_card") { SettingsPowerDimCard(ui.dimTimeout, onIntent) }
        item(key = "s4_leave_card", contentType = "settings_leave_card") { SettingsPowerLeaveCard(ui, onIntent) }
        item(key = "s5_platform", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_platform_input) }
        item(key = "s5_platform_card", contentType = "settings_platform_card") { SettingsPlatformSection(ui, onIntent) }
        item(key = "s6_updates", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_updates_and_db) }
        if (ui.appUpdatesSupported) {
            item(key = "s6_app_update_card", contentType = "settings_app_update_card") { SettingsAppUpdatesCard(ui, onIntent) }
        }
        item(key = "s6_controller_db_card", contentType = "settings_controller_db_card") { SettingsControllerDbCard(ui, onIntent) }
        item(key = "s7_setup", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_setup) }
        item(key = "s7_setup_card", contentType = "settings_setup_card") { SettingsSetupAndHelpSection(ui, onIntent) }
        item(key = "s8_diagnostics", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_diagnostics) }
        item(key = "s8_diagnostics_card", contentType = "settings_diagnostics_card") {
            SettingsDiagnosticsSection(ui.crashReportingEnabled, onIntent)
        }
        item(key = "s9_about", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_about_and_support) }
        item(key = "s9_about_card", contentType = "settings_about_card") { SettingsAboutAndSupportSection(ui, onIntent) }
    }
}

@Composable
private fun SettingsSectionEyebrow(
    @StringRes titleRes: Int,
) {
    DishEyebrow(
        text = stringResource(id = titleRes),
        modifier = Modifier.padding(top = DishSpace.s2),
    )
}

@Composable
private fun SettingsHeaderRow(
    showTitle: Boolean,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (showTitle) {
            Text(
                text = stringResource(id = R.string.settings_title),
                style = if (compactHeight) DishType.title else DishType.display,
                color = DishTheme.colors.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
        headerAccessory?.invoke()
    }
}

@Composable
private fun SettingsThisDeviceCard(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    var draft by rememberSaveable(ui.deviceName) { mutableStateOf(ui.deviceName) }
    val changed = draft.trim() != ui.deviceName
    val focusManager = LocalFocusManager.current
    DishCard {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = { submitDeviceNameOnDone(changed, draft, onIntent, focusManager::clearFocus) },
                ),
            label = { Text(text = stringResource(id = R.string.settings_device_name_label)) },
            supportingText = { Text(text = stringResource(id = R.string.settings_device_name_body)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            Button(
                onClick = { onIntent(SettingsIntent.SetDeviceName(draft)) },
                enabled = changed,
            ) {
                Text(text = stringResource(id = R.string.action_save))
            }
            if (ui.deviceName != ui.defaultDeviceName) {
                TextButton(onClick = { onIntent(SettingsIntent.ResetDeviceName) }) {
                    Text(text = stringResource(id = R.string.action_reset_default))
                }
            }
        }
    }
}

@Composable
private fun SettingsAppearanceCard(
    themeMode: ThemeMode,
    onIntent: (SettingsIntent) -> Unit,
) {
    DishCard {
        Text(text = stringResource(id = R.string.settings_appearance_title), style = DishType.heading)
        Text(text = stringResource(id = R.string.settings_appearance_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            for (mode in ThemeMode.entries) {
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onIntent(SettingsIntent.SetThemeMode(mode)) },
                    label = { Text(text = stringResource(id = themeModeLabelRes(mode))) },
                )
            }
        }
    }
}

@Composable
private fun SettingsForwardedFeaturesCard(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    val features = ui.globalFeatures
    val noPadNote = stringResource(id = R.string.settings_forwarded_no_pad_note)
    DishCard {
        SettingsSwitchItem(
            title = stringResource(id = R.string.dish_motion),
            subtitle = if (ui.anyPadHasMotion) stringResource(id = R.string.settings_global_motion_body) else noPadNote,
            checked = features.motionEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalMotion(it)) },
        )
        SettingsSwitchItem(
            title = stringResource(id = R.string.binding_func_rumble),
            subtitle = if (ui.anyPadHasRumble) stringResource(id = R.string.settings_global_rumble_body) else noPadNote,
            checked = features.rumbleEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalRumble(it)) },
        )
        SettingsSwitchItem(
            title = stringResource(id = R.string.binding_func_touchpad),
            subtitle = if (ui.anyPadHasTouchpad) stringResource(id = R.string.settings_global_touchpad_body) else noPadNote,
            checked = features.touchpadEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalTouchpad(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Text(text = stringResource(id = R.string.settings_global_light_bar_title), style = DishType.detail)
        Text(
            text = if (ui.anyPadHasLightBar) stringResource(id = R.string.settings_global_light_bar_body) else noPadNote,
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            FilterChip(
                selected = features.lightBarMode == GlobalLightBarMode.FOLLOW_GAME,
                onClick = { onIntent(SettingsIntent.SetGlobalLightBar(GlobalLightBarMode.FOLLOW_GAME)) },
                label = { Text(text = stringResource(id = R.string.settings_light_bar_follow_game)) },
            )
            FilterChip(
                selected = features.lightBarMode == GlobalLightBarMode.OFF,
                onClick = { onIntent(SettingsIntent.SetGlobalLightBar(GlobalLightBarMode.OFF)) },
                label = { Text(text = stringResource(id = R.string.settings_light_bar_off)) },
            )
        }
    }
}

@Composable
private fun SettingsPowerDimCard(
    dimTimeout: DimTimeout,
    onIntent: (SettingsIntent) -> Unit,
) {
    DishCard {
        Text(text = stringResource(id = R.string.settings_dim_timeout_title), style = DishType.heading)
        Text(text = stringResource(id = R.string.settings_dim_timeout_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            for (option in DimTimeout.entries) {
                FilterChip(
                    selected = dimTimeout == option,
                    onClick = { onIntent(SettingsIntent.SetDimTimeout(option)) },
                    label = { Text(text = stringResource(id = dimTimeoutLabelRes(option))) },
                )
            }
        }
    }
}

@Composable
private fun SettingsPowerLeaveCard(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    DishCard {
        Text(text = stringResource(id = R.string.settings_leave_title), style = DishType.heading)
        Text(text = stringResource(id = R.string.settings_leave_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            FilterChip(
                selected = ui.leaveBehavior == LeaveBehavior.PAUSE,
                onClick = { onIntent(SettingsIntent.SetLeaveBehavior(LeaveBehavior.PAUSE)) },
                label = { Text(text = stringResource(id = R.string.settings_leave_pause)) },
            )
            if (ui.canFloatTile) {
                FilterChip(
                    selected = ui.leaveBehavior == LeaveBehavior.TILE,
                    onClick = { onIntent(SettingsIntent.SetLeaveBehavior(LeaveBehavior.TILE)) },
                    label = { Text(text = stringResource(id = R.string.settings_leave_tile)) },
                )
            }
            FilterChip(
                selected = ui.leaveBehavior == LeaveBehavior.BACKGROUND,
                onClick = { onIntent(SettingsIntent.SetLeaveBehavior(LeaveBehavior.BACKGROUND)) },
                label = { Text(text = stringResource(id = R.string.settings_leave_background)) },
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Text(text = ui.leaveDetailText, style = DishType.caption, color = DishTheme.colors.muted)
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
