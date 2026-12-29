// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.source.system.LayoutModePreference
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
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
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
    val layoutMode: LayoutModePreference = LayoutModePreference.AUTO,
    val globalStreamSettings: StreamQuickSettings = StreamQuickSettings(),
    val autoDisplaySummary: String = "",
    val localStreamCapabilities: StreamCapabilitiesUi = StreamCapabilitiesUi(chroma444Supported = false, pyrowaveSupported = false),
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

    data class SetLayoutMode(
        val mode: LayoutModePreference,
    ) : SettingsIntent

    data class SetGlobalStreamSettings(
        val settings: StreamQuickSettings,
    ) : SettingsIntent

    data object ResetGlobalStreamSettings : SettingsIntent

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
    val tvListFocusRequester = remember { FocusRequester() }
    val tvFirstControlFocusRequester = remember { FocusRequester() }
    val metrics = currentDishWindowMetrics()
    if (isTv) TvSettingsFocusEffect(tvListFocusRequester, tvFirstControlFocusRequester)
    val contentPadding = rememberSettingsContentPadding(isTv, showInlineTitle, useMediumTopBar, extraBottomPadding)
    val listModifier =
        if (isTv) {
            Modifier
                .fillMaxSize()
                .focusRequester(tvListFocusRequester)
                .focusRestorer(fallback = tvFirstControlFocusRequester)
                .focusGroup()
        } else {
            Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()
        }
    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(if (isTv) DishSpace.s2 else DishSpace.s1),
            modifier = listModifier,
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
                    tvFirstControlFocusRequester = tvFirstControlFocusRequester,
                )
            } else {
                settingsSections(ui, metrics.isCompactHeight, showInlineTitle, inlineHeaderAccessory, onIntent)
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
    tvFirstControlFocusRequester: FocusRequester? = null,
) {
    val policy = if (isTv) DishPlatformPolicy.Television else DishPlatformPolicy.Phone
    if (showTitle || headerAccessory != null) {
        item(key = "title", contentType = "settings_title") { SettingsHeaderRow(showTitle, compactHeight, headerAccessory) }
    }
    item(key = "s1_device", contentType = "section_header") {
        SettingsSectionEyebrow(if (isTv) R.string.dish_this_tv else R.string.settings_section_this_device)
    }
    item(key = "s1_device_card", contentType = "settings_device_card") {
        if (isTv) {
            SettingsTvDeviceNameCard(ui.deviceName, ui.defaultDeviceName, onIntent, tvFirstControlFocusRequester)
        } else {
            SettingsThisDeviceCard(ui.deviceName, ui.defaultDeviceName, onIntent)
        }
    }
    item(key = "s2_appearance", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_appearance) }
    item(key = "s2_appearance_card", contentType = "settings_chip_card") { SettingsAppearanceCard(ui.themeMode, onIntent) }
    if (!isTv) {
        item(key = "s2_layout_card", contentType = "settings_chip_card") { SettingsLayoutModeCard(ui.layoutMode, onIntent) }
    }
    item(key = "s2_stream_defaults_card", contentType = "settings_stream_defaults_card") {
        SettingsStreamDefaultsCard(
            settings = ui.globalStreamSettings,
            autoDisplaySummary = ui.autoDisplaySummary,
            capabilities = ui.localStreamCapabilities,
            onIntent = onIntent,
        )
    }
    settingsPolicyCoreSections(ui = ui, policy = policy, onIntent = onIntent)
    settingsLowerSections(ui = ui, policy = policy, onIntent = onIntent)
}

private fun LazyListScope.settingsPolicyCoreSections(
    ui: SettingsScreenUi,
    policy: DishPlatformPolicy,
    onIntent: (SettingsIntent) -> Unit,
) {
    if (policy.showsForwardedFeaturesSettings) {
        item(key = "s3_forwarded", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_forwarded_features) }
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
    }
    if (policy.showsPowerAndScreenSettings) {
        item(key = "s4_power", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_power_screen) }
        item(key = "s4_dim_card", contentType = "settings_filter_chips_card") {
            SettingsPowerDimCard(ui.dimTimeout, DishCardGroupPosition.TOP, onIntent)
        }
        item(key = "s4_leave_card", contentType = "settings_chip_card") {
            SettingsPowerLeaveCard(ui.leaveBehavior, ui.canFloatTile, ui.leaveDetailText, DishCardGroupPosition.BOTTOM, onIntent)
        }
    }
    if (policy.showsPlatformAndInputSettings) {
        item(key = "s5_platform", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_platform_input) }
        item(key = "s5_platform_card", contentType = "settings_platform_card") { SettingsPlatformSection(ui.usbPreferences, onIntent) }
    }
}

private fun LazyListScope.settingsLowerSections(
    ui: SettingsScreenUi,
    policy: DishPlatformPolicy,
    onIntent: (SettingsIntent) -> Unit,
) {
    val isTv = policy.isTelevision
    if (policy.showsControllerDatabase || ui.appUpdatesSupported) {
        val updatesHeader =
            if (policy.showsControllerDatabase) R.string.settings_section_updates_and_db else R.string.settings_section_updates
        item(key = "s6_updates", contentType = "section_header") { SettingsSectionEyebrow(updatesHeader) }
        if (ui.appUpdatesSupported) {
            item(key = "s6_app_update_card", contentType = "settings_switch_card") { SettingsAppUpdatesCardFromUi(ui, isTv, onIntent) }
        }
        if (policy.showsControllerDatabase) {
            item(key = "s6_controller_db_card", contentType = "settings_switch_card") { SettingsControllerDbCardFromUi(ui, onIntent) }
        }
    }
    val setupHeader = if (isTv) R.string.settings_section_help else R.string.settings_section_setup
    item(key = "s7_setup", contentType = "section_header") { SettingsSectionEyebrow(setupHeader) }
    settingsSetupSectionItems(this, ui, isTv, onIntent)
    item(key = "s8_diagnostics", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_diagnostics) }
    settingsDiagnosticsItems(this, ui.crashReportingEnabled, onIntent)
    item(key = "s9_about", contentType = "section_header") { SettingsSectionEyebrow(R.string.settings_section_about_and_support) }
    settingsAboutAndSupportItems(this, ui.privacyPolicyHost, ui.versionText, ui.supportDishBody, onIntent)
}

@Composable
internal fun SettingsSectionEyebrow(
    @StringRes titleRes: Int,
) {
    DishEyebrow(
        text = stringResource(id = titleRes),
        modifier = Modifier.padding(top = DishSpace.s5, bottom = DishSpace.s2),
    )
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
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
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
