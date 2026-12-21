// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.dishSliderStepHaptic
import com.tinkernorth.dish.ui.main.padSkinNameRes
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import java.util.Locale
import kotlin.math.roundToInt

/**
 * On-screen controller ONLY settings moved out of Settings §5 (D-88):
 * Pad skin (`Auto` + 5 skins), `PadArrange`, and `Show pad title bar`.
 */
@Composable
internal fun ControllerOnScreenPadCard(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    val autoLabel = stringResource(id = R.string.controller_detail_pad_skin_auto)
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_detail_onscreen_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishText(
            text = stringResource(id = R.string.controller_detail_pad_skin_title),
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        DishText(
            text = stringResource(id = R.string.controller_detail_pad_skin_body),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DishWrapRow(
            horizontalSpacing = DishSpace.s2,
            verticalSpacing = DishSpace.s2,
            modifier = Modifier.selectableGroup(),
        ) {
            FilterChip(
                selected = ui.padSkinOverride == null,
                onClick = { onIntent(ControllerDetailIntent.SetPadSkin(null)) },
                label = { DishSlotText(text = autoLabel) },
            )
            GamepadSkin.entries.forEach { skin ->
                FilterChip(
                    selected = ui.padSkinOverride == skin,
                    onClick = { onIntent(ControllerDetailIntent.SetPadSkin(skin)) },
                    label = { DishSlotText(text = stringResource(id = padSkinNameRes(skin))) },
                )
            }
        }
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishSecondaryButton(
            text = stringResource(id = R.string.pad_arrange_title),
            onClick = { onIntent(ControllerDetailIntent.OpenPadArrange) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(DishSpace.s3))
        DetailSwitchRow(
            title = stringResource(id = R.string.settings_pad_title_bar_title),
            checked = ui.padTitleBarShown,
            overriddenLabel = stringResource(id = R.string.settings_pad_title_bar_body),
            onOpenSettings = null,
            onCheckedChange = { onIntent(ControllerDetailIntent.SetPadTitleBar(it)) },
        )
    }
}

@Composable
internal fun ControllerCapabilitiesCard(ui: ControllerDetailUi) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_detail_capabilities_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        if (ui.capabilityGlyphs.isEmpty()) {
            DishText(
                text = ui.supportsFallbackText.ifBlank { stringResource(id = R.string.dish_sticks_buttons) },
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        } else {
            DishWrapRow(
                horizontalSpacing = DishSpace.s3,
                verticalSpacing = DishSpace.s3,
                modifier = Modifier.fillMaxWidth(),
            ) {
                ui.capabilityGlyphs.forEach { cap ->
                    DishCapabilityChip(label = cap.label, tone = DishTone.PRIMARY)
                }
            }
        }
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
