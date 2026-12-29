// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishResponsiveRow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun AudioCaptureMismatchBanner(
    bannerText: String,
    canSwitchVirtual: Boolean,
    onUseVirtualSound: () -> Unit,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .drawDishSurface(DishShape.control, colors.warningFill, colors.warning)
                .padding(DishSpace.s4),
    ) {
        DishText(text = bannerText, style = DishType.detail, color = colors.onSurface)
        if (canSwitchVirtual) {
            DishTonalButton(
                text = stringResource(id = R.string.dish_use_virtual_sound),
                onClick = onUseVirtualSound,
            )
        }
    }
}

@Composable
internal fun AudioMoveHereConfirmBanner(
    promptText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .drawDishSurface(DishShape.control, colors.surfaceDim, colors.primary)
                .padding(DishSpace.s4),
    ) {
        DishText(text = promptText, style = DishType.detail, color = colors.onSurface)
        DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
            DishPrimaryButton(text = stringResource(id = R.string.dish_sound_here), onClick = onConfirm)
            DishSecondaryButton(text = stringResource(id = R.string.dish_cancel), onClick = onCancel)
        }
    }
}

@Composable
internal fun AudioRouteControl(
    ui: PlayAudioStreamUi,
    onSelectRoute: (AudioStreamRouteChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val deviceOnly = stringResource(id = R.string.dish_audio_route_this_device_only)
    val pcOnly = stringResource(id = R.string.dish_audio_route_pc_only)
    val hereAndPc = stringResource(id = R.string.dish_audio_route_here_and_pc)
    val off = stringResource(id = R.string.play_audio_route_off)
    val options =
        remember(deviceOnly, pcOnly, hereAndPc, off) {
            dishSegmentOptionsOf(
                DishSegmentOption(AudioStreamRouteChoice.THIS_DEVICE_ONLY, deviceOnly),
                DishSegmentOption(AudioStreamRouteChoice.PC_SPEAKERS_ONLY, pcOnly),
                DishSegmentOption(AudioStreamRouteChoice.HERE_AND_PC, hereAndPc),
                DishSegmentOption(AudioStreamRouteChoice.OFF, off),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(text = stringResource(id = R.string.dish_where_sound_plays))
        DishSegmentedChoice(
            options = options,
            selected = ui.routeChoice,
            onSelect = onSelectRoute,
            enabled = ui.hostSupportsSound,
            modifier = modifier,
        )
        DishText(
            text = stringResource(id = R.string.play_audio_route_help),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
internal fun AudioLocalMuteControl(
    ui: PlayAudioStreamUi,
    onSelectLocalMute: (AudioLocalMuteChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = stringResource(id = R.string.play_audio_local_active)
    val muted = stringResource(id = R.string.play_audio_local_muted)
    val options =
        remember(active, muted) {
            dishSegmentOptionsOf(
                DishSegmentOption(AudioLocalMuteChoice.ACTIVE, active),
                DishSegmentOption(AudioLocalMuteChoice.MUTED_LOCALLY, muted),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(text = stringResource(id = R.string.play_audio_local_eyebrow))
        DishSegmentedChoice(
            options = options,
            selected = ui.localMuteChoice,
            onSelect = onSelectLocalMute,
            enabled = ui.receivingSoundStream || ui.isMoonlight,
            modifier = modifier,
        )
        DishText(
            text = stringResource(id = R.string.play_audio_local_help),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
internal fun AudioFormatControl(
    ui: PlayAudioStreamUi,
    onSelectChannels: (StreamAudioChannelsPreference?) -> Unit,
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
        AudioKnobHeader(
            label = stringResource(id = R.string.dish_sound_format),
            isCustom = ui.audioChannelsCustom,
            onReset = { onSelectChannels(null) },
        )
        if (!ui.autoAudioSummary.isNullOrBlank()) {
            DishText(
                text = ui.autoAudioSummary,
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
        DishSegmentedChoice(
            options = options,
            selected = ui.audioChannels,
            onSelect = { onSelectChannels(it) },
            enabled = ui.hostSupportsSound,
        )
        DishText(
            text = stringResource(id = R.string.play_audio_format_help),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
internal fun AudioCaptureStrategyControl(
    ui: PlayAudioStreamUi,
    onSelectStrategy: (StreamSoundStrategyPreference?) -> Unit,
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
    val helpRes =
        when (ui.soundStrategy) {
            StreamSoundStrategyPreference.AUTO -> R.string.play_audio_capture_help_auto
            StreamSoundStrategyPreference.VIRTUAL -> R.string.play_audio_capture_help_virtual
            StreamSoundStrategyPreference.SHARED -> R.string.play_audio_capture_help_shared
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        AudioKnobHeader(
            label = stringResource(id = R.string.play_audio_capture_eyebrow),
            isCustom = ui.soundStrategyCustom,
            onReset = { onSelectStrategy(null) },
        )
        if (ui.soundStrategyLockedByHost) {
            DishText(
                text = stringResource(id = R.string.play_audio_capture_locked),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
        DishSegmentedChoice(
            options = options,
            selected = ui.soundStrategy,
            onSelect = { onSelectStrategy(it) },
            enabled = ui.hostSupportsSound && !ui.soundStrategyLockedByHost,
        )
        DishText(
            text = stringResource(id = helpRes),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
internal fun AudioStagedTvApplyBar(
    onApply: () -> Unit,
    onDiscard: () -> Unit,
) {
    DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
        DishPrimaryButton(text = stringResource(id = R.string.dish_apply_changes), onClick = onApply)
        DishSecondaryButton(text = stringResource(id = R.string.dish_discard), onClick = onDiscard)
    }
}

@Composable
private fun AudioKnobHeader(
    label: String,
    isCustom: Boolean,
    onReset: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishEyebrow(text = label)
        if (isCustom) {
            DishTextButton(
                text = stringResource(id = R.string.dish_reset_audio_to_default),
                onClick = onReset,
            )
        } else {
            DishText(
                text = stringResource(id = R.string.dish_default),
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
internal fun AudioScopeFooter(
    ui: PlayAudioStreamUi,
    callbacks: PlayAudioScopeCallbacks,
) {
    if (!ui.canSaveForGame && !ui.canSaveForPc && !ui.hasCustomAudioOverrides) return
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.dish_this_session),
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
            if (ui.hasCustomAudioOverrides) {
                DishTextButton(
                    text = stringResource(id = R.string.dish_reset_audio_to_default),
                    onClick = callbacks.onResetAudioDefaults,
                )
            }
        }
        DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
            if (ui.canSaveForGame) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_save_audio_for_this_game),
                    onClick = callbacks.onSaveForGame,
                )
            }
            if (ui.canSaveForPc) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_save_audio_for_this_pc),
                    onClick = callbacks.onSaveForPc,
                )
            }
        }
    }
}
