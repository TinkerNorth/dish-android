// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardGroupPosition
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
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
    val canRequestQuickSettingsTile: Boolean = false,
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

    data object RequestAddQuickSettingsTile : SettingsIntent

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
 * 5. Platform and input (Default USB path, auto-claim)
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
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = !isTv && dishUsesMediumTopAppBar(metrics = metrics, showTitle = showTitle)
    val title = stringResource(id = R.string.settings_title)
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = title,
            listState = listState,
            actions = { headerAccessory?.invoke() },
            modifier = modifier,
        ) {
            SettingsListBody(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = true,
                showInlineTitle = false,
                inlineHeaderAccessory = null,
                extraBottomPadding = extraBottomPadding,
                onIntent = onIntent,
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            SettingsListBody(
                ui = ui,
                title = title,
                listState = listState,
                useMediumTopBar = false,
                showInlineTitle = showTitle,
                inlineHeaderAccessory = headerAccessory,
                extraBottomPadding = extraBottomPadding,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun SettingsListBody(
    ui: SettingsScreenUi,
    title: String,
    listState: LazyListState,
    useMediumTopBar: Boolean,
    showInlineTitle: Boolean,
    inlineHeaderAccessory: (@Composable () -> Unit)?,
    extraBottomPadding: Dp,
    onIntent: (SettingsIntent) -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val contentPadding =
        if (isTv) {
            rememberDishClearedContentPadding(
                start = if (showInlineTitle) 0.dp else TV_SAFE_HORIZONTAL,
                top = TV_SAFE_VERTICAL,
                end = TV_SAFE_HORIZONTAL,
                baseBottom = TV_SAFE_VERTICAL + extraBottomPadding,
            )
        } else {
            rememberDishClearedContentPadding(
                start = metrics.pageInset,
                top = if (useMediumTopBar) 0.dp else verticalPad,
                end = metrics.pageInset,
                baseBottom = verticalPad + extraBottomPadding,
            )
        }
    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s1),
            modifier =
                if (isTv) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()
                },
        ) {
            if (useMediumTopBar) {
                item(key = "expanded_title", contentType = "expanded_title") {
                    DishCollapsingExpandedTitle(title = title, listState = listState)
                }
            }
            if (isTv) {
                settingsSectionsForPlatform(
                    ui = ui,
                    compactHeight = metrics.isCompactHeight,
                    showTitle = showInlineTitle,
                    isTv = true,
                    headerAccessory = inlineHeaderAccessory,
                    onIntent = onIntent,
                )
            } else {
                settingsSections(
                    ui = ui,
                    compactHeight = metrics.isCompactHeight,
                    showTitle = showInlineTitle,
                    headerAccessory = inlineHeaderAccessory,
                    onIntent = onIntent,
                )
            }
        }
    }
}

private fun LazyListScope.settingsSections(
    ui: SettingsScreenUi,
    compactHeight: Boolean,
    showTitle: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (SettingsIntent) -> Unit,
) = settingsSectionsForPlatform(ui, compactHeight, showTitle, isTv = false, headerAccessory, onIntent)

