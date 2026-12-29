// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ModifierLatchState
import com.tinkernorth.dish.composer.StickyModifierKey
import com.tinkernorth.dish.core.model.HybridPreset
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.core.model.QuickPillVisibility
import com.tinkernorth.dish.core.model.StickBehavior
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishOpacity
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.delay

@Immutable
internal data class PlayStickyModifiersUi(
    val ctrl: ModifierLatchState = ModifierLatchState.OFF,
    val alt: ModifierLatchState = ModifierLatchState.OFF,
    val shift: ModifierLatchState = ModifierLatchState.OFF,
    val meta: ModifierLatchState = ModifierLatchState.OFF,
)

@Immutable
internal data class PlayControlsChromeState(
    val activeMode: PlayControlMode = PlayControlMode.NONE,
    val prefs: PlayControlPreferences = PlayControlPreferences(),
    val pillExpanded: Boolean = false,
    val arranging: Boolean = false,
    val isZoomed: Boolean = false,
    val imeVisible: Boolean = false,
    val imeBottomPx: Int = 0,
    val topInsetPx: Int = 0,
    val modifierState: PlayStickyModifiersUi = PlayStickyModifiersUi(),
    val dragLocked: Boolean = false,
    val overlayOpen: Boolean = false,
)

@Immutable
internal class PlayQuickPillCallbacks(
    val onSelectMode: (PlayControlMode) -> Unit,
    val onSetPillExpanded: (Boolean) -> Unit,
    val onToggleKeyboard: () -> Unit,
    val onSummonCommandOverlay: () -> Unit,
    val onToggleMouseDock: () -> Unit,
    val onToggleNativeTouch: () -> Unit,
    val onToggleArranging: (Boolean) -> Unit,
    val onResetZoom: () -> Unit,
)

@Immutable
internal class PlayArrangeCallbacks(
    val onSetOpacity: (Float) -> Unit,
    val onSetStickBehavior: (StickBehavior) -> Unit,
    val onSetHaptics: (Boolean) -> Unit,
    val onSetHybridPreset: (HybridPreset) -> Unit,
    val onResetOverlayDefaults: () -> Unit,
    val onFinishArranging: () -> Unit,
)

@Immutable
internal class PlayInputBarCallbacks(
    val onMouseDockButtonPulse: (Int) -> Unit,
    val onMouseDockScroll: (Int) -> Unit,
    val onToggleDragLock: () -> Unit,
    val onTapStickyModifier: (StickyModifierKey) -> Unit,
    val onSendSpecialKey: (Int) -> Unit,
    val onSendChordShortcut: (Int, Int, Int) -> Unit,
    val onToggleKeyboard: () -> Unit,
)

@Immutable
internal class PlayControlsChromeCallbacks(
    val pill: PlayQuickPillCallbacks,
    val arrange: PlayArrangeCallbacks,
    val input: PlayInputBarCallbacks,
)

@Composable
internal fun PlayControlsChromeOverlay(
    state: PlayControlsChromeState,
    callbacks: PlayControlsChromeCallbacks,
) {
    val density = LocalDensity.current
    val topInsetDp = with(density) { state.topInsetPx.toDp() }
    val imeBottomDp = with(density) { state.imeBottomPx.toDp() }
    var pillIdle by remember { mutableStateOf(false) }

    LaunchedEffect(state.pillExpanded, state.activeMode, state.overlayOpen) {
        pillIdle = false
        if (!state.pillExpanded && !state.overlayOpen) {
            delay(PILL_AUTO_FADE_MS)
            pillIdle = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (shouldShowQuickPill(state)) {
            PlayQuickPillDock(
                state = state,
                pillIdle = pillIdle,
                callbacks = callbacks.pill,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = topInsetDp + DishSpace.s2),
            )
        }
        if (state.arranging) {
            PlayInlineArrangeInspectorBar(
                prefs = state.prefs,
                callbacks = callbacks.arrange,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = DishSpace.s6, vertical = DishSpace.s6),
            )
        }
        if (shouldShowMouseDock(state)) {
            PlayMouseActionDock(
                dragLocked = state.dragLocked,
                callbacks = callbacks.input,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = DishSpace.s4),
            )
        }
        if (state.imeVisible) {
            PlayStickyKeyboardBar(
                modifiers = state.modifierState,
                callbacks = callbacks.input,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = imeBottomDp),
            )
        }
    }
}

