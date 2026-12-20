// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.tinkernorth.dish.R
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.ui.common.trackpadPickLabelRes
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishSliderStepHaptic
import com.tinkernorth.dish.ui.kit.dishToggle
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun ControllerTogglesCard(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_toggles_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        ControllerCoreToggles(ui = ui, onIntent = onIntent)
        ControllerAudioToggles(ui = ui, onIntent = onIntent)
    }
}

@Composable
private fun ControllerCoreToggles(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (ui.motionAvailable) {
        DetailSwitchRow(
            title = stringResource(id = R.string.dish_motion),
            checked = ui.motionEnabled,
            overriddenLabel = if (ui.motionOffInSettings) stringResource(id = R.string.controller_off_in_settings) else null,
            onOpenSettings = { onIntent(ControllerDetailIntent.OpenSettingsForwardedFeatures) },
            onCheckedChange = { onIntent(ControllerDetailIntent.SetMotion(it)) },
        )
    }
    if (ui.rumbleAvailable) {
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
private fun ControllerAudioToggles(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (ui.micAvailable) {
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
    if (ui.speakerAvailable) {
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
private fun DetailSwitchRow(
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

@Composable
internal fun ControllerTuningCard(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishEyebrow(text = stringResource(id = R.string.controller_tuning_eyebrow), modifier = Modifier.weight(1f))
            DishTextButton(
                text = stringResource(id = R.string.action_reset_all),
                onClick = { onIntent(ControllerDetailIntent.ResetDeadzones) },
            )
        }
        DeadzoneSliderRow(
            slotId = ui.slotId,
            label = stringResource(id = R.string.controller_deadzone_left),
            value = ui.leftDeadzone,
            onChange = { next -> onIntent(ControllerDetailIntent.SetDeadzones(next, ui.rightDeadzone)) },
        )
        DeadzoneSliderRow(
            slotId = ui.slotId,
            label = stringResource(id = R.string.controller_deadzone_right),
            value = ui.rightDeadzone,
            onChange = { next -> onIntent(ControllerDetailIntent.SetDeadzones(ui.leftDeadzone, next)) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        val remapLabel =
            if (ui.remapOverrideCount > 0) {
                pluralStringResource(
                    id = R.plurals.controller_remap_button_count,
                    count = ui.remapOverrideCount,
                    ui.remapOverrideCount,
                )
            } else {
                stringResource(id = R.string.controller_remap_title)
            }
        DishSecondaryButton(
            text = remapLabel,
            onClick = { onIntent(ControllerDetailIntent.OpenButtonRemap) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DeadzoneSliderRow(
    slotId: String,
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val clampedValue = value.coerceIn(StickDeadzones.MIN_DEADZONE, StickDeadzones.MAX_DEADZONE)
    var dragValue by remember(slotId) { mutableFloatStateOf(Float.NaN) }
    var lastHapticPercent by remember(slotId) { mutableIntStateOf((clampedValue * PERCENT_SCALE).roundToInt()) }
    LaunchedEffect(slotId, clampedValue) {
        dragValue = Float.NaN
        lastHapticPercent = (clampedValue * PERCENT_SCALE).roundToInt()
    }
    val displayValue = if (dragValue.isNaN()) clampedValue else dragValue
    val sliderState =
        remember(slotId) {
            SliderState(
                value = displayValue,
                trackRange = StickDeadzones.MIN_DEADZONE..StickDeadzones.MAX_DEADZONE,
            )
        }
    sliderState.value = displayValue
    val pct = (displayValue * PERCENT_SCALE).roundToInt()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(text = label, style = DishType.detail, color = DishTheme.colors.onSurface)
            DishText(
                text = String.format(Locale.ROOT, "%d%%", pct),
                style = DishType.monoDetail,
                color = DishTheme.colors.muted,
            )
        }
        Slider(
            state = sliderState,
            onValueChange = { next ->
                updateDeadzoneDrag(
                    nextValue = next,
                    previousPercent = lastHapticPercent,
                    haptics = haptics,
                    onSetDrag = { dragValue = it },
                    onSetPercent = { lastHapticPercent = it },
                )
            },
            onValueChangeFinished = { commitDeadzoneDrag(dragValue, clampedValue, onChange) { dragValue = Float.NaN } },
            modifier = Modifier.semantics { contentDescription = label },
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

private fun updateDeadzoneDrag(
    nextValue: Float,
    previousPercent: Int,
    haptics: HapticFeedback,
    onSetDrag: (Float) -> Unit,
    onSetPercent: (Int) -> Unit,
) {
    val nextPercent = (nextValue * PERCENT_SCALE).roundToInt()
    dishSliderStepHaptic(previousPercent = previousPercent, nextPercent = nextPercent, haptics = haptics)
    onSetPercent(nextPercent)
    onSetDrag(nextValue)
}

private fun commitDeadzoneDrag(
    dragValue: Float,
    fallbackValue: Float,
    onChange: (Float) -> Unit,
    clearDrag: () -> Unit,
) {
    val committed = if (dragValue.isNaN()) fallbackValue else dragValue
    if (committed == fallbackValue) {
        clearDrag()
    } else {
        onChange(committed)
    }
}

private const val PERCENT_SCALE = 100f
