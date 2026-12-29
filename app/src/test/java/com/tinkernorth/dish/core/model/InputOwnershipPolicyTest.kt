// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputOwnershipPolicyTest {
    @Test
    fun `phone and tablet never let gamepads navigate UI and suppress Game Mode Start intercept`() {
        val policy = inputOwnershipPolicyFor(isTelevision = false)
        assertEquals(AndroidFormFactor.PHONE_TABLET, policy.formFactor)
        assertFalse(policy.gamepadNavigatesUi)
        assertFalse(policy.tvRemoteNavigatesUi)
        assertTrue(policy.guardModalWindowsFromGamepad)

        // LH-AND-14: Game Mode on non-TV gets 0 ms physical Start latency.
        val gameFlags = policy.nativePlayInterceptFlags(surfaceActive = true, sessionMode = SessionMode.GAME, overlayOpen = false)
        assertEquals(PlayInterceptFlags(active = false, desktopMode = false, overlayOpen = false), gameFlags)

        // Desktop Mode on phone/tablet still intercepts stick-mouse and chord toggles.
        val desktopFlags = policy.nativePlayInterceptFlags(surfaceActive = true, sessionMode = SessionMode.DESKTOP, overlayOpen = false)
        assertEquals(PlayInterceptFlags(active = true, desktopMode = true, overlayOpen = false), desktopFlags)

        // Overlay open passes overlayOpen = true while keeping intercept inactive in Game Mode.
        val overlayFlags = policy.nativePlayInterceptFlags(surfaceActive = true, sessionMode = SessionMode.GAME, overlayOpen = true)
        assertEquals(PlayInterceptFlags(active = false, desktopMode = false, overlayOpen = true), overlayFlags)
    }

    @Test
    fun `television keeps native Play chords active in both Game and Desktop modes`() {
        val policy = inputOwnershipPolicyFor(isTelevision = true)
        assertEquals(AndroidFormFactor.TELEVISION, policy.formFactor)
        assertFalse(policy.gamepadNavigatesUi)
        assertTrue(policy.tvRemoteNavigatesUi)
        assertFalse(policy.guardModalWindowsFromGamepad)

        val gameFlags = policy.nativePlayInterceptFlags(surfaceActive = true, sessionMode = SessionMode.GAME, overlayOpen = false)
        assertEquals(PlayInterceptFlags(active = true, desktopMode = false, overlayOpen = false), gameFlags)

        val desktopFlags = policy.nativePlayInterceptFlags(surfaceActive = true, sessionMode = SessionMode.DESKTOP, overlayOpen = false)
        assertEquals(PlayInterceptFlags(active = true, desktopMode = true, overlayOpen = false), desktopFlags)

        val inactiveFlags = policy.nativePlayInterceptFlags(surfaceActive = false, sessionMode = SessionMode.DESKTOP, overlayOpen = false)
        assertEquals(PlayInterceptFlags(active = false, desktopMode = false, overlayOpen = false), inactiveFlags)
    }
}
