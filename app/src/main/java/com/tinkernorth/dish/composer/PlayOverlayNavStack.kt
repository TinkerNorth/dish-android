// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

/**
 * Frames hosted over the live Play video surface (D-111, NAV-AND-01..08).
 * Back pops strictly one frame at a time and restores the parent Command Overlay focus target.
 */
sealed interface PlayOverlayFrame {
    data class CommandOverlay(
        val focusedAction: PlayOverlayAction = PlayOverlayAction.LEAVE_STREAM,
    ) : PlayOverlayFrame

    data object VideoStream : PlayOverlayFrame

    data object AudioStream : PlayOverlayFrame

    data object MoveScreen : PlayOverlayFrame

    data object ViewersRoster : PlayOverlayFrame

    data object ControlsQuickPill : PlayOverlayFrame

    data object PadArrange : PlayOverlayFrame

    data object SoftKeyboard : PlayOverlayFrame

    data class ConfirmCloseApp(
        val appId: String,
        val appName: String,
        val viewerCount: Int,
        val force: Boolean,
    ) : PlayOverlayFrame

    data class ConfirmReclaimSound(
        val currentDeviceLabel: String,
    ) : PlayOverlayFrame
}

data class PlayOverlayStackState(
    val frames: List<PlayOverlayFrame> = emptyList(),
) {
    val top: PlayOverlayFrame? get() = frames.lastOrNull()
    val isAnyOpen: Boolean get() = frames.isNotEmpty()
    val hasParent: Boolean get() = frames.size > 1
    val isCommandOverlayActive: Boolean get() = top is PlayOverlayFrame.CommandOverlay
    val isCommandOverlayInStack: Boolean get() = frames.any { it is PlayOverlayFrame.CommandOverlay }
    val autoHideSuspended: Boolean get() = frames.size > 1
    val commandFocusedAction: PlayOverlayAction?
        get() = frames.filterIsInstance<PlayOverlayFrame.CommandOverlay>().lastOrNull()?.focusedAction
}

sealed interface PlayOverlayEvent {
    data class OpenRoot(
        val frame: PlayOverlayFrame,
    ) : PlayOverlayEvent

    data class PushFromCommand(
        val child: PlayOverlayFrame,
        val sourceAction: PlayOverlayAction,
    ) : PlayOverlayEvent

    data class PushChild(
        val child: PlayOverlayFrame,
    ) : PlayOverlayEvent

    data class SwitchPeer(
        val peer: PlayOverlayFrame,
        val sourceAction: PlayOverlayAction? = null,
    ) : PlayOverlayEvent

    data class UpdateCommandFocus(
        val action: PlayOverlayAction,
    ) : PlayOverlayEvent

    data object BackPressed : PlayOverlayEvent

    data object DismissAll : PlayOverlayEvent

    data object AutoHideTimeout : PlayOverlayEvent
}

sealed interface PlayOverlayEffect {
    data object ResetAutoHideTimer : PlayOverlayEffect

    data object CancelAutoHideTimer : PlayOverlayEffect

    data class RestoreCommandFocus(
        val action: PlayOverlayAction,
    ) : PlayOverlayEffect

    data object ReconcilePointerCaptureAndIntercept : PlayOverlayEffect
}

data class PlayOverlayReduction(
    val state: PlayOverlayStackState,
    val effects: List<PlayOverlayEffect> = emptyList(),
)

/**
 * Pure reducer for the Play surface overlay navigation stack (D-111).
 */
fun reducePlayOverlay(
    current: PlayOverlayStackState,
    event: PlayOverlayEvent,
): PlayOverlayReduction =
    when (event) {
        is PlayOverlayEvent.OpenRoot -> reduceOpenRoot(event.frame)
        is PlayOverlayEvent.PushFromCommand -> reducePushFromCommand(current, event.child, event.sourceAction)
        is PlayOverlayEvent.PushChild -> reducePushChild(current, event.child)
        is PlayOverlayEvent.SwitchPeer -> reduceSwitchPeer(current, event.peer, event.sourceAction)
        is PlayOverlayEvent.UpdateCommandFocus -> reduceUpdateCommandFocus(current, event.action)
        PlayOverlayEvent.BackPressed -> reduceBackPressed(current)
        PlayOverlayEvent.DismissAll -> reduceDismissAll(current)
        PlayOverlayEvent.AutoHideTimeout -> reduceAutoHideTimeout(current)
    }

private fun reduceOpenRoot(frame: PlayOverlayFrame): PlayOverlayReduction {
    val effects =
        if (frame is PlayOverlayFrame.CommandOverlay) {
            listOf(
                PlayOverlayEffect.ResetAutoHideTimer,
                PlayOverlayEffect.RestoreCommandFocus(frame.focusedAction),
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            )
        } else {
            listOf(
                PlayOverlayEffect.CancelAutoHideTimer,
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            )
        }
    return PlayOverlayReduction(PlayOverlayStackState(listOf(frame)), effects)
}

