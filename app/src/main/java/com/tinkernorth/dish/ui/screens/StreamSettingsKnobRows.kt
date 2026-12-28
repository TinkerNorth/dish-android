// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import com.tinkernorth.dish.core.model.STREAM_REFRESH_AUTO_HZ
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamChromaPreference
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamDisplayStrategyPreference
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.StreamSettingKnob
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun ResolutionKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val res720p = stringResource(id = R.string.dish_resolution_720p)
    val res1080p = stringResource(id = R.string.dish_resolution_1080p)
    val res1440p = stringResource(id = R.string.dish_resolution_1440p)
    val res4k = stringResource(id = R.string.dish_resolution_4k)
    val nativeLabel = stringResource(id = R.string.dish_native)
    val options =
        remember(auto, res720p, res1080p, res1440p, res4k, nativeLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamResolutionPreset.AUTO, auto),
                DishSegmentOption(StreamResolutionPreset.HD_720, res720p),
                DishSegmentOption(StreamResolutionPreset.FHD_1080, res1080p),
                DishSegmentOption(StreamResolutionPreset.QHD_1440, res1440p),
                DishSegmentOption(StreamResolutionPreset.UHD_4K, res4k),
                DishSegmentOption(StreamResolutionPreset.NATIVE, nativeLabel),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_resolution), StreamSettingKnob.RESOLUTION, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = ui.effective.resolution,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(resolution = it) }, { copy(resolution = it) })
            },
        )
    }
}

@Composable
internal fun RefreshRateKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val presets = ui.capabilities.supportedRefreshPresetsHz
    val options =
        remember(auto, presets) {
            presets
                .map { hz ->
                    DishSegmentOption(hz, if (hz == STREAM_REFRESH_AUTO_HZ) auto else "$hz Hz")
                }.toDishSegmentOptions()
        }
    val selected =
        if (ui.effective.refreshRateHz in presets) ui.effective.refreshRateHz else STREAM_REFRESH_AUTO_HZ
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_refresh_rate), StreamSettingKnob.REFRESH_RATE, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = selected,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(refreshRateHz = it) }, { copy(refreshRateHz = it) })
            },
        )
    }
}

@Composable
internal fun HdrKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val on = stringResource(id = R.string.dish_on_hdr10)
    val off = stringResource(id = R.string.dish_off_sdr)
    val enabled = ui.capabilities.hdrSupported
    val options =
        remember(auto, on, off, enabled) {
            if (enabled) {
                dishSegmentOptionsOf(
                    DishSegmentOption(StreamHdrPreference.AUTO, auto),
                    DishSegmentOption(StreamHdrPreference.ON, on),
                    DishSegmentOption(StreamHdrPreference.OFF, off),
                )
            } else {
                dishSegmentOptionsOf(
                    DishSegmentOption(StreamHdrPreference.AUTO, auto),
                    DishSegmentOption(StreamHdrPreference.OFF, off),
                )
            }
        }
    val disabledNote = if (!enabled) stringResource(id = R.string.dish_not_supported_on_this_pc) else null
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_hdr), StreamSettingKnob.HDR, ui, onOverrideChange, disabledNote)
        DishSegmentedChoice(
            options = options,
            selected = if (!enabled && ui.effective.hdr == StreamHdrPreference.ON) StreamHdrPreference.AUTO else ui.effective.hdr,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(hdr = it) }, { copy(hdr = it) })
            },
            enabled = enabled,
        )
    }
}

@Composable
internal fun BitrateKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    var guideExpanded by rememberSaveable { mutableStateOf(false) }
    val options =
        remember(auto) {
            STREAM_BITRATE_PRESETS_MBPS
                .map { mbps ->
                    DishSegmentOption(mbps, if (mbps == STREAM_BITRATE_AUTO_MBPS) auto else "$mbps")
                }.toDishSegmentOptions()
        }
    val selectedPreset = nearestStreamBitratePreset(ui.effective.bitrateMbps)
    val explanation = bitrateExplanationText(ui)
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_quick_bitrate), StreamSettingKnob.BITRATE, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = selectedPreset,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(bitrateMbps = it) }, { copy(bitrateMbps = it) })
            },
        )
        BitrateExplanationPanel(
            explanation = explanation,
            guideExpanded = guideExpanded,
            isMoonlight = ui.capabilities.isMoonlight,
            onToggleGuide = { guideExpanded = !guideExpanded },
        )
    }
}

