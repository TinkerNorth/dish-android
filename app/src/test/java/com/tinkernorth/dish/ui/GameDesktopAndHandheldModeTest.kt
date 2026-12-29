// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import android.view.KeyEvent
import com.tinkernorth.dish.composer.DesktopTouchStyle
import com.tinkernorth.dish.composer.PlayVirtualMouseController
import com.tinkernorth.dish.composer.VMOUSE_BTN_LEFT
import com.tinkernorth.dish.composer.VMOUSE_BTN_RIGHT
import com.tinkernorth.dish.composer.VMOUSE_KEY_A
import com.tinkernorth.dish.composer.VMOUSE_KEY_B
import com.tinkernorth.dish.composer.VMOUSE_KEY_Y
import com.tinkernorth.dish.composer.defaultDesktopTouchStyle
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.ui.screens.AppLibraryFilter
import com.tinkernorth.dish.ui.screens.appLibraryColumnsFor
import com.tinkernorth.dish.ui.screens.filterAppLibraryTiles
import com.tinkernorth.dish.ui.setup.FastTrackCompletionAction
import com.tinkernorth.dish.ui.setup.resolveFastTrackPlan
import com.tinkernorth.dish.ui.tv.PlayChordEvent
import com.tinkernorth.dish.ui.tv.PlayChordTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDesktopAndHandheldModeTest {
    @Test
    fun `PlayChordTracker fires overlay on LB+RB+Select+Start and Select+Start 600ms, toggles mode on Start 800ms`() {
        val tracker = PlayChordTracker(overlayHoldMs = 600L, modeToggleHoldMs = 800L)

        // Four-button immediate chord.
        assertEquals(PlayChordEvent.NONE, tracker.onKeyEvent(KeyEvent.KEYCODE_BUTTON_L1, true, 100L))
        assertEquals(PlayChordEvent.NONE, tracker.onKeyEvent(KeyEvent.KEYCODE_BUTTON_R1, true, 105L))
        assertEquals(PlayChordEvent.NONE, tracker.onKeyEvent(KeyEvent.KEYCODE_BUTTON_SELECT, true, 110L))
        assertEquals(PlayChordEvent.SUMMON_OVERLAY, tracker.onKeyEvent(KeyEvent.KEYCODE_BUTTON_START, true, 115L))

        tracker.reset()
        // Hold Start 800 ms toggles Game <-> Desktop Mode.
        assertEquals(PlayChordEvent.NONE, tracker.onKeyEvent(KeyEvent.KEYCODE_BUTTON_START, true, 1_000L))
        assertEquals(PlayChordEvent.NONE, tracker.checkHoldTimers(1_500L))
        assertEquals(PlayChordEvent.TOGGLE_SESSION_MODE, tracker.checkHoldTimers(1_800L))
        assertEquals(PlayChordEvent.NONE, tracker.checkHoldTimers(2_000L))
    }

    @Test
    fun `PlayVirtualMouseController moves cursor, clicks, scrolls, toggles OSK, and resets in Game mode`() {
        assertEquals(DesktopTouchStyle.DIRECT_TOUCH, defaultDesktopTouchStyle(isTablet = true))
        assertEquals(DesktopTouchStyle.TRACKPAD, defaultDesktopTouchStyle(isTablet = false))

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
    fun `AppLibraryScreen filters launchers vs games and FastTrackOnboarding stays within 2 taps`() {
        val apps =
            listOf(
                ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false),
                ScreenApp("steam", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = true),
                ScreenApp("hades", ScreenAppKind.OTHER, "Hades II", running = false, category = "game", hasArt = true),
            )
        assertEquals(3, filterAppLibraryTiles(apps, AppLibraryFilter.RECENT).size)
        assertEquals(listOf("desktop", "steam"), filterAppLibraryTiles(apps, AppLibraryFilter.LAUNCHERS).map { it.id })
        assertEquals(listOf("hades"), filterAppLibraryTiles(apps, AppLibraryFilter.GAMES).map { it.id })
        assertEquals(5, appLibraryColumnsFor(isTelevision = true, isTablet = false))
        assertEquals(4, appLibraryColumnsFor(isTelevision = false, isTablet = true))
        assertEquals(2, appLibraryColumnsFor(isTelevision = false, isTablet = false))

        val fastWithPad = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = "DualSense")
        assertEquals(FastTrackCompletionAction.BIND_PAD_AND_START_PLAYING, fastWithPad.primaryAction)
        assertTrue(fastWithPad.estimatedTapsToPlay <= 2)

        val fastTouch = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = null)
        assertEquals(FastTrackCompletionAction.START_PLAYING, fastTouch.primaryAction)
        assertTrue(fastTouch.estimatedTapsToPlay <= 2)
    }
}