private fun shouldShowQuickPill(state: PlayControlsChromeState): Boolean =
    !state.overlayOpen && !state.arranging && state.prefs.quickPillVisibility != QuickPillVisibility.HIDDEN

private fun shouldShowMouseDock(state: PlayControlsChromeState): Boolean {
    if (state.overlayOpen || state.arranging || !state.prefs.mouseDockVisible) return false
    return state.activeMode == PlayControlMode.TRACKPAD ||
        state.activeMode == PlayControlMode.DIRECT_TOUCH ||
        state.activeMode == PlayControlMode.HYBRID
}

@Composable
private fun PlayQuickPillDock(
    state: PlayControlsChromeState,
    pillIdle: Boolean,
    callbacks: PlayQuickPillCallbacks,
    modifier: Modifier = Modifier,
) {
    if (!state.pillExpanded) {
        val fadeIdle = pillIdle && state.prefs.quickPillVisibility == QuickPillVisibility.AUTO_FADE
        PlayQuickPillCollapsedHandle(
            pillAlpha = if (fadeIdle) DishOpacity.TOUCH_PILL_IDLE else DishOpacity.TOUCH_OVERLAY_ACTIVE,
            onExpand = { callbacks.onSetPillExpanded(true) },
            modifier = modifier,
        )
        return
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = modifier.padding(horizontal = DishSpace.s4),
    ) {
        PlayQuickPillModeRow(state = state, callbacks = callbacks)
        PlayQuickPillContextSubRow(state = state, callbacks = callbacks)
    }
}

@Composable
private fun PlayQuickPillCollapsedHandle(
    pillAlpha: Float,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val summonDescription = stringResource(id = R.string.play_overlay_summon_handle)
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier =
            modifier
                .size(width = QUICK_PILL_HIT_W, height = QUICK_PILL_HIT_H)
                .semantics { contentDescription = summonDescription }
                .clickable(onClick = onExpand),
    ) {
        Box(
            modifier =
                Modifier
                    .size(width = QUICK_PILL_W, height = QUICK_PILL_H)
                    .alpha(pillAlpha)
                    .clip(DishShape.pill)
                    .background(colors.playOverlayScrim)
                    .padding(horizontal = DishSpace.s2),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(width = QUICK_PILL_HANDLE_W, height = QUICK_PILL_HANDLE_H)
                        .clip(DishShape.pill)
                        .background(colors.playSummonHandle),
            )
        }
    }
}

@Composable
private fun PlayQuickPillModeRow(
    state: PlayControlsChromeState,
    callbacks: PlayQuickPillCallbacks,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .clip(DishShape.pill)
                .background(DishTheme.colors.playOverlayScrim)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = DishSpace.s3, vertical = DishSpace.s2),
    ) {
        PlayModeChip(stringResource(R.string.play_mode_none), state.activeMode == PlayControlMode.NONE) {
            callbacks.onSelectMode(PlayControlMode.NONE)
        }
        PlayModeChip(stringResource(R.string.play_mode_trackpad), state.activeMode == PlayControlMode.TRACKPAD) {
            callbacks.onSelectMode(PlayControlMode.TRACKPAD)
        }
        PlayModeChip(stringResource(R.string.play_mode_direct), state.activeMode == PlayControlMode.DIRECT_TOUCH) {
            callbacks.onSelectMode(PlayControlMode.DIRECT_TOUCH)
        }
        PlayModeChip(stringResource(R.string.play_mode_gamepad), state.activeMode == PlayControlMode.GAMEPAD) {
            callbacks.onSelectMode(PlayControlMode.GAMEPAD)
        }
        PlayModeChip(stringResource(R.string.play_mode_hybrid), state.activeMode == PlayControlMode.HYBRID) {
            callbacks.onSelectMode(PlayControlMode.HYBRID)
        }
        PlayModeChip(stringResource(R.string.play_keyboard_short), state.imeVisible) {
            callbacks.onToggleKeyboard()
        }
        PlayModeChip(stringResource(R.string.dish_more), false) {
            callbacks.onSetPillExpanded(false)
            callbacks.onSummonCommandOverlay()
        }
        PlayModeChip(stringResource(R.string.dish_close), false) {
            callbacks.onSetPillExpanded(false)
        }
    }
}