private fun LazyListScope.settingsSectionsForPlatform(
    ui: SettingsScreenUi,
    compactHeight: Boolean,
    showTitle: Boolean,
    isTv: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (SettingsIntent) -> Unit,
) {
    if (showTitle || headerAccessory != null) {
        item(key = "title", contentType = "settings_title") { SettingsHeaderRow(showTitle, compactHeight, headerAccessory) }
    }
    item(key = "s1_device", contentType = "section_header") {
        SettingsSectionEyebrow(if (isTv) R.string.dish_this_tv else R.string.settings_section_this_device)
    }
    item(key = "s1_device_card", contentType = "settings_device_card") {
        SettingsThisDeviceCard(ui.deviceName, ui.defaultDeviceName, onIntent)
    }
    item(key = "s2_appearance", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_appearance) }
    item(key = "s2_appearance_card", contentType = "settings_chip_card") { SettingsAppearanceCard(ui.themeMode, onIntent) }
    if (!isTv) {
        item(key = "s3_forwarded", contentType = "section_header") {
            SettingsSectionEyebrow(R.string.settings_section_forwarded_features)
        }
        item(key = "s3_forwarded_card", contentType = "settings_forwarded_card") {
            SettingsForwardedFeaturesCard(
                ui.globalFeatures,
                ui.anyPadHasMotion,
                ui.anyPadHasRumble,
                ui.anyPadHasTouchpad,
                ui.anyPadHasLightBar,
                onIntent,
            )
        }
        item(key = "s4_power", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_power_screen) }
        item(key = "s4_dim_card", contentType = "settings_filter_chips_card") {
            SettingsPowerDimCard(ui.dimTimeout, DishCardGroupPosition.TOP, onIntent)
        }
        item(key = "s4_leave_card", contentType = "settings_chip_card") {
            SettingsPowerLeaveCard(ui.leaveBehavior, ui.canFloatTile, ui.leaveDetailText, DishCardGroupPosition.BOTTOM, onIntent)
        }
        item(key = "s5_platform", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_platform_input) }
        item(key = "s5_platform_card", contentType = "settings_platform_card") {
            SettingsPlatformSection(ui.usbPreferences, onIntent)
        }
    }
    if (!isTv || ui.appUpdatesSupported) {
        item(key = "s6_updates", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_updates_and_db) }
        if (ui.appUpdatesSupported) {
            item(key = "s6_app_update_card", contentType = "settings_switch_card") {
                SettingsAppUpdatesCard(
                    ui.appUpdateChecksEnabled,
                    ui.appUpdateTitle,
                    ui.appUpdateBody,
                    ui.appUpdateActionable,
                    onIntent,
                    if (isTv) DishCardGroupPosition.SINGLE else DishCardGroupPosition.TOP,
                )
            }
        }
        if (!isTv) {
            item(key = "s6_controller_db_card", contentType = "settings_switch_card") {
                val dbPos = if (ui.appUpdatesSupported) DishCardGroupPosition.BOTTOM else DishCardGroupPosition.SINGLE
                SettingsControllerDbCard(
                    ui.controllerDbChecksEnabled,
                    ui.controllerDbStatusText,
                    ui.controllerDbCheckActionable,
                    onIntent,
                    dbPos,
                )
            }
        }
    }
    item(key = "s7_setup", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_setup) }
    if (isTv) {
        settingsSetupAndHelpItemsForPlatform(this, ui.notificationsStateText, ui.notificationsActionText, onIntent, false, isTelevision = true)
    } else {
        settingsSetupAndHelpItems(this, ui.notificationsStateText, ui.notificationsActionText, onIntent, ui.canRequestQuickSettingsTile)
    }
    item(key = "s8_diagnostics", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_diagnostics) }
    settingsDiagnosticsItems(this, ui.crashReportingEnabled, onIntent)
    item(key = "s9_about", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_about_and_support) }
    settingsAboutAndSupportItems(this, ui.privacyPolicyHost, ui.versionText, ui.supportDishBody, onIntent)
}

