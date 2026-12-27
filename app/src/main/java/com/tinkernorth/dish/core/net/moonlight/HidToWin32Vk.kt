// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

/**
 * Clean-room USB HID Usage Page 0x07 (Keyboard/Keypad) <-> Win32 Virtual-Key (VK_*) mapping used
 * when forwarding hardware or on-screen keyboard events to Moonlight/Sunshine/Apollo/Wolf hosts.
 */
fun hidUsageToWin32Vk(hidUsage: Int): Int =
    when (hidUsage) {
        in HID_A..HID_Z -> WIN_VK_A + (hidUsage - HID_A)
        in HID_1..HID_9 -> WIN_VK_1 + (hidUsage - HID_1)
        HID_0 -> WIN_VK_0
        in HID_F1..HID_F12 -> WIN_VK_F1 + (hidUsage - HID_F1)
        else -> SPECIAL_HID_TO_VK[hidUsage] ?: 0
    }

/** Maps Android KeyEvent.KEYCODE_* constants (as plain Ints so `core` stays Android-View-free) to USB HID usage IDs. */
fun androidKeyCodeToHidUsage(keyCode: Int): Int =
    when (keyCode) {
        in ANDROID_KEY_0..ANDROID_KEY_9 -> if (keyCode == ANDROID_KEY_0) HID_0 else HID_1 + (keyCode - ANDROID_KEY_1)
        in ANDROID_KEY_A..ANDROID_KEY_Z -> HID_A + (keyCode - ANDROID_KEY_A)
        in ANDROID_KEY_F1..ANDROID_KEY_F12 -> HID_F1 + (keyCode - ANDROID_KEY_F1)
        else -> ANDROID_SPECIAL_TO_HID[keyCode] ?: 0
    }

/** Moonlight keyboard modifier bitmask (Wolf control.hpp MODIFIER_*). */
const val ML_MOD_SHIFT = 0x01
const val ML_MOD_CTRL = 0x02
const val ML_MOD_ALT = 0x04
const val ML_MOD_META = 0x08

private const val HID_A = 0x04
private const val HID_Z = 0x1D
private const val HID_1 = 0x1E
private const val HID_9 = 0x26
private const val HID_0 = 0x27
private const val HID_F1 = 0x3A
private const val HID_F12 = 0x45

private const val WIN_VK_0 = 0x30
private const val WIN_VK_1 = 0x31
private const val WIN_VK_A = 0x41
private const val WIN_VK_F1 = 0x70

private const val ANDROID_KEY_0 = 7
private const val ANDROID_KEY_1 = 8
private const val ANDROID_KEY_9 = 16
private const val ANDROID_KEY_A = 29
private const val ANDROID_KEY_Z = 54
private const val ANDROID_KEY_F1 = 131
private const val ANDROID_KEY_F12 = 142

private val SPECIAL_HID_TO_VK: Map<Int, Int> =
    mapOf(
        0x28 to 0x0D, // Enter -> VK_RETURN
        0x29 to 0x1B, // Escape -> VK_ESCAPE
        0x2A to 0x08, // Backspace -> VK_BACK
        0x2B to 0x09, // Tab -> VK_TAB
        0x2C to 0x20, // Space -> VK_SPACE
        0x2D to 0xBD, // Minus -> VK_OEM_MINUS
        0x2E to 0xBB, // Equal -> VK_OEM_PLUS
        0x2F to 0xDB, // LeftBracket -> VK_OEM_4
        0x30 to 0xDD, // RightBracket -> VK_OEM_6
        0x31 to 0xDC, // Backslash -> VK_OEM_5
        0x33 to 0xBA, // Semicolon -> VK_OEM_1
        0x34 to 0xDE, // Apostrophe -> VK_OEM_7
        0x35 to 0xC0, // Grave -> VK_OEM_3
        0x36 to 0xBC, // Comma -> VK_OEM_COMMA
        0x37 to 0xBE, // Period -> VK_OEM_PERIOD
        0x38 to 0xBF, // Slash -> VK_OEM_2
        0x39 to 0x14, // CapsLock -> VK_CAPITAL
        0x49 to 0x2D, // Insert -> VK_INSERT
        0x4A to 0x24, // Home -> VK_HOME
        0x4B to 0x21, // PageUp -> VK_PRIOR
        0x4C to 0x2E, // Delete -> VK_DELETE
        0x4D to 0x23, // End -> VK_END
        0x4E to 0x22, // PageDown -> VK_NEXT
        0x4F to 0x27, // Right -> VK_RIGHT
        0x50 to 0x25, // Left -> VK_LEFT
        0x51 to 0x28, // Down -> VK_DOWN
        0x52 to 0x26, // Up -> VK_UP
        0xE0 to 0xA2, // LeftCtrl -> VK_LCONTROL
        0xE1 to 0xA0, // LeftShift -> VK_LSHIFT
        0xE2 to 0xA4, // LeftAlt -> VK_LMENU
        0xE3 to 0x5B, // LeftGui -> VK_LWIN
        0xE4 to 0xA3, // RightCtrl -> VK_RCONTROL
        0xE5 to 0xA1, // RightShift -> VK_RSHIFT
        0xE6 to 0xA5, // RightAlt -> VK_RMENU
        0xE7 to 0x5C, // RightGui -> VK_RWIN
    )

private val ANDROID_SPECIAL_TO_HID: Map<Int, Int> =
    mapOf(
        66 to 0x28, // KEYCODE_ENTER
        111 to 0x29, // KEYCODE_ESCAPE
        67 to 0x2A, // KEYCODE_DEL (Backspace)
        61 to 0x2B, // KEYCODE_TAB
        62 to 0x2C, // KEYCODE_SPACE
        69 to 0x2D, // KEYCODE_MINUS
        70 to 0x2E, // KEYCODE_EQUALS
        71 to 0x2F, // KEYCODE_LEFT_BRACKET
        72 to 0x30, // KEYCODE_RIGHT_BRACKET
        73 to 0x31, // KEYCODE_BACKSLASH
        74 to 0x33, // KEYCODE_SEMICOLON
        75 to 0x34, // KEYCODE_APOSTROPHE
        68 to 0x35, // KEYCODE_GRAVE
        55 to 0x36, // KEYCODE_COMMA
        56 to 0x37, // KEYCODE_PERIOD
        76 to 0x38, // KEYCODE_SLASH
        115 to 0x39, // KEYCODE_CAPS_LOCK
        124 to 0x49, // KEYCODE_INSERT
        122 to 0x4A, // KEYCODE_MOVE_HOME
        92 to 0x4B, // KEYCODE_PAGE_UP
        112 to 0x4C, // KEYCODE_FORWARD_DEL
        123 to 0x4D, // KEYCODE_MOVE_END
        93 to 0x4E, // KEYCODE_PAGE_DOWN
        22 to 0x4F, // KEYCODE_DPAD_RIGHT
        21 to 0x50, // KEYCODE_DPAD_LEFT
        20 to 0x51, // KEYCODE_DPAD_DOWN
        19 to 0x52, // KEYCODE_DPAD_UP
        113 to 0xE0, // KEYCODE_CTRL_LEFT
        59 to 0xE1, // KEYCODE_SHIFT_LEFT
        57 to 0xE2, // KEYCODE_ALT_LEFT
        117 to 0xE3, // KEYCODE_META_LEFT
        114 to 0xE4, // KEYCODE_CTRL_RIGHT
        60 to 0xE5, // KEYCODE_SHIFT_RIGHT
        58 to 0xE6, // KEYCODE_ALT_RIGHT
        118 to 0xE7, // KEYCODE_META_RIGHT
    )
