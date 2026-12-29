// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode

internal enum class PlaySurfaceStopAction {
    KEEP_ALIVE_CONFIG_CHANGE,
    DETACH_SURFACE_TRANSIENT,
    STOP_VIEWER_AND_CLOSE,
}

/**
 * Tracks foreground/background leave transitions for [PlaySurfaceActivity] so leaving Dish via
 * Android Home / Recents (`onUserLeaveHint` -> `onStop`) stops the viewer (`video: "none"`) and
 * finishes the activity, while transient pauses (system dialogs/overlays where `onUserLeaveHint`
 * does not fire) detach only the surface and trigger display-mode/surface restore on `onStart()`.
 */
internal class PlaySurfaceLifecycleTracker {
    var userLeavingHint: Boolean = false
        private set

    var needsTransientRestoreOnStart: Boolean = false
        private set

    fun onUserLeaveHint(inPictureInPictureMode: Boolean) {
        if (!inPictureInPictureMode) {
            userLeavingHint = true
        }
    }

    fun onStart(): Boolean {
        userLeavingHint = false
        val shouldRestore = needsTransientRestoreOnStart
        needsTransientRestoreOnStart = false
        return shouldRestore
    }

    fun onResume() {
        userLeavingHint = false
    }

    fun onStop(
        isFinishing: Boolean,
        isChangingConfigurations: Boolean,
    ): PlaySurfaceStopAction {
        val action =
            when {
                isChangingConfigurations -> PlaySurfaceStopAction.KEEP_ALIVE_CONFIG_CHANGE
                isFinishing || userLeavingHint -> PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE
                else -> PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT
            }
        needsTransientRestoreOnStart = action == PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT
        return action
    }
}

internal data class PlaySurfaceRestorePlan(
    val attachHolderSurface: Boolean,
    val videoToRestore: StreamVideo?,
)

internal fun planMediaRestoreAfterTransientStop(
    surfaceClosed: Boolean,
    hasConnection: Boolean,
    currentlyAttached: Boolean,
    holderSurfaceValid: Boolean,
    currentVideo: StreamVideo?,
): PlaySurfaceRestorePlan {
    if (surfaceClosed || !hasConnection) {
        return PlaySurfaceRestorePlan(attachHolderSurface = false, videoToRestore = null)
    }
    return PlaySurfaceRestorePlan(
        attachHolderSurface = !currentlyAttached && holderSurfaceValid,
        videoToRestore = currentVideo,
    )
}

internal fun playOverlayEventForPeerOrPush(
    overlayNav: PlayOverlayStackState,
    frame: PlayOverlayFrame,
    action: PlayOverlayAction,
): PlayOverlayEvent =
    if (overlayNav.isAnyOpen && !overlayNav.isCommandOverlayActive) {
        PlayOverlayEvent.SwitchPeer(frame, action)
    } else {
        PlayOverlayEvent.PushFromCommand(frame, action)
    }

internal class PlayPillSheetActions(
    val onOpenStreamQuality: () -> Unit = ::noopPillUnit,
    val onOpenAudioStream: () -> Unit = ::noopPillUnit,
    val onOpenMoveScreen: () -> Unit = ::noopPillUnit,
    val onOpenViewers: () -> Unit = ::noopPillUnit,
    val onOpenControlsStrip: () -> Unit = ::noopPillUnit,
)

internal class PlayPillActions(
    val onLeaveStream: () -> Unit = ::noopPillUnit,
    val onSelectLayer: (PlayLayer) -> Unit = ::noopPillLayer,
    val onMuteSound: () -> Unit = ::noopPillUnit,
    val onRestoreSound: () -> Unit = ::noopPillUnit,
    val onCycleTelemetry: () -> PlayTelemetryHudMode = ::noopPillTelemetry,
    val onCloseAppConfirmed: (ScreenApp, Boolean) -> Unit = ::noopPillCloseApp,
    val onToggleSessionMode: () -> SessionMode = ::noopPillSessionMode,
    val onOverlayDismissed: () -> Unit = ::noopPillUnit,
    val sheets: PlayPillSheetActions = PlayPillSheetActions(),
)

private fun noopPillUnit() = Unit

private fun noopPillLayer(layer: PlayLayer) {
    if (layer == PlayLayer.NONE) return
}

private fun noopPillTelemetry(): PlayTelemetryHudMode = PlayTelemetryHudMode.OFF

private fun noopPillCloseApp(
    app: ScreenApp,
    force: Boolean,
) {
    if (app.id.isEmpty() && force) return
}

private fun noopPillSessionMode(): SessionMode = SessionMode.GAME