@Composable
private fun PlayQuickPillContextSubRow(
    state: PlayControlsChromeState,
    callbacks: PlayQuickPillCallbacks,
) {
    val showMouseToggle =
        state.activeMode == PlayControlMode.TRACKPAD ||
            state.activeMode == PlayControlMode.DIRECT_TOUCH ||
            state.activeMode == PlayControlMode.HYBRID
    val showPadCustomize = state.activeMode == PlayControlMode.GAMEPAD || state.activeMode == PlayControlMode.HYBRID
    if (!showMouseToggle && !showPadCustomize && !state.isZoomed) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .clip(DishShape.pill)
                .background(DishTheme.colors.playOverlayScrim)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = DishSpace.s3, vertical = DishSpace.s1),
    ) {
        if (showMouseToggle) {
            PlayModeChip(stringResource(R.string.play_mouse_dock), state.prefs.mouseDockVisible) {
                callbacks.onToggleMouseDock()
            }
        }
        if (state.activeMode == PlayControlMode.DIRECT_TOUCH) {
            PlayModeChip(stringResource(R.string.play_native_touch), state.prefs.nativeMultiTouchEnabled) {
                callbacks.onToggleNativeTouch()
            }
        }
        if (showPadCustomize) {
            PlayModeChip(stringResource(R.string.play_opacity_and_layout), state.arranging) {
                callbacks.onSetPillExpanded(false)
                callbacks.onToggleArranging(true)
            }
        }
        if (state.isZoomed) {
            PlayModeChip(stringResource(R.string.play_reset_zoom), false) {
                callbacks.onResetZoom()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayInlineArrangeInspectorBar(
    prefs: PlayControlPreferences,
    callbacks: PlayArrangeCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            modifier
                .fillMaxWidth()
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.playOverlayScrim,
                    borderColor = colors.outline,
                ).padding(DishSpace.s5),
    ) {
        PlayArrangeOpacityRow(opacity = prefs.padOverlayOpacity, onSetOpacity = callbacks.onSetOpacity)
        PlayArrangeToggleRow(prefs = prefs, callbacks = callbacks)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayArrangeOpacityRow(
    opacity: Float,
    onSetOpacity: (Float) -> Unit,
) {
    val opacityPct = (opacity * 100f).toInt()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishText(
            text = stringResource(R.string.play_pad_opacity_pct, opacityPct),
            style = DishType.caption,
            color = DishTheme.colors.onSurface,
        )
        val sliderState =
            remember {
                SliderState(value = opacity, trackRange = MIN_PAD_OVERLAY_OPACITY..MAX_PAD_OVERLAY_OPACITY)
            }
        sliderState.value = opacity
        Slider(state = sliderState, onValueChange = onSetOpacity, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PlayArrangeToggleRow(
    prefs: PlayControlPreferences,
    callbacks: PlayArrangeCallbacks,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        val isFloating = prefs.stickBehavior == StickBehavior.FLOATING_TETHERED
        PlayModeChip(stringResource(R.string.play_stick_floating), isFloating) {
            callbacks.onSetStickBehavior(StickBehavior.FLOATING_TETHERED)
        }
        PlayModeChip(stringResource(R.string.play_stick_fixed), !isFloating) {
            callbacks.onSetStickBehavior(StickBehavior.FIXED_ANCHORED)
        }
        PlayModeChip(stringResource(R.string.play_pad_haptics), prefs.padHapticsEnabled) {
            callbacks.onSetHaptics(!prefs.padHapticsEnabled)
        }
        val isLeftOnly = prefs.hybridPreset == HybridPreset.LEFT_STICK_PLUS_MOUSE
        PlayModeChip(stringResource(R.string.play_hybrid_left_stick), isLeftOnly) {
            val next = if (isLeftOnly) HybridPreset.FULL_PAD_PLUS_MOUSE else HybridPreset.LEFT_STICK_PLUS_MOUSE
            callbacks.onSetHybridPreset(next)
        }
        Spacer(modifier = Modifier.width(DishSpace.s2))
        DishSecondaryButton(text = stringResource(R.string.dish_reset), onClick = callbacks.onResetOverlayDefaults)
        DishPrimaryButton(text = stringResource(R.string.dish_done), onClick = callbacks.onFinishArranging)
    }
}

private const val PILL_AUTO_FADE_MS = 3_000L
private val QUICK_PILL_HIT_W = 56.dp
private val QUICK_PILL_HIT_H = 44.dp
private val QUICK_PILL_W = 48.dp
private val QUICK_PILL_H = 22.dp
private val QUICK_PILL_HANDLE_W = 24.dp
private val QUICK_PILL_HANDLE_H = 4.dp
