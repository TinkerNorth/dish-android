// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishResponsiveRow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

internal enum class AudioStreamRouteChoice {
    WITH_SCREEN,
    OFF,
}

internal enum class AudioLocalMuteChoice {
    ACTIVE,
    MUTED_LOCALLY,
}

@Immutable
internal data class PlayAudioStreamUi(
    val statusText: String,
    val statusTone: DishTone,
    val formatText: String,
    val captureText: String,
    val bufferText: String?,
    val burstText: String?,
    val underrunCount: Int?,
    val hostSupportsSound: Boolean,
    val routeChoice: AudioStreamRouteChoice,
    val receivingSoundStream: Boolean,
    val localMuteChoice: AudioLocalMuteChoice,
    val audioChannels: StreamAudioChannelsPreference,
    val audioChannelsCustom: Boolean,
    val soundStrategy: StreamSoundStrategyPreference,
    val soundStrategyCustom: Boolean,
    val soundStrategyLockedByHost: Boolean,
    val canSaveForGame: Boolean,
    val canSaveForPc: Boolean,
    val hasCustomAudioOverrides: Boolean,
    val statusNotice: String? = null,
)

internal class PlayAudioStreamCallbacks(
    val onSelectRoute: (AudioStreamRouteChoice) -> Unit,
    val onSelectLocalMute: (AudioLocalMuteChoice) -> Unit,
    val onSelectChannels: (StreamAudioChannelsPreference) -> Unit,
    val onResetChannels: () -> Unit,
    val onSelectSoundStrategy: (StreamSoundStrategyPreference) -> Unit,
    val onResetSoundStrategy: () -> Unit,
    val onSaveForGame: () -> Unit,
    val onSaveForPc: () -> Unit,
    val onResetAudioDefaults: () -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * Live mid-stream Satellite Audio stream overlay rendered over [PlaySurfaceActivity], matching
 * [PlayQuickSettingsOverlay] geometry and TV D-pad ergonomics while surfacing live audio health
 * and immediate-apply sound route, local mute, channel layout, and PC capture controls.
 */
@Composable
internal fun PlayAudioStreamOverlay(
    ui: PlayAudioStreamUi,
    isTelevision: Boolean,
    isHandheld: Boolean,
    callbacks: PlayAudioStreamCallbacks,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(isTelevision, isHandheld) {
        if (isTelevision || isHandheld) firstFocus.requestFocusWithRetry()
    }
    CompositionLocalProvider(LocalIsTelevision provides isTelevision) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(DishTheme.colors.scrim)
                    .onPreviewKeyEvent { event -> handleAudioOverlayBackKey(event, callbacks.onDismiss) },
        ) {
            val useTrailingDrawer = isTelevision || isHandheld || maxWidth >= AUDIO_WIDE_OVERLAY_THRESHOLD
            val dismissInteraction = remember { MutableInteractionSource() }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = dismissInteraction,
                            indication = null,
                            onClick = callbacks.onDismiss,
                        ),
            )
            val panelWidth =
                when {
                    isTelevision -> DishLayout.tvDrawerWidth
                    isHandheld -> DishLayout.handheldDrawerWidth
                    else -> DishLayout.tvDrawerWidth
                }
            val panelModifier =
                if (useTrailingDrawer) {
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(panelWidth)
                        .fillMaxHeight()
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight * AUDIO_PORTRAIT_SHEET_MAX_FRACTION)
                }
            PlayAudioStreamPanelCard(
                ui = ui,
                firstFocus = firstFocus,
                callbacks = callbacks,
                modifier = panelModifier,
            )
        }
    }
}

@Composable
private fun PlayAudioStreamPanelCard(
    ui: PlayAudioStreamUi,
    firstFocus: FocusRequester,
    callbacks: PlayAudioStreamCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val consumeClick = remember { MutableInteractionSource() }
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .padding(DishSpace.s4)
                .clip(DishShape.card)
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.surfaceFloating,
                    borderColor = colors.outline,
                ).clickable(interactionSource = consumeClick, indication = null, onClick = ::noopAudioOverlayClick)
                .focusGroup()
                .padding(DishSpace.s6),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.play_action_audio_stream),
                style = DishType.heading,
                color = colors.onSurface,
            )
            DishTextButton(
                text = stringResource(id = R.string.dish_resume),
                onClick = callbacks.onDismiss,
                modifier = Modifier.focusRequester(firstFocus),
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            if (!ui.statusNotice.isNullOrBlank()) {
                DishText(
                    text = ui.statusNotice,
                    style = DishType.buttonLabel,
                    color = colors.primary,
                )
            }
            AudioLiveStateCard(ui = ui)
            AudioRouteControl(ui = ui, onSelectRoute = callbacks.onSelectRoute)
            AudioLocalMuteControl(ui = ui, onSelectLocalMute = callbacks.onSelectLocalMute)
            AudioFormatControl(
                ui = ui,
                onSelectChannels = callbacks.onSelectChannels,
                onReset = callbacks.onResetChannels,
            )
            AudioCaptureStrategyControl(
                ui = ui,
                onSelectStrategy = callbacks.onSelectSoundStrategy,
                onReset = callbacks.onResetSoundStrategy,
            )
            AudioScopeFooter(ui = ui, callbacks = callbacks)
        }
    }
}

