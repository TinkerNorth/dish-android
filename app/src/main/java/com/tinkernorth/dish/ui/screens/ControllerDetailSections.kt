// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.tinkernorth.dish.R
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.ui.common.trackpadPickLabelRes
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishChevronRight
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.dishToggle
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Top Binding summary card on [ControllerDetailScreen]: shows finite-first binding status with
 * `Open binding ›` when bound, or `Not bound` with filled `Bind` when unbound.
 */
@Composable
internal fun ControllerBindingSummaryCard(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_detail_binding_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        if (ui.isBound) {
            ControllerBoundSummaryRow(ui = ui, onOpen = { onIntent(ControllerDetailIntent.OpenBinding) })
        } else {
            DishText(
                text = stringResource(id = R.string.dish_not_bound),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_bind),
                onClick = { onIntent(ControllerDetailIntent.OpenBinding) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ControllerBoundSummaryRow(
    ui: ControllerDetailUi,
    onOpen: () -> Unit,
) {
    val colors = DishTheme.colors
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.controlFill,
                    borderColor = colors.outlineSubtle,
                ).clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onOpen,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            ) {
                ui.bindingFact.mark?.let { mark ->
                    DishStatusMark(mark = mark, tone = ui.bindingFact.markTone)
                }
                DishText(text = ui.bindingFact.value, style = DishType.detail, color = colors.onSurface)
            }
            if (!ui.emulateLabel.isNullOrBlank()) {
                DishText(
                    text = "${stringResource(id = R.string.dish_emulate_as)}: ${ui.emulateLabel}",
                    style = DishType.caption,
                    color = colors.muted,
                )
            }
        }
        DishText(
            text = stringResource(id = R.string.dish_open_binding),
            style = DishType.caption,
            color = colors.primary,
        )
        DishChevronRight(color = colors.primary)
    }
}

@Composable
internal fun ControllerTogglesCard(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_toggles_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        ControllerCoreToggles(ui = ui, onIntent = onIntent)
        ControllerLightBarControl(ui = ui, onIntent = onIntent)
        ControllerAudioToggles(ui = ui, onIntent = onIntent)
    }
}

@Composable
private fun ControllerCoreToggles(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (ui.motionSupported) {
        DetailSwitchRow(
            title = stringResource(id = R.string.dish_motion),
            checked = ui.motionEnabled,
            overriddenLabel = if (ui.motionOffInSettings) stringResource(id = R.string.controller_off_in_settings) else null,
            onOpenSettings = { onIntent(ControllerDetailIntent.OpenSettingsForwardedFeatures) },
            onCheckedChange = { onIntent(ControllerDetailIntent.SetMotion(it)) },
        )
    }
    if (ui.rumbleSupported) {
        DetailSwitchRow(
            title = stringResource(id = R.string.binding_func_rumble),
            checked = ui.rumbleEnabled,
            overriddenLabel = if (ui.rumbleOffInSettings) stringResource(id = R.string.controller_off_in_settings) else null,
            onOpenSettings = { onIntent(ControllerDetailIntent.OpenSettingsForwardedFeatures) },
            onCheckedChange = { onIntent(ControllerDetailIntent.SetRumble(it)) },
        )
    }
    if (ui.trackpadChoices.isNotEmpty()) {
        val choices = remember(ui.trackpadChoices) { ui.trackpadChoices.toDishList() }
        TrackpadPickRow(
            choices = choices,
            selected = ui.trackpadPick,
            offInSettings = ui.touchpadOffInSettings,
            onPick = { onIntent(ControllerDetailIntent.SetTrackpadPick(it)) },
            onOpenSettings = { onIntent(ControllerDetailIntent.OpenSettingsForwardedFeatures) },
        )
    }
}

