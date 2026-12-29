// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main.overlay

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayControlsChromeModel
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.VideoStreamOverride
import com.tinkernorth.dish.core.model.mergeStreamDomainOverrides
import com.tinkernorth.dish.core.model.toVideoConfig
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.screen.formatPanelAutoSummary
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.AudioLocalMuteChoice
import com.tinkernorth.dish.ui.main.AudioStreamRouteChoice
import com.tinkernorth.dish.ui.main.PlayAudioRouteCallbacks
import com.tinkernorth.dish.ui.main.PlayAudioScopeCallbacks
import com.tinkernorth.dish.ui.main.PlayAudioSettingCallbacks
import com.tinkernorth.dish.ui.main.PlayAudioStreamCallbacks
import com.tinkernorth.dish.ui.main.PlayControlsChromeCallbacks
import com.tinkernorth.dish.ui.main.PlayControlsChromeState
import com.tinkernorth.dish.ui.main.PlayStickyModifiersUi
import com.tinkernorth.dish.ui.main.PlaySurfaceViewModel
import com.tinkernorth.dish.ui.screens.PlayDestinationSheetUi
import com.tinkernorth.dish.ui.screens.StreamRosterUi
import com.tinkernorth.dish.ui.screens.StreamSettingsEditorUi

/**
 * Dedicated `ui.main.overlay` Compose-only state types verified by `:app:verifyComposeMetrics`
 * (ERR-R4-20): every type here is `@Immutable` / `stable class` with 0 unstable parameters.
 */
@Immutable
sealed interface PlaySurfaceOverlayPanel {
    @Immutable
    data object None : PlaySurfaceOverlayPanel

    @Immutable
    data class VideoStream(
        val hasParent: Boolean,
    ) : PlaySurfaceOverlayPanel

    @Immutable
    data class AudioStream(
        val hasParent: Boolean,
    ) : PlaySurfaceOverlayPanel

    @Immutable
    data object MoveScreen : PlaySurfaceOverlayPanel

    @Immutable
    data object ViewersRoster : PlaySurfaceOverlayPanel
}

@Immutable
data class PlayTelemetryHudSnapshot(
    val mode: PlayTelemetryHudMode = PlayTelemetryHudMode.OFF,
    val formattedText: String? = null,
)

@Immutable
internal data class PlaySessionMeta(
    val connectionId: String = "",
    val isMoonlight: Boolean = false,
    val pcName: String = "",
)

@Immutable
internal data class AudioStreamControlsUi(
    val isMoonlight: Boolean = false,
    val hostSupportsSound: Boolean = true,
    val routeChoice: AudioStreamRouteChoice = AudioStreamRouteChoice.THIS_DEVICE_ONLY,
    val localMuteChoice: AudioLocalMuteChoice = AudioLocalMuteChoice.ACTIVE,
    val audioChannels: StreamAudioChannelsPreference = StreamAudioChannelsPreference.AUTO,
    val soundStrategy: StreamSoundStrategyPreference = StreamSoundStrategyPreference.AUTO,
    val hasStagedReconnectChanges: Boolean = false,
    val statusTone: DishTone = DishTone.MUTED,
)

@Immutable
internal data class PlaySurfaceOverlayHostState(
    val isTelevision: Boolean = false,
    val activePanel: PlaySurfaceOverlayPanel = PlaySurfaceOverlayPanel.None,
    val controlsChromeVisible: Boolean = false,
    val controlsChrome: PlayControlsChromeState = PlayControlsChromeState(),
    val videoEditorUi: StreamSettingsEditorUi? = null,
    val destinationUi: PlayDestinationSheetUi? = null,
    val rosterUi: StreamRosterUi? = null,
    val prefs: PlayControlPreferences = PlayControlPreferences(),
    val activeMode: PlayControlMode = PlayControlMode.NONE,
) {
    val hasHostContent: Boolean
        get() = activePanel != PlaySurfaceOverlayPanel.None || (!isTelevision && controlsChromeVisible)
}

@Immutable
internal data class CastTargetsPollState(
    val searching: Boolean = false,
    val castBlocked: Boolean = false,
    val targets: DishList<CastTarget> = emptyDishList(),
)

@Immutable
internal class PlaySurfaceVideoPanelCallbacks(
    val onOverrideChange: (StreamSettingsOverride) -> Unit,
    val onEffectiveChange: (StreamQuickSettings) -> Unit,
    val onResetAll: () -> Unit,
    val onSaveForGame: () -> Unit,
    val onSaveForPc: () -> Unit,
)

@Immutable
internal class PlaySurfaceAudioPanelCallbacks(
    val route: PlayAudioRouteCallbacks,
    val settings: PlayAudioSettingCallbacks,
    val scope: PlayAudioScopeCallbacks,
)

