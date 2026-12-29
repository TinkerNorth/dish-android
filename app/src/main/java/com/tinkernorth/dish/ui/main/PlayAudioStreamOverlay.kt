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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

internal enum class AudioStreamRouteChoice {
    THIS_DEVICE_ONLY,
    PC_SPEAKERS_ONLY,
    HERE_AND_PC,
    OFF,
}

internal enum class AudioLocalMuteChoice {
    ACTIVE,
    MUTED_LOCALLY,
}

@Immutable
internal data class PlayAudioHealthSnapshot(
    val statusText: String,
    val statusTone: DishTone,
    val formatText: String,
    val captureText: String?,
    val bufferText: String?,
    val burstText: String?,
    val underrunCount: Int?,
)

@Immutable
internal data class PlayAudioStreamUi(
    val statusText: String,
    val statusTone: DishTone,
    val formatText: String,
    val captureText: String?,
    val bufferText: String?,
    val burstText: String?,
    val underrunCount: Int?,
    val isMoonlight: Boolean,
    val hostSupportsSound: Boolean,
    val routeChoice: AudioStreamRouteChoice,
    val receivingSoundStream: Boolean,
    val localMuteChoice: AudioLocalMuteChoice,
    val audioChannels: StreamAudioChannelsPreference,
    val audioChannelsCustom: Boolean,
    val autoAudioSummary: String? = null,
    val captureMismatchBanner: String? = null,
    val soundStrategy: StreamSoundStrategyPreference,
    val soundStrategyCustom: Boolean,
    val soundStrategyLockedByHost: Boolean,
    val moveHereConfirmPrompt: String? = null,
    val hasStagedReconnectChanges: Boolean = false,
    val canSaveForGame: Boolean,
    val canSaveForPc: Boolean,
    val hasCustomAudioOverrides: Boolean,
    val statusNotice: String? = null,
)

@Immutable
internal class PlayAudioRouteCallbacks(
    val onSelectRoute: (AudioStreamRouteChoice) -> Unit,
    val onConfirmMoveSoundHere: () -> Unit,
    val onCancelMoveSoundHere: () -> Unit,
    val onSelectLocalMute: (AudioLocalMuteChoice) -> Unit,
)

@Immutable
internal class PlayAudioSettingCallbacks(
    val onSelectChannels: (StreamAudioChannelsPreference?) -> Unit,
    val onSelectSoundStrategy: (StreamSoundStrategyPreference?) -> Unit,
    val onUseVirtualSound: () -> Unit,
    val onApplyStagedChanges: () -> Unit,
    val onDiscardStagedChanges: () -> Unit,
)

@Immutable
internal class PlayAudioScopeCallbacks(
    val onSaveForGame: () -> Unit,
    val onSaveForPc: () -> Unit,
    val onResetAudioDefaults: () -> Unit,
)

@Immutable
internal class PlayAudioStreamCallbacks(
    val route: PlayAudioRouteCallbacks,
    val settings: PlayAudioSettingCallbacks,
    val scope: PlayAudioScopeCallbacks,
    val onDismiss: () -> Unit,
)

/**
 * Live mid-stream Audio stream overlay (D-110) for BOTH Satellite and Moonlight over
 * [PlaySurfaceActivity], matching [PlayQuickSettingsOverlay] dark-cinema geometry and TV D-pad ergonomics.
 */
@Composable
internal fun PlayAudioStreamOverlay(
    ui: PlayAudioStreamUi,
    isTelevision: Boolean,
    hasParent: Boolean = false,
    callbacks: PlayAudioStreamCallbacks,
    liveStateCard: (@Composable () -> Unit)? = null,
) {
    val firstFocus = remember { FocusRequester() }
    val backKeyLatch = remember { PlayOverlayBackKeyLatch() }
    LaunchedEffect(isTelevision) {
        if (isTelevision) firstFocus.requestFocusWithRetry()
    }
    CompositionLocalProvider(LocalIsTelevision provides isTelevision) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(DishTheme.colors.scrim)
                    .onPreviewKeyEvent { event -> backKeyLatch.handle(event, isTelevision, callbacks.onDismiss) },
        ) {
            val useTrailingDrawer = isTelevision || maxWidth >= AUDIO_WIDE_OVERLAY_THRESHOLD
            val dismissInteraction = remember { MutableInteractionSource() }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clickable(interactionSource = dismissInteraction, indication = null, onClick = callbacks.onDismiss),
            )
            val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val insetModifier = if (isTelevision) Modifier else Modifier.windowInsetsPadding(safeInsets)
            val panelModifier =
                if (useTrailingDrawer) {
                    Modifier
                        .align(Alignment.CenterEnd)
                        .then(insetModifier)
                        .width(DishLayout.tvDrawerWidth)
                        .fillMaxHeight()
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .then(insetModifier)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight * AUDIO_PORTRAIT_SHEET_MAX_FRACTION)
                }
            PlayAudioStreamPanelCard(
                ui = ui,
                hasParent = hasParent,
                firstFocus = firstFocus,
                callbacks = callbacks,
                liveStateCard = liveStateCard,
                modifier = panelModifier,
            )
        }
    }
}

