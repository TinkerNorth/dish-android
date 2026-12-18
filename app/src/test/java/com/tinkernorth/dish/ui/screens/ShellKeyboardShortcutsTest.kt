// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShellKeyboardShortcutsTest {
    @Test
    fun `Ctrl+1 through Ctrl+4, Ctrl+comma, Ctrl+N, Alt+Left, and Esc resolve cleanly`() {
        assertEquals(
            ShellShortcutAction.SELECT_HOME,
            resolveShellKeyboardShortcut(Key.One, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.SELECT_CONTROLLERS,
            resolveShellKeyboardShortcut(Key.Two, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.SELECT_CONNECTIONS,
            resolveShellKeyboardShortcut(Key.Three, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.SELECT_SETTINGS,
            resolveShellKeyboardShortcut(Key.Four, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.SELECT_SETTINGS,
            resolveShellKeyboardShortcut(Key.Comma, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.OPEN_CUSTOM_CONNECTION,
            resolveShellKeyboardShortcut(Key.N, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
        assertEquals(
            ShellShortcutAction.NAVIGATE_BACK,
            resolveShellKeyboardShortcut(
                Key.DirectionLeft,
                isCtrlPressed = false,
                isAltPressed = true,
                isShiftPressed = false,
                isTextFieldFocused = false,
                hasOpenModal = false,
            ),
        )
        assertEquals(
            ShellShortcutAction.NAVIGATE_BACK,
            resolveShellKeyboardShortcut(Key.Escape, isCtrlPressed = false, isAltPressed = false, isShiftPressed = false, false, false),
        )
    }

    @Test
    fun `shortcuts never steal keys from focused text fields, open modals, or chord mismatches`() {
        assertNull(
            resolveShellKeyboardShortcut(Key.One, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, true, false),
        )
        assertNull(
            resolveShellKeyboardShortcut(Key.Escape, isCtrlPressed = false, isAltPressed = false, isShiftPressed = false, true, false),
        )
        assertNull(
            resolveShellKeyboardShortcut(Key.N, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, true),
        )
        assertNull(
            resolveShellKeyboardShortcut(Key.One, isCtrlPressed = true, isAltPressed = false, isShiftPressed = true, false, false),
        )
        assertNull(
            resolveShellKeyboardShortcut(Key.A, isCtrlPressed = true, isAltPressed = false, isShiftPressed = false, false, false),
        )
    }

    @Test
    fun `shortcut actions map directly to shell intents`() {
        assertEquals(ShellIntent.SelectPlace(DishPlace.HOME), mapShellShortcutToIntent(ShellShortcutAction.SELECT_HOME))
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONTROLLERS), mapShellShortcutToIntent(ShellShortcutAction.SELECT_CONTROLLERS))
        assertEquals(ShellIntent.SelectPlace(DishPlace.CONNECTIONS), mapShellShortcutToIntent(ShellShortcutAction.SELECT_CONNECTIONS))
        assertEquals(ShellIntent.SelectPlace(DishPlace.SETTINGS), mapShellShortcutToIntent(ShellShortcutAction.SELECT_SETTINGS))
        assertEquals(ShellIntent.OpenAddAddressSheet, mapShellShortcutToIntent(ShellShortcutAction.OPEN_CUSTOM_CONNECTION))
        assertEquals(ShellIntent.NavigateBack, mapShellShortcutToIntent(ShellShortcutAction.NAVIGATE_BACK))
    }
}
