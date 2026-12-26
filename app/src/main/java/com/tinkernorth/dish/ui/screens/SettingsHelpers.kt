// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishSegmentTick
import com.tinkernorth.dish.ui.kit.dishToggle
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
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
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val interactionSource = if (isTv) remember { MutableInteractionSource() } else null
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    val focusModifier =
        if (interactionSource != null) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = SWITCH_ROW_CORNER_RADIUS,
                scaleOnFocus = false,
                outsetX = SWITCH_ROW_OUTSET_X,
                outsetY = SWITCH_ROW_OUTSET_Y,
                ringCornerRadius = SWITCH_ROW_RING_RADIUS,
            )
        } else {
            Modifier.dishFocusRing(shape = DishShape.control, color = colors.primary)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .then(focusModifier)
                .clip(DishShape.control)
                .toggleable(
                    value = checked,
                    interactionSource = interactionSource,
                    indication = ripple,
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

private val SWITCH_ROW_CORNER_RADIUS = 8.dp
private val SWITCH_ROW_OUTSET_X = 8.dp
private val SWITCH_ROW_OUTSET_Y = 2.dp
private val SWITCH_ROW_RING_RADIUS = 10.dp
