// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardGroupPosition
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.requestFocusQuietly
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun TvSettingsFocusEffect(
    listRequester: FocusRequester,
    fallbackRequester: FocusRequester,
) {
    val tabActive = LocalTvTabActive.current
    val drawerExpanded = LocalTvDrawerExpanded.current
    val drawerClosedToken = LocalTvDrawerClosedToken.current
    LaunchedEffect(tabActive, drawerExpanded, drawerClosedToken) {
        if (tabActive && !drawerExpanded) {
            if (!listRequester.requestFocusWithRetry()) {
                fallbackRequester.requestFocusWithRetry()
            }
        }
    }
}

@Composable
internal fun rememberSettingsContentPadding(
    isTv: Boolean,
    showInlineTitle: Boolean,
    useMediumTopBar: Boolean,
    extraBottomPadding: Dp,
): PaddingValues {
    val metrics = currentDishWindowMetrics()
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    return if (isTv) {
        rememberDishClearedContentPadding(
            start = if (showInlineTitle) TV_HALO_GUTTER else TV_SAFE_HORIZONTAL,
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
}

@Composable
internal fun SettingsHeaderRow(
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
internal fun SettingsAppUpdatesCardFromUi(
    ui: SettingsScreenUi,
    isTv: Boolean,
    onIntent: (SettingsIntent) -> Unit,
) {
    val position = if (isTv) DishCardGroupPosition.SINGLE else DishCardGroupPosition.TOP
    SettingsAppUpdatesCard(
        appUpdateChecksEnabled = ui.appUpdateChecksEnabled,
        appUpdateTitle = ui.appUpdateTitle,
        appUpdateBody = ui.appUpdateBody,
        appUpdateActionable = ui.appUpdateActionable,
        onIntent = onIntent,
        groupPosition = position,
    )
}

@Composable
internal fun SettingsControllerDbCardFromUi(
    ui: SettingsScreenUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    val position = if (ui.appUpdatesSupported) DishCardGroupPosition.BOTTOM else DishCardGroupPosition.SINGLE
    SettingsControllerDbCard(
        controllerDbChecksEnabled = ui.controllerDbChecksEnabled,
        controllerDbStatusText = ui.controllerDbStatusText,
        controllerDbCheckActionable = ui.controllerDbCheckActionable,
        onIntent = onIntent,
        groupPosition = position,
    )
}

internal fun settingsSetupSectionItems(
    scope: LazyListScope,
    ui: SettingsScreenUi,
    isTv: Boolean,
    onIntent: (SettingsIntent) -> Unit,
) {
    if (isTv) {
        settingsSetupAndHelpItemsForPlatform(
            scope = scope,
            notificationsStateText = ui.notificationsStateText,
            notificationsActionText = ui.notificationsActionText,
            onIntent = onIntent,
            canRequestQuickSettingsTile = false,
            isTelevision = true,
        )
    } else {
        settingsSetupAndHelpItems(
            scope = scope,
            notificationsStateText = ui.notificationsStateText,
            notificationsActionText = ui.notificationsActionText,
            onIntent = onIntent,
            canRequestQuickSettingsTile = ui.canRequestQuickSettingsTile,
        )
    }
}

/**
 * TV device-name card that avoids popping the on-screen keyboard when entering Settings by D-pad.
 * Displays the current name cleanly with a Rename button; activating Rename opens inline editing.
 */
@Composable
internal fun SettingsTvDeviceNameCard(
    deviceName: String,
    defaultDeviceName: String,
    onIntent: (SettingsIntent) -> Unit,
    primaryFocusRequester: FocusRequester? = null,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(deviceName) { mutableStateOf(deviceName) }
    var restoreRenameFocus by remember { mutableStateOf(false) }
    val renameFocusRequester = primaryFocusRequester ?: remember { FocusRequester() }
    val saveEdit = {
        onIntent(SettingsIntent.SetDeviceName(draft))
        restoreRenameFocus = true
        editing = false
    }
    val cancelEdit = {
        draft = deviceName
        restoreRenameFocus = true
        editing = false
    }
    val startEdit = {
        draft = deviceName
        editing = true
    }
    BackHandler(enabled = editing) { cancelEdit() }
    LaunchedEffect(editing, restoreRenameFocus) {
        if (!editing && restoreRenameFocus) {
            restoreRenameFocus = false
            renameFocusRequester.requestFocusQuietly()
        }
    }
    if (editing) {
        SettingsTvDeviceNameEditor(
            draft = draft,
            deviceName = deviceName,
            onDraftChange = { draft = it },
            onSave = saveEdit,
            onCancel = cancelEdit,
        )
    } else {
        SettingsTvDeviceNameDisplay(
            deviceName = deviceName,
            defaultDeviceName = defaultDeviceName,
            renameFocusRequester = renameFocusRequester,
            onStartEdit = startEdit,
            onReset = { onIntent(SettingsIntent.ResetDeviceName) },
        )
    }
}

@Composable
private fun SettingsTvDeviceNameDisplay(
    deviceName: String,
    defaultDeviceName: String,
    renameFocusRequester: FocusRequester,
    onStartEdit: () -> Unit,
    onReset: () -> Unit,
) {
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishText(
            text = stringResource(id = R.string.settings_device_name_label),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s1))
        DishText(text = deviceName, style = DishType.heading, color = DishTheme.colors.onSurface)
        Spacer(modifier = Modifier.height(DishSpace.s1))
        DishText(
            text = stringResource(id = R.string.settings_device_name_body),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s10)) {
            DishTonalButton(
                text = stringResource(id = R.string.dish_rename_device),
                onClick = onStartEdit,
                modifier = Modifier.focusRequester(renameFocusRequester),
            )
            if (deviceName != defaultDeviceName) {
                DishTextButton(text = stringResource(id = R.string.action_reset_default), onClick = onReset)
            }
        }
    }
}

@Composable
private fun SettingsTvDeviceNameEditor(
    draft: String,
    deviceName: String,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val changed = draft.trim() != deviceName
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val textInputFocus = LocalDishTextInputFocusState.current
    DisposableEffect(textInputFocus) { onDispose { textInputFocus?.updateFocused(false) } }
    LaunchedEffect(Unit) { focusRequester.requestFocusQuietly() }
    DishCard {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = { finishTvDeviceNameEdit(changed, onSave, focusManager::clearFocus) },
                ),
            label = { DishSlotText(text = stringResource(id = R.string.settings_device_name_label)) },
            supportingText = { DishSlotText(text = stringResource(id = R.string.settings_device_name_body)) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { textInputFocus?.updateFocused(it.isFocused) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s10)) {
            DishPrimaryButton(text = stringResource(id = R.string.action_save), onClick = onSave, enabled = changed)
            DishTextButton(text = stringResource(id = R.string.action_cancel), onClick = onCancel)
        }
    }
}

private fun finishTvDeviceNameEdit(
    changed: Boolean,
    onSave: () -> Unit,
    clearFocus: () -> Unit,
) {
    clearFocus()
    if (changed) onSave()
}
