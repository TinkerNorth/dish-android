// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.tinkernorth.dish.R

/**
 * Hardware keyboard shortcut actions supported by the Dish 4-place shell (A10).
 */
enum class ShellShortcutAction {
    SELECT_HOME,
    SELECT_CONTROLLERS,
    SELECT_CONNECTIONS,
    SELECT_SETTINGS,
    OPEN_CUSTOM_CONNECTION,
    NAVIGATE_BACK,
}

@Stable
internal class DishTextInputFocusState {
    var isFocused: Boolean by mutableStateOf(false)
        private set

    fun updateFocused(focused: Boolean) {
        isFocused = focused
    }
}

internal val LocalDishTextInputFocusState = compositionLocalOf<DishTextInputFocusState?> { null }

/**
 * Pure shortcut resolver for hardware keyboards (`Ctrl+1..4`, `Ctrl+,`, `Ctrl+N`, `Alt+←`, `Esc`).
 * Respects focused text fields (never steals typing or `Esc` from an active text input) and open
 * modal dialogs/sheets.
 */
fun resolveShellKeyboardShortcut(
    key: Key,
    isCtrlPressed: Boolean,
    isAltPressed: Boolean,
    isShiftPressed: Boolean,
    isTextFieldFocused: Boolean,
    hasOpenModal: Boolean,
): ShellShortcutAction? {
    if (hasOpenModal || isTextFieldFocused) return null
    return when {
        isCtrlPressed && !isAltPressed && !isShiftPressed -> resolveCtrlShortcut(key)
        isAltPressed && !isCtrlPressed && !isShiftPressed && key == Key.DirectionLeft -> ShellShortcutAction.NAVIGATE_BACK
        !isCtrlPressed && !isAltPressed && !isShiftPressed && key == Key.Escape -> ShellShortcutAction.NAVIGATE_BACK
        else -> null
    }
}

private fun resolveCtrlShortcut(key: Key): ShellShortcutAction? =
    when (key) {
        Key.One -> ShellShortcutAction.SELECT_HOME
        Key.Two -> ShellShortcutAction.SELECT_CONTROLLERS
        Key.Three -> ShellShortcutAction.SELECT_CONNECTIONS
        Key.Four -> ShellShortcutAction.SELECT_SETTINGS
        Key.Comma -> ShellShortcutAction.SELECT_SETTINGS
        Key.N -> ShellShortcutAction.OPEN_CUSTOM_CONNECTION
        else -> null
    }

internal fun mapShellShortcutToIntent(action: ShellShortcutAction): ShellIntent =
    when (action) {
        ShellShortcutAction.SELECT_HOME -> ShellIntent.SelectPlace(DishPlace.HOME)
        ShellShortcutAction.SELECT_CONTROLLERS -> ShellIntent.SelectPlace(DishPlace.CONTROLLERS)
        ShellShortcutAction.SELECT_CONNECTIONS -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        ShellShortcutAction.SELECT_SETTINGS -> ShellIntent.SelectPlace(DishPlace.SETTINGS)
        ShellShortcutAction.OPEN_CUSTOM_CONNECTION -> ShellIntent.OpenAddAddressSheet
        ShellShortcutAction.NAVIGATE_BACK -> ShellIntent.NavigateBack
    }

internal fun handleShellPreviewKeyEvent(
    event: androidx.compose.ui.input.key.KeyEvent,
    isTextFieldFocused: Boolean,
    hasOpenModal: Boolean,
    onIntent: (ShellIntent) -> Unit,
    includeEscape: Boolean = true,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val action =
        resolveShellKeyboardShortcut(
            key = event.key,
            isCtrlPressed = event.isCtrlPressed,
            isAltPressed = event.isAltPressed,
            isShiftPressed = event.isShiftPressed,
            isTextFieldFocused = isTextFieldFocused,
            hasOpenModal = hasOpenModal,
        ) ?: return false
    if (!includeEscape && isPlainEscapeKey(event)) return false
    onIntent(mapShellShortcutToIntent(action))
    return true
}

private fun isPlainEscapeKey(event: androidx.compose.ui.input.key.KeyEvent): Boolean =
    event.key == Key.Escape && !event.isAltPressed && !event.isCtrlPressed

internal fun handleShellBottomUpEscapeKey(
    event: androidx.compose.ui.input.key.KeyEvent,
    isTextFieldFocused: Boolean,
    hasOpenModal: Boolean,
    onIntent: (ShellIntent) -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown || event.key != Key.Escape) return false
    val action =
        resolveShellKeyboardShortcut(
            key = event.key,
            isCtrlPressed = event.isCtrlPressed,
            isAltPressed = event.isAltPressed,
            isShiftPressed = event.isShiftPressed,
            isTextFieldFocused = isTextFieldFocused,
            hasOpenModal = hasOpenModal,
        ) ?: return false
    onIntent(mapShellShortcutToIntent(action))
    return true
}

/**
 * Populates Android's system Keyboard Shortcuts Helper (`Meta+/`) with Dish's shell shortcuts.
 */
fun buildDishKeyboardShortcutGroups(context: Context): List<KeyboardShortcutGroup> {
    val navShortcuts =
        listOf(
            KeyboardShortcutInfo(context.getString(R.string.nav_home), KeyEvent.KEYCODE_1, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(context.getString(R.string.nav_controllers), KeyEvent.KEYCODE_2, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(context.getString(R.string.nav_connections), KeyEvent.KEYCODE_3, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(context.getString(R.string.nav_settings), KeyEvent.KEYCODE_4, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(context.getString(R.string.nav_settings), KeyEvent.KEYCODE_COMMA, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(context.getString(R.string.action_back), KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_ALT_ON),
            KeyboardShortcutInfo(context.getString(R.string.action_back), KeyEvent.KEYCODE_ESCAPE, 0),
        )
    val actionShortcuts =
        listOf(
            KeyboardShortcutInfo(context.getString(R.string.dish_custom_connection), KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON),
        )
    return listOf(
        KeyboardShortcutGroup(context.getString(R.string.shortcuts_group_navigation), navShortcuts),
        KeyboardShortcutGroup(context.getString(R.string.shortcuts_group_actions), actionShortcuts),
    )
}