@Composable
private fun ControllerLightBarControl(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (!ui.lightBarSupported) return
    val followLabel = stringResource(id = R.string.settings_light_bar_follow_game)
    val offLabel = stringResource(id = R.string.settings_light_bar_off)
    val options =
        remember(followLabel, offLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(true, followLabel),
                DishSegmentOption(false, offLabel),
            )
        }
    Column(modifier = Modifier.padding(vertical = DishSpace.s3)) {
        DishText(
            text = stringResource(id = R.string.controller_detail_light_bar_title),
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        if (ui.lightBarOffInSettings) {
            DishTextButton(
                text = stringResource(id = R.string.controller_off_in_settings),
                contentColor = DishTheme.colors.warning,
                onClick = { onIntent(ControllerDetailIntent.OpenSettingsForwardedFeatures) },
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishSegmentedChoice(
            options = options,
            selected = ui.lightBarFollowsGame,
            onSelect = { onIntent(ControllerDetailIntent.SetLightBar(it)) },
        )
    }
}

@Composable
private fun ControllerAudioToggles(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (ui.micSupported) {
        val micLabel =
            when {
                ui.micNeedsPermission -> stringResource(id = R.string.dish_microphone_needs_access)
                ui.micMuteHintVisible -> stringResource(id = R.string.mic_chip_live_desc)
                else -> null
            }
        DetailSwitchRow(
            title = stringResource(id = R.string.binding_func_mic),
            checked = ui.micEnabled,
            overriddenLabel = micLabel,
            onOpenSettings =
                if (ui.micNeedsPermission) {
                    { onIntent(ControllerDetailIntent.RequestMicPermission) }
                } else {
                    null
                },
            onCheckedChange = { onIntent(ControllerDetailIntent.SetMic(it)) },
        )
    }
    if (ui.speakerSupported) {
        DetailSwitchRow(
            title = stringResource(id = R.string.binding_func_speaker),
            checked = ui.speakerEnabled,
            overriddenLabel = null,
            onOpenSettings = null,
            onCheckedChange = { onIntent(ControllerDetailIntent.SetSpeaker(it)) },
        )
    }
}

@Composable
internal fun DetailSwitchRow(
    title: String,
    checked: Boolean,
    overriddenLabel: String?,
    onOpenSettings: (() -> Unit)?,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = DishSpace.s2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = DishSize.target)
                    .toggleable(
                        value = checked,
                        onValueChange = { toggleDetailSwitchWithHaptic(it, haptics, onCheckedChange) },
                        role = Role.Switch,
                    ),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                DishText(text = title, style = DishType.detail, color = DishTheme.colors.onSurface)
                if (overriddenLabel != null && onOpenSettings == null) {
                    DishText(text = overriddenLabel, style = DishType.caption, color = DishTheme.colors.muted)
                }
            }
            Switch(checked = checked, onCheckedChange = null)
        }
        if (overriddenLabel != null && onOpenSettings != null) {
            DishTextButton(
                text = overriddenLabel,
                contentColor = DishTheme.colors.warning,
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun TrackpadPickRow(
    choices: DishList<TrackpadPick>,
    selected: TrackpadPick,
    offInSettings: Boolean,
    onPick: (TrackpadPick) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val resources = LocalResources.current
    val options =
        remember(resources, choices) {
            choices
                .map { choice ->
                    DishSegmentOption(
                        value = choice,
                        label = resources.getString(trackpadPickLabelRes(choice)),
                    )
                }.toDishSegmentOptions()
        }
    Column(modifier = Modifier.padding(vertical = DishSpace.s3)) {
        DishText(
            text = stringResource(id = R.string.binding_func_trackpads),
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        if (offInSettings) {
            DishTextButton(
                text = stringResource(id = R.string.controller_off_in_settings),
                contentColor = DishTheme.colors.warning,
                onClick = onOpenSettings,
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishSegmentedChoice(
            options = options,
            selected = selected,
            onSelect = onPick,
        )
    }
}

private fun toggleDetailSwitchWithHaptic(
    next: Boolean,
    haptics: HapticFeedback,
    onCheckedChange: (Boolean) -> Unit,
) {
    haptics.dishToggle(next)
    onCheckedChange(next)
}
