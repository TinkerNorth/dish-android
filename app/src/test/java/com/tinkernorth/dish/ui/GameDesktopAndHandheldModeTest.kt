// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import com.tinkernorth.dish.composer.PlayVirtualMouseController
import com.tinkernorth.dish.composer.VMOUSE_BTN_LEFT
import com.tinkernorth.dish.composer.VMOUSE_BTN_RIGHT
import com.tinkernorth.dish.composer.VMOUSE_KEY_A
import com.tinkernorth.dish.composer.VMOUSE_KEY_B
import com.tinkernorth.dish.composer.VMOUSE_KEY_Y
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.ui.setup.FastTrackCompletionAction
import com.tinkernorth.dish.ui.setup.resolveFastTrackPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDesktopAndHandheldModeTest {
    @Test
    fun `PlayVirtualMouseController moves cursor, clicks, scrolls, toggles OSK, and resets in Game mode`() {
        val vm = PlayVirtualMouseController()
        assertEquals(SessionMode.GAME, vm.sessionMode)
        assertNull(vm.onGamepadKey(VMOUSE_KEY_A, isDown = true))

        assertEquals(SessionMode.DESKTOP, vm.toggleSessionMode())
        val moved = vm.onStickSample(rightX = 0.8f, rightY = -0.5f, leftX = 0f, leftY = 0.9f, dtMs = 16L)
        assertNotNull(moved)
        assertTrue(moved!!.normX > 32_768)
        assertTrue(moved.normY < 32_768)
        assertTrue(moved.scrollV < 0)

        val click = vm.onGamepadKey(VMOUSE_KEY_A, isDown = true)!!
        assertEquals(VMOUSE_BTN_LEFT, click.buttonsMask)
        val right = vm.onGamepadKey(VMOUSE_KEY_B, isDown = true)!!
        assertEquals(VMOUSE_BTN_LEFT or VMOUSE_BTN_RIGHT, right.buttonsMask)
        val osk = vm.onGamepadKey(VMOUSE_KEY_Y, isDown = true)!!
        assertTrue(osk.toggleOsk)

        vm.setSessionMode(SessionMode.GAME)
        assertEquals(0, vm.activeButtons)
    }

    @Test
    fun `isKnownAndroidHandheldHardware identifies handheld hardware strictly for host telemetry`() {
        assertTrue(isKnownAndroidHandheldHardware("AYN", "Odin2", "odin2"))
        assertTrue(isKnownAndroidHandheldHardware("Retroid", "Pocket 5", "rp5"))
        assertTrue(isKnownAndroidHandheldHardware("Razer", "Razer Edge WiFi", "edge"))
        assertTrue(isKnownAndroidHandheldHardware("Logitech", "GR0006", "gcloud"))
        assertFalse(isKnownAndroidHandheldHardware("Google", "Pixel 9", "tokay"))
    }

    @Test
    fun `FastTrackOnboarding stays within 2 taps`() {
        val fastWithPad = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = "DualSense")
        assertEquals(FastTrackCompletionAction.BIND_PAD_AND_START_PLAYING, fastWithPad.primaryAction)
        assertTrue(fastWithPad.estimatedTapsToPlay <= 2)

        val fastTouch = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = null)
        assertEquals(FastTrackCompletionAction.START_PLAYING, fastTouch.primaryAction)
        assertTrue(fastTouch.estimatedTapsToPlay <= 2)
    }
}
