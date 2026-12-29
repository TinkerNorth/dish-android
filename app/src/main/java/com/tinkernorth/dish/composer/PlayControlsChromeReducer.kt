// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PlayControlMode

/** Pure Layer-3 state model for Phone/Tablet PlaySurface controls chrome (0 `android.*`). */
data class PlayControlsChromeModel(
    val activeMode: PlayControlMode = PlayControlMode.NONE,
    val preAutoHideMode: PlayControlMode? = null,
    val userExplicitNone: Boolean = false,
    val pillExpanded: Boolean = false,
    val arranging: Boolean = false,
    val isZoomed: Boolean = false,
    val imeVisible: Boolean = false,
    val imeBottomPx: Int = 0,
    val topInsetPx: Int = 0,
    val dragLocked: Boolean = false,
    val overlayOpen: Boolean = false,
    val modifierState: SoftKeyboardModifierState = SoftKeyboardModifierState(),
) {
    /**
     * True iff Phone/Tablet controls chrome renders any Compose content. When false (the rest
     * state in `NONE` mode with no expanded pill/IME/arrange/zoom), `PlaySurfaceOverlayHost` stays
     * `View.GONE` with 0 Compose nodes and 0 touch interception (ERR-R4-18).
     */
    val hasVisibleChrome: Boolean
        get() =
            activeMode != PlayControlMode.NONE ||
                pillExpanded ||
                arranging ||
                imeVisible ||
                isZoomed
}

sealed interface PlayControlsChromeEvent {
    data class SelectModeByUser(
        val mode: PlayControlMode,
    ) : PlayControlsChromeEvent

    data class ApplyModeTransient(
        val mode: PlayControlMode,
    ) : PlayControlsChromeEvent

    data class PeripheralPresenceChanged(
        val hasPhysicalGamepad: Boolean,
        val hasHardwareMouse: Boolean,
    ) : PlayControlsChromeEvent

    data class SetPillExpanded(
        val expanded: Boolean,
    ) : PlayControlsChromeEvent

    data class SetArranging(
        val enabled: Boolean,
    ) : PlayControlsChromeEvent

    data class SetZoomed(
        val zoomed: Boolean,
    ) : PlayControlsChromeEvent

    data class InsetsChanged(
        val topInsetPx: Int,
        val imeVisible: Boolean,
        val imeBottomPx: Int,
    ) : PlayControlsChromeEvent

    data class OverlayOpenChanged(
        val open: Boolean,
    ) : PlayControlsChromeEvent

    data class ModifiersChanged(
        val modifiers: SoftKeyboardModifierState,
    ) : PlayControlsChromeEvent

    data object ToggleDragLock : PlayControlsChromeEvent

    data object CloseTransientChrome : PlayControlsChromeEvent
}

sealed interface PlayControlsChromeEffect {
    data class PersistMode(
        val mode: PlayControlMode,
    ) : PlayControlsChromeEffect

    data class AnimateAutoHideForPeripheral(
        val hasPhysicalGamepad: Boolean,
    ) : PlayControlsChromeEffect

    data class RestoreAutoHiddenMode(
        val mode: PlayControlMode,
    ) : PlayControlsChromeEffect

    data object ReleaseAllStickyModifiers : PlayControlsChromeEffect

    data object HideSoftKeyboard : PlayControlsChromeEffect

    data object ReconcilePointerCapture : PlayControlsChromeEffect

    data class SyncDragLock(
        val locked: Boolean,
    ) : PlayControlsChromeEffect
}

data class PlayControlsChromeReduction(
    val state: PlayControlsChromeModel,
    val effects: List<PlayControlsChromeEffect> = emptyList(),
    val consumed: Boolean = true,
)

