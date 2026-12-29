// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

/**
 * 3-state sticky modifier latch for the Play IME keyboard bar (D-106):
 * - [OFF]: inactive
 * - [ARMED]: single tap (one-shot; automatically releases after the next non-modifier key!)
 * - [LOCKED]: double tap (held down across multiple keys, e.g., `Alt+Tab`, until tapped again or IME hides)
 */
enum class ModifierLatchState {
    OFF,
    ARMED,
    LOCKED,
}

enum class StickyModifierKey(
    val hidUsage: Int,
    val satelliteBit: Int,
    val moonlightBit: Int,
) {
    CTRL(hidUsage = 0xE0, satelliteBit = 0x01, moonlightBit = 0x02),
    SHIFT(hidUsage = 0xE1, satelliteBit = 0x02, moonlightBit = 0x01),
    ALT(hidUsage = 0xE2, satelliteBit = 0x04, moonlightBit = 0x04),
    META(hidUsage = 0xE3, satelliteBit = 0x08, moonlightBit = 0x08),
}

data class SoftKeyboardModifierState(
    val ctrl: ModifierLatchState = ModifierLatchState.OFF,
    val shift: ModifierLatchState = ModifierLatchState.OFF,
    val alt: ModifierLatchState = ModifierLatchState.OFF,
    val meta: ModifierLatchState = ModifierLatchState.OFF,
) {
    fun stateOf(key: StickyModifierKey): ModifierLatchState =
        when (key) {
            StickyModifierKey.CTRL -> ctrl
            StickyModifierKey.SHIFT -> shift
            StickyModifierKey.ALT -> alt
            StickyModifierKey.META -> meta
        }

    val hasAnyActive: Boolean
        get() =
            ctrl != ModifierLatchState.OFF ||
                shift != ModifierLatchState.OFF ||
                alt != ModifierLatchState.OFF ||
                meta != ModifierLatchState.OFF

    // Satellite MSG_KEYBOARD (0x0019): 0x01=Ctrl, 0x02=Shift, 0x04=Alt, 0x08=Meta.
    val satelliteMask: Int
        get() =
            (if (ctrl != ModifierLatchState.OFF) StickyModifierKey.CTRL.satelliteBit else 0) or
                (if (shift != ModifierLatchState.OFF) StickyModifierKey.SHIFT.satelliteBit else 0) or
                (if (alt != ModifierLatchState.OFF) StickyModifierKey.ALT.satelliteBit else 0) or
                (if (meta != ModifierLatchState.OFF) StickyModifierKey.META.satelliteBit else 0)

    // Moonlight sendKeyEvent: 0x01=Shift, 0x02=Ctrl, 0x04=Alt, 0x08=Meta.
    val moonlightMask: Int
        get() =
            (if (shift != ModifierLatchState.OFF) StickyModifierKey.SHIFT.moonlightBit else 0) or
                (if (ctrl != ModifierLatchState.OFF) StickyModifierKey.CTRL.moonlightBit else 0) or
                (if (alt != ModifierLatchState.OFF) StickyModifierKey.ALT.moonlightBit else 0) or
                (if (meta != ModifierLatchState.OFF) StickyModifierKey.META.moonlightBit else 0)

    /** Advances a modifier: OFF -> ARMED -> LOCKED -> OFF. */
    fun tap(key: StickyModifierKey): SoftKeyboardModifierState {
        val next =
            when (stateOf(key)) {
                ModifierLatchState.OFF -> ModifierLatchState.ARMED
                ModifierLatchState.ARMED -> ModifierLatchState.LOCKED
                ModifierLatchState.LOCKED -> ModifierLatchState.OFF
            }
        return withState(key, next)
    }

    /** Clears all one-shot [ModifierLatchState.ARMED] modifiers while preserving [ModifierLatchState.LOCKED] ones. */
    fun consumeArmed(): SoftKeyboardModifierState =
        copy(
            ctrl = if (ctrl == ModifierLatchState.ARMED) ModifierLatchState.OFF else ctrl,
            shift = if (shift == ModifierLatchState.ARMED) ModifierLatchState.OFF else shift,
            alt = if (alt == ModifierLatchState.ARMED) ModifierLatchState.OFF else alt,
            meta = if (meta == ModifierLatchState.ARMED) ModifierLatchState.OFF else meta,
        )

    /** Returns every currently active modifier key (so callers can send clean key-up edges on IME dismiss). */
    fun activeKeys(): List<StickyModifierKey> = StickyModifierKey.entries.filter { stateOf(it) != ModifierLatchState.OFF }

    private fun withState(
        key: StickyModifierKey,
        next: ModifierLatchState,
    ): SoftKeyboardModifierState =
        when (key) {
            StickyModifierKey.CTRL -> copy(ctrl = next)
            StickyModifierKey.SHIFT -> copy(shift = next)
            StickyModifierKey.ALT -> copy(alt = next)
            StickyModifierKey.META -> copy(meta = next)
        }
}