@Composable
private fun PlayAudioStreamPanelCard(
    ui: PlayAudioStreamUi,
    hasParent: Boolean,
    firstFocus: FocusRequester,
    callbacks: PlayAudioStreamCallbacks,
    liveStateCard: (@Composable () -> Unit)?,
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
                .drawDishSurface(DishShape.card, colors.surfaceFloating, colors.outline)
                .clickable(interactionSource = consumeClick, indication = null, onClick = ::noopAudioOverlayClick)
                .focusGroup()
                .padding(DishSpace.s6),
    ) {
        AudioStreamPanelHeader(hasParent = hasParent, onDismiss = callbacks.onDismiss)
        AudioStreamPanelScrollBody(
            ui = ui,
            primaryFocus = firstFocus,
            callbacks = callbacks,
            liveStateCard = liveStateCard,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        if (ui.hasStagedReconnectChanges) {
            AudioStagedTvApplyBar(
                onApply = callbacks.settings.onApplyStagedChanges,
                onDiscard = callbacks.settings.onDiscardStagedChanges,
            )
        }
    }
}

@Composable
private fun AudioStreamPanelHeader(
    hasParent: Boolean,
    onDismiss: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishText(
            text = stringResource(R.string.play_action_audio_stream),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        DishTextButton(
            text = stringResource(if (hasParent) R.string.dish_back else R.string.dish_resume),
            onClick = onDismiss,
        )
    }
}

@Composable
private fun AudioStreamPanelScrollBody(
    ui: PlayAudioStreamUi,
    primaryFocus: FocusRequester,
    callbacks: PlayAudioStreamCallbacks,
    liveStateCard: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = modifier.verticalScroll(rememberScrollState()),
    ) {
        if (!ui.statusNotice.isNullOrBlank()) {
            DishText(text = ui.statusNotice, style = DishType.buttonLabel, color = colors.primary)
        }
        if (!ui.captureMismatchBanner.isNullOrBlank()) {
            AudioCaptureMismatchBanner(
                bannerText = ui.captureMismatchBanner,
                canSwitchVirtual = !ui.isMoonlight && !ui.soundStrategyLockedByHost,
                onUseVirtualSound = callbacks.settings.onUseVirtualSound,
            )
        }
        if (!ui.moveHereConfirmPrompt.isNullOrBlank()) {
            AudioMoveHereConfirmBanner(
                promptText = ui.moveHereConfirmPrompt,
                onConfirm = callbacks.route.onConfirmMoveSoundHere,
                onCancel = callbacks.route.onCancelMoveSoundHere,
            )
        }
        if (liveStateCard != null) {
            liveStateCard()
        } else {
            AudioLiveStateCard(health = ui.toHealthSnapshot())
        }
        if (ui.isMoonlight) {
            DishText(
                text = stringResource(id = R.string.dish_moonlight_sound_routing_note),
                style = DishType.caption,
                color = colors.muted,
            )
        } else {
            AudioRouteControl(
                ui = ui,
                onSelectRoute = callbacks.route.onSelectRoute,
                modifier = Modifier.focusRequester(primaryFocus),
            )
        }
        AudioLocalMuteControl(
            ui = ui,
            onSelectLocalMute = callbacks.route.onSelectLocalMute,
            modifier = if (ui.isMoonlight) Modifier.focusRequester(primaryFocus) else Modifier,
        )
        AudioFormatControl(ui = ui, onSelectChannels = callbacks.settings.onSelectChannels)
        if (!ui.isMoonlight) {
            AudioCaptureStrategyControl(ui = ui, onSelectStrategy = callbacks.settings.onSelectSoundStrategy)
        }
        AudioScopeFooter(ui = ui, callbacks = callbacks.scope)
    }
}

@Composable
internal fun AudioLiveStateCard(health: PlayAudioHealthSnapshot) {
    val colors = DishTheme.colors
    val facts =
        listOfNotNull(
            DishFactRowUi(stringResource(R.string.play_audio_status_label), health.statusText, health.statusTone),
            DishFactRowUi(stringResource(R.string.play_audio_format_label), health.formatText),
            health.captureText?.let { DishFactRowUi(stringResource(R.string.play_audio_capture_label), it) },
            health.bufferText?.let { DishFactRowUi(stringResource(R.string.play_audio_buffer_label), it) },
            health.burstText?.let { DishFactRowUi(stringResource(R.string.play_audio_burst_label), it) },
            health.underrunCount?.let { count ->
                DishFactRowUi(
                    stringResource(R.string.play_audio_underruns_label),
                    count.toString(),
                    if (count > 0) DishTone.WARNING else DishTone.ON_SURFACE,
                )
            },
        )
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .drawDishSurface(DishShape.control, colors.surfaceDim, colors.outlineSubtle)
                .padding(DishSpace.s4),
    ) {
        DishEyebrow(text = stringResource(id = R.string.play_audio_state_eyebrow))
        facts.forEach { fact -> DishCardFactRow(fact = fact) }
    }
}

private fun PlayAudioStreamUi.toHealthSnapshot(): PlayAudioHealthSnapshot =
    PlayAudioHealthSnapshot(
        statusText = statusText,
        statusTone = statusTone,
        formatText = formatText,
        captureText = captureText,
        bufferText = bufferText,
        burstText = burstText,
        underrunCount = underrunCount,
    )

private fun noopAudioOverlayClick() = Unit

private val AUDIO_WIDE_OVERLAY_THRESHOLD = 600.dp
private const val AUDIO_PORTRAIT_SHEET_MAX_FRACTION = 0.78f