/** Pure reducer for Phone/Tablet PlaySurface controls chrome state transitions. */
fun reducePlayControlsChrome(
    state: PlayControlsChromeModel,
    event: PlayControlsChromeEvent,
): PlayControlsChromeReduction =
    when (event) {
        is PlayControlsChromeEvent.SelectModeByUser ->
            PlayControlsChromeReduction(
                state =
                    state.copy(
                        activeMode = event.mode,
                        preAutoHideMode = null,
                        userExplicitNone = event.mode == PlayControlMode.NONE,
                        pillExpanded = false,
                    ),
                effects = listOf(PlayControlsChromeEffect.PersistMode(event.mode)),
            )
        is PlayControlsChromeEvent.ApplyModeTransient ->
            PlayControlsChromeReduction(
                state = state.copy(activeMode = event.mode),
            )
        is PlayControlsChromeEvent.PeripheralPresenceChanged -> reducePeripheralChange(state, event)
        is PlayControlsChromeEvent.SetPillExpanded ->
            PlayControlsChromeReduction(state = state.copy(pillExpanded = event.expanded))
        is PlayControlsChromeEvent.SetArranging ->
            PlayControlsChromeReduction(
                state = state.copy(arranging = event.enabled, pillExpanded = false),
                effects = listOf(PlayControlsChromeEffect.ReconcilePointerCapture),
            )
        is PlayControlsChromeEvent.SetZoomed ->
            PlayControlsChromeReduction(state = state.copy(isZoomed = event.zoomed))
        is PlayControlsChromeEvent.InsetsChanged -> reduceInsetsChange(state, event)
        is PlayControlsChromeEvent.OverlayOpenChanged ->
            PlayControlsChromeReduction(
                state =
                    state.copy(
                        overlayOpen = event.open,
                        pillExpanded = if (event.open) false else state.pillExpanded,
                    ),
            )
        is PlayControlsChromeEvent.ModifiersChanged ->
            PlayControlsChromeReduction(state = state.copy(modifierState = event.modifiers))
        PlayControlsChromeEvent.ToggleDragLock -> {
            val next = !state.dragLocked
            PlayControlsChromeReduction(
                state = state.copy(dragLocked = next),
                effects = listOf(PlayControlsChromeEffect.SyncDragLock(next)),
            )
        }
        PlayControlsChromeEvent.CloseTransientChrome -> reduceCloseTransient(state)
    }

private fun reducePeripheralChange(
    state: PlayControlsChromeModel,
    event: PlayControlsChromeEvent.PeripheralPresenceChanged,
): PlayControlsChromeReduction {
    val hasPeripheral = event.hasPhysicalGamepad || event.hasHardwareMouse
    if (hasPeripheral && state.activeMode != PlayControlMode.NONE) {
        return PlayControlsChromeReduction(
            state = state.copy(preAutoHideMode = state.activeMode),
            effects = listOf(PlayControlsChromeEffect.AnimateAutoHideForPeripheral(event.hasPhysicalGamepad)),
        )
    }
    val restore = state.preAutoHideMode
    val shouldRestore = !hasPeripheral && state.activeMode == PlayControlMode.NONE && !state.userExplicitNone && restore != null
    if (shouldRestore) {
        return PlayControlsChromeReduction(
            state = state.copy(activeMode = restore, preAutoHideMode = null),
            effects = listOf(PlayControlsChromeEffect.RestoreAutoHiddenMode(restore)),
        )
    }
    return PlayControlsChromeReduction(state = state, consumed = false)
}

private fun reduceInsetsChange(
    state: PlayControlsChromeModel,
    event: PlayControlsChromeEvent.InsetsChanged,
): PlayControlsChromeReduction {
    val wasImeVisible = state.imeVisible
    val effects = mutableListOf<PlayControlsChromeEffect>()
    if (wasImeVisible && !event.imeVisible) {
        effects.add(PlayControlsChromeEffect.ReleaseAllStickyModifiers)
    }
    if (wasImeVisible != event.imeVisible) {
        effects.add(PlayControlsChromeEffect.ReconcilePointerCapture)
    }
    return PlayControlsChromeReduction(
        state =
            state.copy(
                topInsetPx = event.topInsetPx,
                imeVisible = event.imeVisible,
                imeBottomPx = event.imeBottomPx,
            ),
        effects = effects,
    )
}

private fun reduceCloseTransient(state: PlayControlsChromeModel): PlayControlsChromeReduction =
    when {
        state.arranging ->
            PlayControlsChromeReduction(
                state = state.copy(arranging = false, pillExpanded = false),
                effects = listOf(PlayControlsChromeEffect.ReconcilePointerCapture),
            )
        state.imeVisible ->
            PlayControlsChromeReduction(
                state = state.copy(imeVisible = false, imeBottomPx = 0),
                effects =
                    listOf(
                        PlayControlsChromeEffect.ReleaseAllStickyModifiers,
                        PlayControlsChromeEffect.HideSoftKeyboard,
                        PlayControlsChromeEffect.ReconcilePointerCapture,
                    ),
            )
        state.pillExpanded ->
            PlayControlsChromeReduction(state = state.copy(pillExpanded = false))
        else -> PlayControlsChromeReduction(state = state, consumed = false)
    }
