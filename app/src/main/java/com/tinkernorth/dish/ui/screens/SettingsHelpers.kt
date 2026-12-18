// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.ui.kit.dishSegmentTick
import com.tinkernorth.dish.ui.kit.dishToggle
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun SettingsSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .toggleable(
                    value = checked,
                    onValueChange = { toggleSettingsSwitchWithHaptic(it, haptics, onCheckedChange) },
                    role = Role.Switch,
                ).padding(vertical = DishSpace.s2),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = DishType.detail, color = DishTheme.colors.onSurface)
            Text(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun toggleSettingsSwitchWithHaptic(
    next: Boolean,
    haptics: HapticFeedback,
    onCheckedChange: (Boolean) -> Unit,
) {
    haptics.dishToggle(next)
    onCheckedChange(next)
}

internal fun selectDimTimeoutWithHaptic(
    next: DimTimeout,
    current: DimTimeout,
    haptics: HapticFeedback,
    onIntent: (SettingsIntent) -> Unit,
) {
    if (next != current) {
        haptics.dishSegmentTick()
        onIntent(SettingsIntent.SetDimTimeout(next))
    }
}

internal fun submitDeviceNameOnDone(
    changed: Boolean,
    draft: String,
    onIntent: (SettingsIntent) -> Unit,
    clearFocus: () -> Unit,
) {
    if (changed) onIntent(SettingsIntent.SetDeviceName(draft))
    clearFocus()
}
