// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingKnob
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.theme.DishSpace

@Composable
internal fun AudioKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val stereo = stringResource(id = R.string.dish_stereo)
    val options =
        remember(auto, stereo) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamAudioChannelsPreference.AUTO, auto),
                DishSegmentOption(StreamAudioChannelsPreference.STEREO, stereo),
                DishSegmentOption(StreamAudioChannelsPreference.SURROUND_51, "5.1"),
                DishSegmentOption(StreamAudioChannelsPreference.SURROUND_71, "7.1"),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_sound_format), StreamSettingKnob.AUDIO_CHANNELS, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = ui.effective.audioChannels,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(audioChannels = it) }, { copy(audioChannels = it) })
            },
        )
    }
}

@Composable
internal fun SoundStrategyKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val virtual = stringResource(id = R.string.play_audio_capture_virtual)
    val shared = stringResource(id = R.string.play_audio_capture_shared)
    val options =
        remember(auto, virtual, shared) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamSoundStrategyPreference.AUTO, auto),
                DishSegmentOption(StreamSoundStrategyPreference.VIRTUAL, virtual),
                DishSegmentOption(StreamSoundStrategyPreference.SHARED, shared),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.play_audio_capture_eyebrow), StreamSettingKnob.SOUND_STRATEGY, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = ui.effective.soundStrategy,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(soundStrategy = it) }, { copy(soundStrategy = it) })
            },
        )
    }
}
