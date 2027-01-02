// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import org.junit.Assert.assertEquals
import org.junit.Test

class HidToWin32VkTest {
    @Test
    fun `hidUsageToWin32Vk maps letters, digits, function keys, specials, and returns 0 for unknown`() {
        // Letters A..Z (0x04..0x1D -> 0x41..0x5A)
        assertEquals(0x41, hidUsageToWin32Vk(0x04))
        assertEquals(0x5A, hidUsageToWin32Vk(0x1D))
        // Digits 1..9 (0x1E..0x26 -> 0x31..0x39) and 0 (0x27 -> 0x30)
        assertEquals(0x31, hidUsageToWin32Vk(0x1E))
        assertEquals(0x39, hidUsageToWin32Vk(0x26))
        assertEquals(0x30, hidUsageToWin32Vk(0x27))
        // Function keys F1..F12 (0x3A..0x45 -> 0x70..0x7B)
        assertEquals(0x70, hidUsageToWin32Vk(0x3A))
        assertEquals(0x7B, hidUsageToWin32Vk(0x45))
        // Special keys & modifiers
        assertEquals(0x0D, hidUsageToWin32Vk(0x28))
        assertEquals(0x1B, hidUsageToWin32Vk(0x29))
        assertEquals(0x26, hidUsageToWin32Vk(0x52))
        assertEquals(0xA2, hidUsageToWin32Vk(0xE0))
        assertEquals(0x5C, hidUsageToWin32Vk(0xE7))
        // Unknown
        assertEquals(0, hidUsageToWin32Vk(0x00))
        assertEquals(0, hidUsageToWin32Vk(0xFF))
    }

    @Test
    fun `androidKeyCodeToHidUsage maps digits, letters, function keys, specials, and returns 0 for unknown`() {
        assertEquals(0x27, androidKeyCodeToHidUsage(7)) // KEYCODE_0
        assertEquals(0x1E, androidKeyCodeToHidUsage(8)) // KEYCODE_1
        assertEquals(0x26, androidKeyCodeToHidUsage(16)) // KEYCODE_9
        assertEquals(0x04, androidKeyCodeToHidUsage(29)) // KEYCODE_A
        assertEquals(0x1D, androidKeyCodeToHidUsage(54)) // KEYCODE_Z
        assertEquals(0x3A, androidKeyCodeToHidUsage(131)) // KEYCODE_F1
        assertEquals(0x45, androidKeyCodeToHidUsage(142)) // KEYCODE_F12
        assertEquals(0x28, androidKeyCodeToHidUsage(66)) // KEYCODE_ENTER
        assertEquals(0xE0, androidKeyCodeToHidUsage(113)) // KEYCODE_CTRL_LEFT
        assertEquals(0, androidKeyCodeToHidUsage(-1))
        assertEquals(0, androidKeyCodeToHidUsage(9999))
    }
}