@Composable
private fun AudioLiveStateCard(ui: PlayAudioStreamUi) {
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
        DishEyebrow(text = stringResource(id = R.string.play_audio_state_eyebrow))
        DishCardFactRow(
            fact =
                DishFactRowUi(
                    label = stringResource(id = R.string.play_audio_status_label),
                    value = ui.statusText,
                    tone = ui.statusTone,
                ),
        )
        DishCardFactRow(
            fact =
                DishFactRowUi(
                    label = stringResource(id = R.string.play_audio_format_label),
                    value = ui.formatText,
                ),
        )
        DishCardFactRow(
            fact =
                DishFactRowUi(
                    label = stringResource(id = R.string.play_audio_capture_label),
                    value = ui.captureText,
                ),
        )
        if (ui.bufferText != null) {
            DishCardFactRow(
                fact =
                    DishFactRowUi(
                        label = stringResource(id = R.string.play_audio_buffer_label),
                        value = ui.bufferText,
                    ),
            )
        }
        if (ui.burstText != null) {
            DishCardFactRow(
                fact =
                    DishFactRowUi(
                        label = stringResource(id = R.string.play_audio_burst_label),
                        value = ui.burstText,
                    ),
            )
        }
        if (ui.underrunCount != null) {
            DishCardFactRow(
                fact =
                    DishFactRowUi(
                        label = stringResource(id = R.string.play_audio_underruns_label),
                        value = ui.underrunCount.toString(),
                        tone = if (ui.underrunCount > 0) DishTone.WARNING else DishTone.ON_SURFACE,
                    ),
            )
        }
    }
}

@Composable
private fun AudioRouteControl(
    ui: PlayAudioStreamUi,
    onSelectRoute: (AudioStreamRouteChoice) -> Unit,
) {
    val withScreen = stringResource(id = R.string.play_audio_route_with_screen)
    val off = stringResource(id = R.string.play_audio_route_off)
    val options =
        remember(withScreen, off) {
            dishSegmentOptionsOf(
                DishSegmentOption(AudioStreamRouteChoice.WITH_SCREEN, withScreen),
                DishSegmentOption(AudioStreamRouteChoice.OFF, off),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(text = stringResource(id = R.string.play_audio_route_eyebrow))
        DishSegmentedChoice(
            options = options,
            selected = ui.routeChoice,
            onSelect = onSelectRoute,
            enabled = ui.hostSupportsSound,
        )
        DishText(
            text = stringResource(id = R.string.play_audio_route_help),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun AudioLocalMuteControl(
    ui: PlayAudioStreamUi,
    onSelectLocalMute: (AudioLocalMuteChoice) -> Unit,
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
            enabled = ui.receivingSoundStream,
        )
        DishText(
            text = stringResource(id = R.string.play_audio_local_help),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun AudioFormatControl(
    ui: PlayAudioStreamUi,
    onSelectChannels: (StreamAudioChannelsPreference) -> Unit,
    onReset: () -> Unit,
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
            onReset = onReset,
        )
        DishSegmentedChoice(
            options = options,
            selected = ui.audioChannels,
            onSelect = onSelectChannels,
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
private fun AudioCaptureStrategyControl(
    ui: PlayAudioStreamUi,
    onSelectStrategy: (StreamSoundStrategyPreference) -> Unit,
    onReset: () -> Unit,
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
            onReset = onReset,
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
            onSelect = onSelectStrategy,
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
                text = stringResource(id = R.string.dish_reset_to_default),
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
private fun AudioScopeFooter(
    ui: PlayAudioStreamUi,
    callbacks: PlayAudioStreamCallbacks,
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
                    text = stringResource(id = R.string.dish_reset_to_default),
                    onClick = callbacks.onResetAudioDefaults,
                )
            }
        }
        DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
            if (ui.canSaveForGame) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_save_for_this_game),
                    onClick = callbacks.onSaveForGame,
                )
            }
            if (ui.canSaveForPc) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_save_for_this_pc),
                    onClick = callbacks.onSaveForPc,
                )
            }
        }
    }
}

private fun handleAudioOverlayBackKey(
    event: KeyEvent,
    onDismiss: () -> Unit,
): Boolean {
    val isBack = event.key == Key.Back || event.key == Key.Escape || event.key == Key.ButtonB
    if (!isBack || event.type != KeyEventType.KeyDown) return false
    onDismiss()
    return true
}

private fun noopAudioOverlayClick() = Unit

private val AUDIO_WIDE_OVERLAY_THRESHOLD = 600.dp
private const val AUDIO_PORTRAIT_SHEET_MAX_FRACTION = 0.78f
