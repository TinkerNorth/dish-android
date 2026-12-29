// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PlayControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayControlsChromeReducerTest {
    @Test
    fun `rest state in NONE mode hasVisibleChrome false so overlay host stays View GONE`() {
        val idle = PlayControlsChromeModel()
        assertFalse(idle.hasVisibleChrome)

        val expanded = reducePlayControlsChrome(idle, PlayControlsChromeEvent.SetPillExpanded(true)).state
        assertTrue(expanded.hasVisibleChrome)

        val closed = reducePlayControlsChrome(expanded, PlayControlsChromeEvent.CloseTransientChrome)
        assertTrue(closed.consumed)
        assertFalse(closed.state.hasVisibleChrome)
    }

    @Test
    fun `peripheral attach auto-hides touch mode and disconnect restores unless user chose NONE`() {
        val pad = reducePlayControlsChrome(PlayControlsChromeModel(), PlayControlsChromeEvent.SelectModeByUser(PlayControlMode.GAMEPAD))
        assertEquals(listOf(PlayControlsChromeEffect.PersistMode(PlayControlMode.GAMEPAD)), pad.effects)

        val attached =
            reducePlayControlsChrome(
                pad.state,
                PlayControlsChromeEvent.PeripheralPresenceChanged(hasPhysicalGamepad = true, hasHardwareMouse = false),
            )
        assertEquals(PlayControlMode.GAMEPAD, attached.state.preAutoHideMode)
        assertEquals(listOf(PlayControlsChromeEffect.AnimateAutoHideForPeripheral(true)), attached.effects)

        val hidden = reducePlayControlsChrome(attached.state, PlayControlsChromeEvent.ApplyModeTransient(PlayControlMode.NONE)).state
        val detached =
            reducePlayControlsChrome(
                hidden,
                PlayControlsChromeEvent.PeripheralPresenceChanged(hasPhysicalGamepad = false, hasHardwareMouse = false),
            )
        assertEquals(PlayControlMode.GAMEPAD, detached.state.activeMode)
        assertEquals(listOf(PlayControlsChromeEffect.RestoreAutoHiddenMode(PlayControlMode.GAMEPAD)), detached.effects)

        val explicitNone = reducePlayControlsChrome(detached.state, PlayControlsChromeEvent.SelectModeByUser(PlayControlMode.NONE)).state
        val afterDetach =
            reducePlayControlsChrome(
                explicitNone,
                PlayControlsChromeEvent.PeripheralPresenceChanged(hasPhysicalGamepad = false, hasHardwareMouse = false),
            )
        assertFalse(afterDetach.consumed)
        assertEquals(PlayControlMode.NONE, afterDetach.state.activeMode)
    }

    @Test
    fun `IME hide releases sticky modifiers and closeTransientChrome obeys arrange then IME then pill order`() {
        val arranging = reducePlayControlsChrome(PlayControlsChromeModel(), PlayControlsChromeEvent.SetArranging(true)).state
        val withIme =
            reducePlayControlsChrome(
                arranging,
                PlayControlsChromeEvent.InsetsChanged(topInsetPx = 24, imeVisible = true, imeBottomPx = 300),
            ).state
        val withPill = reducePlayControlsChrome(withIme, PlayControlsChromeEvent.SetPillExpanded(true)).state

        val firstClose = reducePlayControlsChrome(withPill, PlayControlsChromeEvent.CloseTransientChrome)
        assertFalse(firstClose.state.arranging)
        assertTrue(firstClose.state.imeVisible)

        val secondClose = reducePlayControlsChrome(firstClose.state, PlayControlsChromeEvent.CloseTransientChrome)
        assertFalse(secondClose.state.imeVisible)
        assertTrue(PlayControlsChromeEffect.ReleaseAllStickyModifiers in secondClose.effects)
        assertTrue(PlayControlsChromeEffect.HideSoftKeyboard in secondClose.effects)

        val thirdClose = reducePlayControlsChrome(secondClose.state, PlayControlsChromeEvent.CloseTransientChrome)
        assertFalse(thirdClose.consumed)
    }
}
