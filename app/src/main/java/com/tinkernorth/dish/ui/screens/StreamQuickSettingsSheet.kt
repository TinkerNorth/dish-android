// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Per-PC 6-control Stream Quick Settings panel (D-101):
 * Resolution, Bitrate (Auto / 15 / 35 / 80 / 150 Mbps), HDR, Frame pacing, Codec, and Sound.
 * Defaults to Auto across every control so streaming works immediately with zero tuning.
 */
@Composable
fun StreamQuickSettingsPanel(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(DishSpace.s6),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.dish_stream_quality),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            if (!settings.isAllAuto) {
                DishTextButton(
                    text = stringResource(id = R.string.dish_reset_to_auto),
                    onClick = onReset,
                )
            }
        }
        QuickResolutionControl(settings, onChange)
        QuickBitrateControl(settings, onChange)
        QuickHdrControl(settings, onChange)
        QuickPacingControl(settings, onChange)
        QuickCodecControl(settings, onChange)
        QuickSoundControl(settings, onChange)
    }
}

@Composable
private fun QuickResolutionControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val options =
        remember(auto) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamResolutionPreset.AUTO, auto),
                DishSegmentOption(StreamResolutionPreset.FHD_1080, "1080p"),
                DishSegmentOption(StreamResolutionPreset.QHD_1440, "1440p"),
                DishSegmentOption(StreamResolutionPreset.UHD_4K, "4K"),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_resolution))
    DishSegmentedChoice(
        options = options,
        selected = settings.resolution,
        onSelect = { onChange(settings.copy(resolution = it)) },
    )
}

@Composable
private fun QuickBitrateControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val options =
        remember(auto) {
            dishSegmentOptionsOf(
                DishSegmentOption(STREAM_BITRATE_AUTO_MBPS, auto),
                DishSegmentOption(20, "20"),
                DishSegmentOption(50, "50"),
                DishSegmentOption(100, "100"),
                DishSegmentOption(200, "200"),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_bitrate))
    DishSegmentedChoice(
        options = options,
        selected = nearestBitratePreset(settings.bitrateMbps),
        onSelect = { onChange(settings.copy(bitrateMbps = it)) },
    )
}

@Composable
private fun QuickHdrControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val off = stringResource(id = R.string.dish_off)
    val options =
        remember(auto, off) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamHdrPreference.AUTO, auto),
                DishSegmentOption(StreamHdrPreference.OFF, off),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_hdr))
    DishSegmentedChoice(
        options = options,
        selected = settings.hdr,
        onSelect = { onChange(settings.copy(hdr = it)) },
    )
}

@Composable
private fun QuickPacingControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val lowest = stringResource(id = R.string.dish_pacing_lowest)
    val balanced = stringResource(id = R.string.dish_pacing_balanced)
    val smooth = stringResource(id = R.string.dish_pacing_smooth)
    val options =
        remember(lowest, balanced, smooth) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamFramePacing.LOWEST_LATENCY, lowest),
                DishSegmentOption(StreamFramePacing.BALANCED, balanced),
                DishSegmentOption(StreamFramePacing.SMOOTH, smooth),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_pacing))
    DishSegmentedChoice(
        options = options,
        selected = settings.pacing,
        onSelect = { onChange(settings.copy(pacing = it)) },
    )
}

@Composable
private fun QuickCodecControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val options =
        remember(auto) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamCodecPreference.AUTO, auto),
                DishSegmentOption(StreamCodecPreference.AV1, "AV1"),
                DishSegmentOption(StreamCodecPreference.HEVC, "HEVC"),
                DishSegmentOption(StreamCodecPreference.H264, "H.264"),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_codec))
    DishSegmentedChoice(
        options = options,
        selected = settings.codec,
        onSelect = { onChange(settings.copy(codec = it)) },
    )
}

@Composable
private fun QuickSoundControl(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val stereo = stringResource(id = R.string.dish_sound_stereo)
    val options =
        remember(auto, stereo) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamAudioChannelsPreference.AUTO, auto),
                DishSegmentOption(StreamAudioChannelsPreference.STEREO, stereo),
                DishSegmentOption(StreamAudioChannelsPreference.SURROUND_51, "5.1"),
                DishSegmentOption(StreamAudioChannelsPreference.SURROUND_71, "7.1"),
            )
        }
    DishEyebrow(text = stringResource(id = R.string.dish_quick_sound))
    DishSegmentedChoice(
        options = options,
        selected = settings.audioChannels,
        onSelect = { onChange(settings.copy(audioChannels = it)) },
    )
}

private fun nearestBitratePreset(mbps: Int): Int =
    when {
        mbps <= 0 -> STREAM_BITRATE_AUTO_MBPS
        mbps <= 30 -> 20
        mbps <= 75 -> 50
        mbps <= 150 -> 100
        else -> 200
    }