@Composable
private fun bitrateExplanationText(ui: StreamSettingsEditorUi): String {
    val mbps = ui.effective.bitrateMbps
    if (ui.capabilities.isMoonlight) {
        return if (mbps <= STREAM_BITRATE_AUTO_MBPS) {
            stringResource(id = R.string.stream_bitrate_explain_auto_moonlight)
        } else {
            stringResource(id = R.string.stream_bitrate_explain_moonlight_manual, mbps)
        }
    }
    if (mbps <= STREAM_BITRATE_AUTO_MBPS) {
        val est =
            estimateSatelliteAutoBitrateRange(
                width = ui.resolvedWidth,
                height = ui.resolvedHeight,
                fps = ui.resolvedRefreshHz,
                codec = ui.effective.codec,
                av1Supported = ui.capabilities.av1Supported,
                hevcSupported = ui.capabilities.hevcSupported,
            )
        return stringResource(
            id = R.string.stream_bitrate_explain_auto_satellite,
            est.ceilingMbps,
            est.startMbps,
            est.width,
            est.height,
            est.fps,
        )
    }
    val presetRes =
        when (mbps) {
            10 -> R.string.stream_bitrate_explain_cap_10
            20 -> R.string.stream_bitrate_explain_cap_20
            35 -> R.string.stream_bitrate_explain_cap_35
            50 -> R.string.stream_bitrate_explain_cap_50
            80 -> R.string.stream_bitrate_explain_cap_80
            120 -> R.string.stream_bitrate_explain_cap_120
            160 -> R.string.stream_bitrate_explain_cap_160
            250 -> R.string.stream_bitrate_explain_cap_250
            else -> null
        }
    return if (presetRes != null) {
        stringResource(id = presetRes)
    } else {
        stringResource(id = R.string.stream_bitrate_explain_cap_custom, mbps)
    }
}

@Composable
private fun BitrateExplanationPanel(
    explanation: String,
    guideExpanded: Boolean,
    isMoonlight: Boolean,
    onToggleGuide: () -> Unit,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.surfaceDim,
                    borderColor = colors.outlineSubtle,
                ).padding(DishSpace.s4),
    ) {
        DishText(
            text = explanation,
            style = DishType.detail,
            color = colors.onSurface,
        )
        if (!isMoonlight) {
            DishTextButton(
                text =
                    stringResource(
                        id = if (guideExpanded) R.string.stream_bitrate_guide_hide else R.string.stream_bitrate_guide_show,
                    ),
                onClick = onToggleGuide,
            )
            if (guideExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
                    DishText(
                        text = stringResource(id = R.string.stream_bitrate_guide_auto),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                    DishText(
                        text = stringResource(id = R.string.stream_bitrate_guide_low),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                    DishText(
                        text = stringResource(id = R.string.stream_bitrate_guide_mid),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                    DishText(
                        text = stringResource(id = R.string.stream_bitrate_guide_high),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                    DishText(
                        text = stringResource(id = R.string.stream_bitrate_guide_ultra),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PacingKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val lowest = stringResource(id = R.string.dish_pacing_lowest)
    val balanced = stringResource(id = R.string.dish_pacing_balanced)
    val smooth = stringResource(id = R.string.dish_pacing_smooth)
    val allowed = ui.capabilities.supportedPacingModes
    val options =
        remember(lowest, balanced, smooth, allowed) {
            allowed
                .map { mode ->
                    val label =
                        when (mode) {
                            StreamFramePacing.LOWEST_LATENCY -> lowest
                            StreamFramePacing.BALANCED -> balanced
                            StreamFramePacing.SMOOTH -> smooth
                        }
                    DishSegmentOption(mode, label)
                }.toDishSegmentOptions()
        }
    val selected = if (ui.effective.pacing in allowed) ui.effective.pacing else allowed.first()
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_frame_pacing), StreamSettingKnob.PACING, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = selected,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(pacing = it) }, { copy(pacing = it) })
            },
        )
    }
}

@Composable
internal fun CodecKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val pyrowave = stringResource(id = R.string.dish_pyrowave)
    val caps = ui.capabilities
    val options =
        remember(auto, pyrowave, caps.av1Supported, caps.hevcSupported, caps.pyrowaveSupported) {
            buildList {
                add(DishSegmentOption(StreamCodecPreference.AUTO, auto))
                if (caps.av1Supported) add(DishSegmentOption(StreamCodecPreference.AV1, "AV1"))
                if (caps.hevcSupported) add(DishSegmentOption(StreamCodecPreference.HEVC, "HEVC"))
                add(DishSegmentOption(StreamCodecPreference.H264, "H.264"))
                if (caps.pyrowaveSupported) add(DishSegmentOption(StreamCodecPreference.PYROWAVE, pyrowave))
            }.toDishSegmentOptions()
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_codec), StreamSettingKnob.CODEC, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = ui.effective.codec,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(codec = it) }, { copy(codec = it) })
            },
        )
    }
}