@Composable
private fun SettingsSectionEyebrow(
    @StringRes titleRes: Int,
) {
    DishEyebrow(
        text = stringResource(id = titleRes),
        modifier = Modifier.padding(top = DishSpace.s5, bottom = DishSpace.s2),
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
            DishText(
                text = stringResource(id = R.string.settings_title),
                style = if (compactHeight) DishType.title else DishType.display,
                color = DishTheme.colors.onSurface,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        headerAccessory?.invoke()
    }
}

@Composable
private fun SettingsThisDeviceCard(
    deviceName: String,
    defaultDeviceName: String,
    onIntent: (SettingsIntent) -> Unit,
) {
    var draft by rememberSaveable(deviceName) { mutableStateOf(deviceName) }
    val changed = draft.trim() != deviceName
    val focusManager = LocalFocusManager.current
    val textInputFocus = LocalDishTextInputFocusState.current
    DisposableEffect(textInputFocus) {
        onDispose { textInputFocus?.updateFocused(false) }
    }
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
            label = { DishSlotText(text = stringResource(id = R.string.settings_device_name_label)) },
            supportingText = { DishSlotText(text = stringResource(id = R.string.settings_device_name_body)) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged { textInputFocus?.updateFocused(it.isFocused) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            DishPrimaryButton(
                text = stringResource(id = R.string.action_save),
                onClick = { onIntent(SettingsIntent.SetDeviceName(draft)) },
                enabled = changed,
            )
            if (deviceName != defaultDeviceName) {
                DishTextButton(
                    text = stringResource(id = R.string.action_reset_default),
                    onClick = { onIntent(SettingsIntent.ResetDeviceName) },
                )
            }
        }
    }
}

@Composable
private fun SettingsAppearanceCard(
    themeMode: ThemeMode,
    onIntent: (SettingsIntent) -> Unit,
) {
    val systemLabel = stringResource(id = R.string.settings_appearance_system)
    val darkLabel = stringResource(id = R.string.settings_appearance_dark)
    val lightLabel = stringResource(id = R.string.settings_appearance_light)
    val options =
        remember(systemLabel, darkLabel, lightLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(ThemeMode.SYSTEM, systemLabel),
                DishSegmentOption(ThemeMode.DARK, darkLabel),
                DishSegmentOption(ThemeMode.LIGHT, lightLabel),
            )
        }
    DishCard {
        DishText(text = stringResource(id = R.string.settings_appearance_title), style = DishType.heading)
        DishText(text = stringResource(id = R.string.settings_appearance_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishSegmentedChoice(
            options = options,
            selected = themeMode,
            onSelect = { onIntent(SettingsIntent.SetThemeMode(it)) },
        )
    }
}

@Composable
private fun SettingsForwardedFeaturesCard(
    globalFeatures: GlobalFeatureSettings,
    anyPadHasMotion: Boolean,
    anyPadHasRumble: Boolean,
    anyPadHasTouchpad: Boolean,
    anyPadHasLightBar: Boolean,
    onIntent: (SettingsIntent) -> Unit,
) {
    val noPadNote = stringResource(id = R.string.settings_forwarded_no_pad_note)
    val followLabel = stringResource(id = R.string.settings_light_bar_follow_game)
    val offLabel = stringResource(id = R.string.settings_light_bar_off)
    val lightBarOptions =
        remember(followLabel, offLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(GlobalLightBarMode.FOLLOW_GAME, followLabel),
                DishSegmentOption(GlobalLightBarMode.OFF, offLabel),
            )
        }
    DishCard {
        SettingsSwitchItem(
            title = stringResource(id = R.string.dish_motion),
            subtitle = if (anyPadHasMotion) stringResource(id = R.string.settings_global_motion_body) else noPadNote,
            checked = globalFeatures.motionEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalMotion(it)) },
        )
        SettingsSwitchItem(
            title = stringResource(id = R.string.binding_func_rumble),
            subtitle = if (anyPadHasRumble) stringResource(id = R.string.settings_global_rumble_body) else noPadNote,
            checked = globalFeatures.rumbleEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalRumble(it)) },
        )
        SettingsSwitchItem(
            title = stringResource(id = R.string.binding_func_touchpad),
            subtitle = if (anyPadHasTouchpad) stringResource(id = R.string.settings_global_touchpad_body) else noPadNote,
            checked = globalFeatures.touchpadEnabled,
            onCheckedChange = { onIntent(SettingsIntent.SetGlobalTouchpad(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishText(text = stringResource(id = R.string.settings_global_light_bar_title), style = DishType.detail)
        DishText(
            text = if (anyPadHasLightBar) stringResource(id = R.string.settings_global_light_bar_body) else noPadNote,
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSegmentedChoice(
            options = lightBarOptions,
            selected = globalFeatures.lightBarMode,
            onSelect = { onIntent(SettingsIntent.SetGlobalLightBar(it)) },
        )
    }
}

@Composable
private fun SettingsPowerDimCard(
    dimTimeout: DimTimeout,
    groupPosition: DishCardGroupPosition,
    onIntent: (SettingsIntent) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    DishCard(groupPosition = groupPosition) {
        DishText(text = stringResource(id = R.string.settings_dim_timeout_title), style = DishType.heading)
        DishText(text = stringResource(id = R.string.settings_dim_timeout_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishWrapRow(
            horizontalSpacing = DishSpace.s3,
            verticalSpacing = DishSpace.s2,
            modifier = Modifier.selectableGroup(),
        ) {
            for (option in DimTimeout.entries) {
                FilterChip(
                    selected = dimTimeout == option,
                    onClick = { selectDimTimeoutWithHaptic(option, dimTimeout, haptics, onIntent) },
                    label = { DishSlotText(text = stringResource(id = DIM_TIMEOUT_LABELS.getValue(option))) },
                )
            }
        }
    }
}

@Composable
private fun SettingsPowerLeaveCard(
    leaveBehavior: LeaveBehavior,
    canFloatTile: Boolean,
    leaveDetailText: String,
    groupPosition: DishCardGroupPosition,
    onIntent: (SettingsIntent) -> Unit,
) {
    val pauseLabel = stringResource(id = R.string.settings_leave_pause)
    val tileLabel = stringResource(id = R.string.settings_leave_tile)
    val backgroundLabel = stringResource(id = R.string.settings_leave_background)
    val options =
        remember(pauseLabel, tileLabel, backgroundLabel, canFloatTile) {
            buildList {
                add(DishSegmentOption(LeaveBehavior.PAUSE, pauseLabel))
                if (canFloatTile) add(DishSegmentOption(LeaveBehavior.TILE, tileLabel))
                add(DishSegmentOption(LeaveBehavior.BACKGROUND, backgroundLabel))
            }.toDishSegmentOptions()
        }
    DishCard(groupPosition = groupPosition) {
        DishText(text = stringResource(id = R.string.settings_leave_title), style = DishType.heading)
        DishText(text = stringResource(id = R.string.settings_leave_body), style = DishType.caption, color = DishTheme.colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishSegmentedChoice(
            options = options,
            selected = leaveBehavior,
            onSelect = { onIntent(SettingsIntent.SetLeaveBehavior(it)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishText(text = leaveDetailText, style = DishType.caption, color = DishTheme.colors.muted)
    }
}

private val DIM_TIMEOUT_LABELS =
    mapOf(
        DimTimeout.SEC_15 to R.string.settings_dim_15s,
        DimTimeout.SEC_30 to R.string.settings_dim_30s,
        DimTimeout.MIN_1 to R.string.settings_dim_1m,
        DimTimeout.MIN_2 to R.string.settings_dim_2m,
        DimTimeout.NEVER to R.string.settings_dim_never,
    )