@Immutable
internal class PlaySurfaceMultiStreamPanelCallbacks(
    val onSelectCastTarget: (String) -> Unit,
    val onCycleRosterPolicy: (Long, InputControlMode) -> Unit,
    val onRemoveViewer: (Long) -> Unit,
    val onTogglePanicMute: (Boolean) -> Unit,
    val onLeaveStream: () -> Unit,
)

@Immutable
internal class PlaySurfaceOverlayHostCallbacks(
    val video: PlaySurfaceVideoPanelCallbacks,
    val audio: PlaySurfaceAudioPanelCallbacks,
    val multiStream: PlaySurfaceMultiStreamPanelCallbacks,
    val controlsChrome: PlayControlsChromeCallbacks?,
    val onDismissActivePanel: () -> Unit,
)

fun overlayPanelFor(stack: PlayOverlayStackState): PlaySurfaceOverlayPanel =
    when (stack.top) {
        PlayOverlayFrame.VideoStream -> PlaySurfaceOverlayPanel.VideoStream(stack.hasParent)
        PlayOverlayFrame.AudioStream -> PlaySurfaceOverlayPanel.AudioStream(stack.hasParent)
        PlayOverlayFrame.MoveScreen -> PlaySurfaceOverlayPanel.MoveScreen
        PlayOverlayFrame.ViewersRoster -> PlaySurfaceOverlayPanel.ViewersRoster
        else -> PlaySurfaceOverlayPanel.None
    }

internal fun PlayControlsChromeModel.toChromeUiState(prefs: PlayControlPreferences): PlayControlsChromeState =
    PlayControlsChromeState(
        activeMode = activeMode,
        prefs = prefs,
        pillExpanded = pillExpanded,
        arranging = arranging,
        isZoomed = isZoomed,
        imeVisible = imeVisible,
        imeBottomPx = imeBottomPx,
        topInsetPx = topInsetPx,
        modifierState = PlayStickyModifiersUi(modifierState.ctrl, modifierState.alt, modifierState.shift, modifierState.meta),
        dragLocked = dragLocked,
        overlayOpen = overlayOpen,
    )

internal fun buildVideoEditorUi(
    context: Context,
    viewModel: PlaySurfaceViewModel,
    connectionId: String,
    appId: String?,
    panel: PanelFacts,
    liveVideo: VideoStreamOverride,
    liveAudio: AudioStreamOverride,
    notice: String?,
): StreamSettingsEditorUi {
    val combined = mergeStreamDomainOverrides(liveVideo, liveAudio)
    val resolved = viewModel.deps.streamSettings.resolve(connectionId, appId, combined, panel)
    val autoSummary =
        context.getString(
            R.string.dish_auto_resolved_s,
            formatPanelAutoSummary(panel, context.getString(R.string.dish_hdr10), context.getString(R.string.dish_sdr)),
        )
    val capabilities = viewModel.liveSettings.currentCapabilities()
    val liveNotice =
        notice
            ?: if (!capabilities.liveReconfigureSupported) {
                context.getString(R.string.dish_restart_stream_to_apply)
            } else {
                null
            }
    return StreamSettingsEditorUi(
        effective = resolved.effective,
        sparseOverride = mergeStreamDomainOverrides(liveVideo, AudioStreamOverride.EMPTY),
        autoDisplaySummary = autoSummary,
        capabilities = capabilities,
        showResetAll = !liveVideo.isEmpty || !resolved.effective.toVideoConfig().isAllAuto,
        isLiveSession = true,
        canSaveForGame = !appId.isNullOrBlank(),
        canSaveForPc = connectionId.isNotBlank(),
        statusNotice = liveNotice,
        resolvedWidth = resolved.targetWidth,
        resolvedHeight = resolved.targetHeight,
        resolvedRefreshHz = resolved.targetRefreshHz,
    )
}

internal fun toAudioOverlayCallbacks(
    callbacks: PlaySurfaceAudioPanelCallbacks,
    onDismiss: () -> Unit,
): PlayAudioStreamCallbacks =
    PlayAudioStreamCallbacks(
        route = callbacks.route,
        settings = callbacks.settings,
        scope = callbacks.scope,
        onDismiss = onDismiss,
    )

internal fun reduceCastTargetsPoll(
    previous: CastTargetsPollState,
    answer: ScreenAnswer<CastTargets>,
): CastTargetsPollState =
    when (answer) {
        is ScreenAnswer.Ok ->
            CastTargetsPollState(
                searching = false,
                castBlocked = answer.value.castBlocked,
                targets = answer.value.targets.toDishList(),
            )
        else -> previous.copy(searching = false)
    }
