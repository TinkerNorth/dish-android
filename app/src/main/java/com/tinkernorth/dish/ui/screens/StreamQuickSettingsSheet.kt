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
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingKnob
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishResponsiveRow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Legacy-compatible entry point rendering the full D-103 10-knob Stream Settings panel directly
 * over a concrete [StreamQuickSettings].
 */
@Composable
fun StreamQuickSettingsPanel(
    settings: StreamQuickSettings,
    onChange: (StreamQuickSettings) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    autoDisplaySummary: String = "",
) {
    val ui =
        remember(settings, autoDisplaySummary) {
            StreamSettingsEditorUi(
                effective = settings,
                autoDisplaySummary = autoDisplaySummary,
                showResetAll = !settings.isAllAuto,
            )
        }
    StreamSettingsEditorPanel(
        ui = ui,
        onEffectiveChange = onChange,
        onOverrideChange = null,
        onResetAll = onReset,
        modifier = modifier,
    )
}

/**
 * Full 10-knob D-103 Stream Settings editor supporting Tier 1 Global defaults, Tier 2 Per-PC
 * sparse overrides, Tier 3 Per-Game sparse overrides, and Tier 4 Live Session Quick Settings
 * with capability gating and promotion actions (`Save for this game`, `Save for this PC`).
 */
@Composable
fun StreamSettingsEditorPanel(
    ui: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
    onResetAll: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    scrollable: Boolean = true,
    includeAudioSection: Boolean = true,
    onSaveForGame: (() -> Unit)? = null,
    onSaveForPc: (() -> Unit)? = null,
) {
    val scrollModifier = if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier
    val resetLabelRes =
        if (!includeAudioSection && ui.isLiveSession) {
            R.string.dish_reset_video_to_default
        } else {
            R.string.dish_reset_to_default
        }
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = modifier.fillMaxWidth().then(scrollModifier),
    ) {
        StreamSettingsHeader(
            title = title ?: stringResource(id = R.string.dish_stream_quality),
            autoDisplaySummary = ui.autoDisplaySummary,
            showResetAll = ui.showResetAll,
            resetLabelRes = resetLabelRes,
            statusNotice = ui.statusNotice,
            onResetAll = onResetAll,
        )
        if (includeAudioSection) {
            DishEyebrow(text = stringResource(id = R.string.dish_video_stream))
        }
        ResolutionKnobRow(ui, onEffectiveChange, onOverrideChange)
        RefreshRateKnobRow(ui, onEffectiveChange, onOverrideChange)
        HdrKnobRow(ui, onEffectiveChange, onOverrideChange)
        BitrateKnobRow(ui, onEffectiveChange, onOverrideChange)
        PacingKnobRow(ui, onEffectiveChange, onOverrideChange)
        CodecKnobRow(ui, onEffectiveChange, onOverrideChange)
        ChromaKnobRow(ui, onEffectiveChange, onOverrideChange)
        DisplayStrategyKnobRow(ui, onEffectiveChange, onOverrideChange)
        if (ui.capabilities.sessionModeSupported) {
            SessionModeKnobRow(ui, onEffectiveChange, onOverrideChange)
        }
        if (includeAudioSection) {
            DishEyebrow(text = stringResource(id = R.string.play_action_audio_stream))
            AudioKnobRow(ui, onEffectiveChange, onOverrideChange)
            if (!ui.capabilities.isMoonlight) {
                SoundStrategyKnobRow(ui, onEffectiveChange, onOverrideChange)
            }
        }
        if (ui.isLiveSession) {
            LiveSessionScopeFooter(
                canSaveForGame = ui.canSaveForGame && onSaveForGame != null,
                canSaveForPc = ui.canSaveForPc && onSaveForPc != null,
                videoOnly = !includeAudioSection,
                onSaveForGame = onSaveForGame,
                onSaveForPc = onSaveForPc,
            )
        }
    }
}

@Composable
private fun StreamSettingsHeader(
    title: String,
    autoDisplaySummary: String,
    showResetAll: Boolean,
    resetLabelRes: Int,
    statusNotice: String?,
    onResetAll: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (title.isNotBlank()) {
                DishText(
                    text = title,
                    style = DishType.heading,
                    color = DishTheme.colors.onSurface,
                )
            }
            if (showResetAll) {
                DishTextButton(
                    text = stringResource(id = resetLabelRes),
                    onClick = onResetAll,
                )
            }
        }
        if (autoDisplaySummary.isNotBlank()) {
            DishText(
                text = autoDisplaySummary,
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
        if (!statusNotice.isNullOrBlank()) {
            DishText(
                text = statusNotice,
                style = DishType.buttonLabel,
                color = DishTheme.colors.primary,
            )
        }
    }
}

@Composable
internal fun KnobLabelRow(
    label: String,
    knob: StreamSettingKnob,
    ui: StreamSettingsEditorUi,
    onOverrideChange: ((StreamSettingsOverride) -> Unit)?,
    disabledNote: String? = null,
) {
    val sparse = ui.sparseOverride
    val isCustom = ui.isCustom(knob)
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s1), modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishEyebrow(text = label)
            if (sparse != null && onOverrideChange != null) {
                if (isCustom) {
                    DishTextButton(
                        text = stringResource(id = R.string.dish_reset_to_default),
                        onClick = { onOverrideChange(sparse.clearing(knob)) },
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
        if (!disabledNote.isNullOrBlank()) {
            DishText(
                text = disabledNote,
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
private fun LiveSessionScopeFooter(
    canSaveForGame: Boolean,
    canSaveForPc: Boolean,
    videoOnly: Boolean = false,
    onSaveForGame: (() -> Unit)?,
    onSaveForPc: (() -> Unit)?,
) {
    val saveGameRes = if (videoOnly) R.string.dish_save_video_for_this_game else R.string.dish_save_for_this_game
    val savePcRes = if (videoOnly) R.string.dish_save_video_for_this_pc else R.string.dish_save_for_this_pc
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s2),
    ) {
        DishText(
            text = stringResource(id = R.string.dish_this_session),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
            if (canSaveForGame && onSaveForGame != null) {
                DishTonalButton(
                    text = stringResource(id = saveGameRes),
                    onClick = onSaveForGame,
                )
            }
            if (canSaveForPc && onSaveForPc != null) {
                DishSecondaryButton(
                    text = stringResource(id = savePcRes),
                    onClick = onSaveForPc,
                )
            }
        }
    }
}