@Composable
internal fun ChromaKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val standard = stringResource(id = R.string.dish_chroma_420)
    val full = stringResource(id = R.string.dish_chroma_444)
    val supported = ui.capabilities.chroma444Supported
    val options =
        remember(standard, full) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamChromaPreference.YUV_420, standard),
                DishSegmentOption(StreamChromaPreference.YUV_444, full),
            )
        }
    val disabledNote = if (!supported) stringResource(id = R.string.dish_not_supported_on_this_pc) else null
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_color), StreamSettingKnob.CHROMA, ui, onOverrideChange, disabledNote)
        DishSegmentedChoice(
            options = options,
            selected = if (!supported) StreamChromaPreference.YUV_420 else ui.effective.chroma,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(chroma = it) }, { copy(chroma = it) })
            },
            enabled = supported,
        )
    }
}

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
internal fun DisplayStrategyKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val virtual = stringResource(id = R.string.dish_virtual_display)
    val physical = stringResource(id = R.string.dish_physical_monitor)
    val virtualSupported = ui.capabilities.virtualDisplaySupported
    val options =
        remember(auto, virtual, physical, virtualSupported) {
            if (virtualSupported) {
                dishSegmentOptionsOf(
                    DishSegmentOption(StreamDisplayStrategyPreference.AUTO, auto),
                    DishSegmentOption(StreamDisplayStrategyPreference.VIRTUAL, virtual),
                    DishSegmentOption(StreamDisplayStrategyPreference.PHYSICAL, physical),
                )
            } else {
                dishSegmentOptionsOf(
                    DishSegmentOption(StreamDisplayStrategyPreference.AUTO, auto),
                    DishSegmentOption(StreamDisplayStrategyPreference.PHYSICAL, physical),
                )
            }
        }
    val disabledNote = if (!virtualSupported) stringResource(id = R.string.dish_not_supported_on_this_pc) else null
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(
            label = stringResource(id = R.string.dish_display_strategy),
            knob = StreamSettingKnob.DISPLAY_STRATEGY,
            ui = ui,
            onOverrideChange = onOverrideChange,
            disabledNote = disabledNote,
        )
        DishSegmentedChoice(
            options = options,
            selected =
                if (!virtualSupported && ui.effective.displayStrategy == StreamDisplayStrategyPreference.VIRTUAL) {
                    StreamDisplayStrategyPreference.AUTO
                } else {
                    ui.effective.displayStrategy
                },
            onSelect = {
                applyStreamKnobEdit(
                    ui,
                    onEffectiveChange,
                    onOverrideChange,
                    { copy(displayStrategy = it) },
                    { copy(displayStrategy = it) },
                )
            },
        )
    }
}

@Composable
internal fun SessionModeKnobRow(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
) {
    val auto = stringResource(id = R.string.dish_auto)
    val game = stringResource(id = R.string.dish_game_short)
    val desktop = stringResource(id = R.string.dish_desktop)
    val options =
        remember(auto, game, desktop) {
            dishSegmentOptionsOf(
                DishSegmentOption(StreamSessionModePreference.AUTO, auto),
                DishSegmentOption(StreamSessionModePreference.GAME, game),
                DishSegmentOption(StreamSessionModePreference.DESKTOP, desktop),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        KnobLabelRow(stringResource(id = R.string.dish_session_mode), StreamSettingKnob.SESSION_MODE, ui, onOverrideChange)
        DishSegmentedChoice(
            options = options,
            selected = ui.effective.sessionMode,
            onSelect = {
                applyStreamKnobEdit(ui, onEffectiveChange, onOverrideChange, { copy(sessionMode = it) }, { copy(sessionMode = it) })
            },
        )
    }
}
