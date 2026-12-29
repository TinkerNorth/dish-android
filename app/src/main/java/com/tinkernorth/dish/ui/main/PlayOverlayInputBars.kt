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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ModifierLatchState
import com.tinkernorth.dish.composer.StickyModifierKey
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_MIDDLE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_RIGHT
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun PlayMouseActionDock(
    dragLocked: Boolean,
    callbacks: PlayInputBarCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .alpha(MOUSE_DOCK_ALPHA)
                .clip(RoundedCornerShape(DishSpace.s4))
                .background(colors.playOverlayScrim)
                .padding(DishSpace.s2),
    ) {
        PlayModeChip(stringResource(R.string.play_dock_left), false) { callbacks.onMouseDockButtonPulse(ROUTER_MOUSE_BTN_LEFT) }
        PlayModeChip(stringResource(R.string.play_dock_middle), false) { callbacks.onMouseDockButtonPulse(ROUTER_MOUSE_BTN_MIDDLE) }
        PlayModeChip(stringResource(R.string.play_dock_right), false) { callbacks.onMouseDockButtonPulse(ROUTER_MOUSE_BTN_RIGHT) }
        PlayModeChip(stringResource(R.string.play_dock_drag), dragLocked) { callbacks.onToggleDragLock() }
        PlayModeChip(stringResource(R.string.play_dock_scroll_up), false) { callbacks.onMouseDockScroll(WHEEL_NOTCH) }
        PlayModeChip(stringResource(R.string.play_dock_scroll_down), false) { callbacks.onMouseDockScroll(-WHEEL_NOTCH) }
    }
}

@Composable
internal fun PlayStickyKeyboardBar(
    modifiers: PlayStickyModifiersUi,
    callbacks: PlayInputBarCallbacks,
    modifier: Modifier = Modifier,
) {
    var showFunctionRow by remember { mutableStateOf(false) }
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s1),
        modifier =
            modifier
                .background(colors.playOverlayScrim)
                .padding(horizontal = DishSpace.s3, vertical = DishSpace.s2),
    ) {
        if (showFunctionRow) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                for (n in 1..12) {
                    val usage = HID_F1 + (n - 1)
                    PlayModeChip("F$n", false) { callbacks.onSendSpecialKey(usage) }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            ModifierChip("Ctrl", modifiers.ctrl) { callbacks.onTapStickyModifier(StickyModifierKey.CTRL) }
            ModifierChip("Alt", modifiers.alt) { callbacks.onTapStickyModifier(StickyModifierKey.ALT) }
            ModifierChip("Shift", modifiers.shift) { callbacks.onTapStickyModifier(StickyModifierKey.SHIFT) }
            ModifierChip("Win", modifiers.meta) { callbacks.onTapStickyModifier(StickyModifierKey.META) }
            PlayModeChip("Esc", false) { callbacks.onSendSpecialKey(HID_ESC) }
            PlayModeChip("Tab", false) { callbacks.onSendSpecialKey(HID_TAB) }
            PlayModeChip("\u2190", false) { callbacks.onSendSpecialKey(HID_LEFT) }
            PlayModeChip("\u2191", false) { callbacks.onSendSpecialKey(HID_UP) }
            PlayModeChip("\u2193", false) { callbacks.onSendSpecialKey(HID_DOWN) }
            PlayModeChip("\u2192", false) { callbacks.onSendSpecialKey(HID_RIGHT) }
            PlayModeChip("Del", false) { callbacks.onSendSpecialKey(HID_DELETE) }
            PlayModeChip("Alt+Tab", false) { callbacks.onSendChordShortcut(HID_TAB, 0x04, 0x04) }
            PlayModeChip("Win+D", false) { callbacks.onSendChordShortcut(HID_D, 0x08, 0x08) }
            PlayModeChip("Fn", showFunctionRow) { showFunctionRow = !showFunctionRow }
            PlayModeChip(stringResource(R.string.dish_close), false) { callbacks.onToggleKeyboard() }
        }
    }
}

@Composable
private fun ModifierChip(
    label: String,
    state: ModifierLatchState,
    onClick: () -> Unit,
) {
    val suffix = if (state == ModifierLatchState.LOCKED) "\u2022" else ""
    PlayModeChip(
        label = "$label$suffix",
        selected = state != ModifierLatchState.OFF,
        onClick = onClick,
    )
}

@Composable
internal fun PlayModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val bg = if (selected) colors.primaryFill else colors.controlFill
    val fg = if (selected) colors.onPrimaryFill else colors.onSurface
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .clip(DishShape.pill)
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
    ) {
        DishText(text = label, style = DishType.caption, color = fg, maxLines = 1)
    }
}

private const val MOUSE_DOCK_ALPHA = 0.72f
private const val WHEEL_NOTCH = 120
private const val HID_D = 0x07
private const val HID_ESC = 0x29
private const val HID_TAB = 0x2B
private const val HID_F1 = 0x3A
private const val HID_DELETE = 0x4C
private const val HID_RIGHT = 0x4F
private const val HID_LEFT = 0x50
private const val HID_DOWN = 0x51
private const val HID_UP = 0x52
