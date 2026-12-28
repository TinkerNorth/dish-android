// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.LayoutModePreference
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardGroupPosition
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun SettingsLayoutModeCard(
    layoutMode: LayoutModePreference,
    onIntent: (SettingsIntent) -> Unit,
) {
    val autoLabel = stringResource(id = R.string.dish_auto)
    val phoneTabletLabel = stringResource(id = R.string.dish_layout_phone_tablet)
    val handheldLabel = stringResource(id = R.string.dish_layout_handheld)
    val options =
        remember(autoLabel, phoneTabletLabel, handheldLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(LayoutModePreference.AUTO, autoLabel),
                DishSegmentOption(LayoutModePreference.PHONE_TABLET, phoneTabletLabel),
                DishSegmentOption(LayoutModePreference.HANDHELD, handheldLabel),
            )
        }
    DishCard {
        DishText(text = stringResource(id = R.string.dish_layout_mode), style = DishType.heading)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishSegmentedChoice(
            options = options,
            selected = layoutMode,
            onSelect = { onIntent(SettingsIntent.SetLayoutMode(it)) },
        )
    }
}

@Composable
internal fun SettingsStreamDefaultsCard(
    settings: StreamQuickSettings,
    autoDisplaySummary: String,
    capabilities: StreamCapabilitiesUi,
    onIntent: (SettingsIntent) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val editorUi =
        remember(settings, autoDisplaySummary, capabilities) {
            val resolved =
                com.tinkernorth.dish.core.model.resolveStreamSettings(
                    global = settings,
                )
            StreamSettingsEditorUi(
                effective = settings,
                autoDisplaySummary = autoDisplaySummary,
                capabilities = capabilities,
                showResetAll = !settings.isAllAuto,
                resolvedWidth = resolved.targetWidth,
                resolvedHeight = resolved.targetHeight,
                resolvedRefreshHz = resolved.targetRefreshHz,
            )
        }
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.dish_stream_defaults),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            DishTextButton(
                text = stringResource(id = if (expanded) R.string.dish_close else R.string.dish_stream_quality),
                onClick = { expanded = !expanded },
            )
        }
        DishText(
            text = stringResource(id = R.string.dish_applies_on_next_launch),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        if (autoDisplaySummary.isNotBlank()) {
            Spacer(modifier = Modifier.height(DishSpace.s2))
            DishText(
                text = autoDisplaySummary,
                style = DishType.detail,
                color = DishTheme.colors.onSurface,
            )
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(DishSpace.s5))
            StreamSettingsEditorPanel(
                ui = editorUi,
                onEffectiveChange = { onIntent(SettingsIntent.SetGlobalStreamSettings(it)) },
                onOverrideChange = null,
                onResetAll = { onIntent(SettingsIntent.ResetGlobalStreamSettings) },
                title = "",
                scrollable = false,
            )
        }
    }
}

@Composable
internal fun SettingsForwardedFeaturesCard(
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
internal fun SettingsPowerDimCard(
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
internal fun SettingsPowerLeaveCard(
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
