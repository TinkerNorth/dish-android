// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftKeyboardModifierStateTest {
    @Test
    fun `cycles OFF to ARMED to LOCKED to OFF, auto-releases ARMED on next key, and keeps Satellite vs Moonlight masks distinct`() {
        var state = SoftKeyboardModifierState()
        assertFalse(state.hasAnyActive)
        assertEquals(0, state.satelliteMask)
        assertEquals(0, state.moonlightMask)

        // Single tap Ctrl -> ARMED (Satellite 0x01, Moonlight 0x02!).
        state = state.tap(StickyModifierKey.CTRL)
        assertEquals(ModifierLatchState.ARMED, state.ctrl)
        assertEquals(0x01, state.satelliteMask)
        assertEquals(0x02, state.moonlightMask)

        // Double tap Shift -> LOCKED (Satellite 0x02, Moonlight 0x01!).
        state = state.tap(StickyModifierKey.SHIFT).tap(StickyModifierKey.SHIFT)
        assertEquals(ModifierLatchState.LOCKED, state.shift)
        assertEquals(0x03, state.satelliteMask)
        assertEquals(0x03, state.moonlightMask)

        // Consuming armed clears Ctrl (ARMED) while keeping Shift (LOCKED).
        state = state.consumeArmed()
        assertEquals(ModifierLatchState.OFF, state.ctrl)
        assertEquals(ModifierLatchState.LOCKED, state.shift)
        assertEquals(0x02, state.satelliteMask)
        assertEquals(0x01, state.moonlightMask)
        assertEquals(listOf(StickyModifierKey.SHIFT), state.activeKeys())
        assertTrue(state.hasAnyActive)

        // Third tap on Shift -> OFF.
        state = state.tap(StickyModifierKey.SHIFT)
        assertFalse(state.hasAnyActive)
    }
}
