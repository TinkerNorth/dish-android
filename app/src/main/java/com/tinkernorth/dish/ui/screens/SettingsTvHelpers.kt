// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardGroupPosition
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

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
