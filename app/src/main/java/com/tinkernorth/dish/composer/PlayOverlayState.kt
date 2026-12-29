// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode

/** Ordered action items in the D-96 translucent video-player Command Overlay (amended by D-103/D-106/v8). */
enum class PlayOverlayAction {
    RESUME,
    LEAVE_STREAM,
    CLOSE_APP,
    MOVE_SCREEN,
    VIEWERS,
    TELEMETRY,
    SOUND,
    QUALITY,
    MODE,
    CONTROLS,
}

/**
 * Protocol-neutral live stream snapshot so Moonlight streams render Compact + 14-field Full
 * Telemetry HUD, Mute/Unmute, and confirmed Close-app identically to Satellite (`AND-P0-2`).
 */
data class PlayOverlayMediaSnapshot(
    val video: StreamVideo?,
    val runningApp: ScreenApp?,
    val soundActive: Boolean,
    val audioChannels: Int = SOUND_CHANNELS,
)

/** Sound toggle presentation inside the D-96 Command Overlay. */
enum class PlaySoundActionState {
    AUDIO_STREAM,
    MUTE,
    UNMUTE,
    SOUND_HERE,
    UNAVAILABLE,
}

/** Two-stage app closing lifecycle tracked while on the Play surface (D-96). */
enum class PlayAppCloseState {
    IDLE,
    CLOSING,
    STILL_RUNNING,
}

data class PlayOverlaySpec(
    val actions: List<PlayOverlayAction>,
    val defaultFocusAction: PlayOverlayAction,
    val activeLayer: PlayLayer,
    val telemetryEnabled: Boolean,
    val soundState: PlaySoundActionState,
    val closeableApp: ScreenApp?,
    val telemetryMode: PlayTelemetryHudMode = if (telemetryEnabled) PlayTelemetryHudMode.FULL else PlayTelemetryHudMode.OFF,
)

fun playOverlayAutoHidePaused(
    pointerHovered: Boolean,
    focusPinned: Boolean,
    dialogOpen: Boolean,
    screenReaderOn: Boolean,
): Boolean = pointerHovered || focusPinned || dialogOpen || screenReaderOn

/** Protocol v8 multi-stream action visibility flags for [playOverlaySpecFor]. */
data class PlayOverlayMultiStreamFlags(
    val canMoveScreen: Boolean = false,
    val showViewers: Boolean = false,
)

/**
 * Resolves the exact D-96/D-106 Command Overlay actions and initial TV D-pad focus (`Leave stream`,
 * NEVER `Close app`). Desktop omits `Close app`; Google TV omits `Controls`.
 */
fun playOverlaySpecFor(
    layer: PlayLayer,
    screen: PcScreen?,
    hostFeatures: HostFeatureSet?,
    telemetryEnabled: Boolean,
    isTelevision: Boolean,
    telemetryMode: PlayTelemetryHudMode = if (telemetryEnabled) PlayTelemetryHudMode.FULL else PlayTelemetryHudMode.OFF,
    useAudioStreamPopup: Boolean = false,
    mediaSnapshot: PlayOverlayMediaSnapshot? = null,
    multiStream: PlayOverlayMultiStreamFlags = PlayOverlayMultiStreamFlags(),
): PlayOverlaySpec {
    val closeableApp =
        closeableAppFor(screen)
            ?: mediaSnapshot?.runningApp?.takeIf { it.kind != ScreenAppKind.DESKTOP && it.name.isNotBlank() }
    val soundState =
        when {
            useAudioStreamPopup -> PlaySoundActionState.AUDIO_STREAM
            screen == null && mediaSnapshot != null ->
                if (mediaSnapshot.soundActive) PlaySoundActionState.MUTE else PlaySoundActionState.UNMUTE
            else -> playSoundActionStateFor(screen, hostFeatures)
        }
    val actions =
        buildList {
            add(PlayOverlayAction.RESUME)
            add(PlayOverlayAction.LEAVE_STREAM)
            if (closeableApp != null) add(PlayOverlayAction.CLOSE_APP)
            if (multiStream.canMoveScreen) add(PlayOverlayAction.MOVE_SCREEN)
            if (multiStream.showViewers) add(PlayOverlayAction.VIEWERS)
            add(PlayOverlayAction.TELEMETRY)
            add(PlayOverlayAction.SOUND)
            add(PlayOverlayAction.QUALITY)
            add(PlayOverlayAction.MODE)
            if (!isTelevision) add(PlayOverlayAction.CONTROLS)
        }
    return PlayOverlaySpec(
        actions = actions,
        defaultFocusAction = PlayOverlayAction.LEAVE_STREAM,
        activeLayer = if (isTelevision) PlayLayer.NONE else layer,
        telemetryEnabled = telemetryMode != PlayTelemetryHudMode.OFF,
        soundState = soundState,
        closeableApp = closeableApp,
        telemetryMode = telemetryMode,
    )
}

fun playSoundActionStateFor(
    screen: PcScreen?,
    hostFeatures: HostFeatureSet?,
): PlaySoundActionState {
    if (hostFeatures?.sound == false) return PlaySoundActionState.UNAVAILABLE
    if (screen?.viewing?.sound == true) return PlaySoundActionState.MUTE
    val route = screen?.state?.audio?.route
    return if (route == SoundRoute.OFF) PlaySoundActionState.UNMUTE else PlaySoundActionState.SOUND_HERE
}

fun closeableAppFor(screen: PcScreen?): ScreenApp? {
    val state = screen?.state ?: return null
    val currentApp =
        state.app
            ?.id
            ?.let { id -> state.apps.firstOrNull { it.id == id } }
            ?.takeIf { it.kind != ScreenAppKind.DESKTOP }
    if (currentApp != null) return currentApp
    val fromSessions =
        state.sessions.firstNotNullOfOrNull { session ->
            session.activeAppId
                ?.let { id -> state.apps.firstOrNull { it.id == id } }
                ?.takeIf { it.kind != ScreenAppKind.DESKTOP }
        }
    if (fromSessions != null) return fromSessions
    val fallbackAllowed = state.app == null || state.multiStream?.supported == true
    return if (fallbackAllowed) state.apps.firstOrNull { it.running && it.kind != ScreenAppKind.DESKTOP } else null
}

/**
 * Quiet top-center summon handle is shown ONLY on phones and tablets when a touch layer is active
 * and the Command Overlay is closed (D-96).
 */
fun shouldShowPlaySummonHandle(
    isTelevision: Boolean,
    activeLayer: PlayLayer,
    overlayOpen: Boolean,
): Boolean = !isTelevision && activeLayer != PlayLayer.NONE && !overlayOpen