private fun reducePushFromCommand(
    current: PlayOverlayStackState,
    child: PlayOverlayFrame,
    sourceAction: PlayOverlayAction,
): PlayOverlayReduction {
    val parent = PlayOverlayFrame.CommandOverlay(focusedAction = sourceAction)
    val nextFrames = listOf(parent, child)
    if (current.frames == nextFrames) return PlayOverlayReduction(current)
    return PlayOverlayReduction(
        state = PlayOverlayStackState(nextFrames),
        effects =
            listOf(
                PlayOverlayEffect.CancelAutoHideTimer,
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            ),
    )
}

private fun reducePushChild(
    current: PlayOverlayStackState,
    child: PlayOverlayFrame,
): PlayOverlayReduction {
    if (current.top == child) return PlayOverlayReduction(current)
    return PlayOverlayReduction(
        state = PlayOverlayStackState(current.frames + child),
        effects =
            listOf(
                PlayOverlayEffect.CancelAutoHideTimer,
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            ),
    )
}

private fun reduceSwitchPeer(
    current: PlayOverlayStackState,
    peer: PlayOverlayFrame,
    sourceAction: PlayOverlayAction?,
): PlayOverlayReduction {
    val nextFrames =
        when {
            current.frames.size > 1 -> {
                val base = current.frames.dropLast(1).toMutableList()
                val parent = base.lastOrNull()
                if (parent is PlayOverlayFrame.CommandOverlay && sourceAction != null) {
                    base[base.lastIndex] = parent.copy(focusedAction = sourceAction)
                }
                base + peer
            }
            current.top is PlayOverlayFrame.CommandOverlay -> {
                val cmd = current.top as PlayOverlayFrame.CommandOverlay
                listOf(cmd.copy(focusedAction = sourceAction ?: cmd.focusedAction), peer)
            }
            else -> listOf(peer)
        }
    return PlayOverlayReduction(
        state = PlayOverlayStackState(nextFrames),
        effects =
            listOf(
                PlayOverlayEffect.CancelAutoHideTimer,
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            ),
    )
}

private fun reduceUpdateCommandFocus(
    current: PlayOverlayStackState,
    action: PlayOverlayAction,
): PlayOverlayReduction {
    val idx = current.frames.indexOfLast { it is PlayOverlayFrame.CommandOverlay }
    if (idx < 0) return PlayOverlayReduction(current)
    val updated = current.frames.toMutableList()
    updated[idx] = PlayOverlayFrame.CommandOverlay(focusedAction = action)
    return PlayOverlayReduction(PlayOverlayStackState(updated))
}

private fun reduceBackPressed(current: PlayOverlayStackState): PlayOverlayReduction {
    if (current.frames.isEmpty()) {
        val root = PlayOverlayFrame.CommandOverlay(PlayOverlayAction.LEAVE_STREAM)
        return PlayOverlayReduction(
            state = PlayOverlayStackState(listOf(root)),
            effects =
                listOf(
                    PlayOverlayEffect.ResetAutoHideTimer,
                    PlayOverlayEffect.RestoreCommandFocus(root.focusedAction),
                    PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
                ),
        )
    }
    val nextFrames = current.frames.dropLast(1)
    val nextTop = nextFrames.lastOrNull()
    val effects =
        when (nextTop) {
            is PlayOverlayFrame.CommandOverlay ->
                listOf(
                    PlayOverlayEffect.RestoreCommandFocus(nextTop.focusedAction),
                    PlayOverlayEffect.ResetAutoHideTimer,
                    PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
                )
            null ->
                listOf(
                    PlayOverlayEffect.CancelAutoHideTimer,
                    PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
                )
            else -> listOf(PlayOverlayEffect.ReconcilePointerCaptureAndIntercept)
        }
    return PlayOverlayReduction(PlayOverlayStackState(nextFrames), effects)
}

private fun reduceDismissAll(current: PlayOverlayStackState): PlayOverlayReduction {
    if (current.frames.isEmpty()) return PlayOverlayReduction(current)
    return PlayOverlayReduction(
        state = PlayOverlayStackState(emptyList()),
        effects =
            listOf(
                PlayOverlayEffect.CancelAutoHideTimer,
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept,
            ),
    )
}

private fun reduceAutoHideTimeout(current: PlayOverlayStackState): PlayOverlayReduction {
    val canHide = current.frames.size == 1 && current.top is PlayOverlayFrame.CommandOverlay
    if (!canHide) return PlayOverlayReduction(current)
    return reduceDismissAll(current)
}
