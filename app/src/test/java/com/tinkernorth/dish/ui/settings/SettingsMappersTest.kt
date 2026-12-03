// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.system.TileSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMappersTest {
    @Test
    fun `every theme chip round trips through its mode`() {
        for (mode in ThemeMode.entries) {
            assertEquals(mode.name, mode, themeModeForChip(chipForThemeMode(mode)))
        }
    }

    @Test
    fun `each chip names its own mode`() {
        assertEquals(ThemeMode.LIGHT, themeModeForChip(R.id.chipThemeLight))
        assertEquals(ThemeMode.DARK, themeModeForChip(R.id.chipThemeDark))
        assertEquals(ThemeMode.SYSTEM, themeModeForChip(R.id.chipThemeSystem))
    }

    @Test
    fun `an empty selection or a foreign id is no mode`() {
        assertNull(themeModeForChip(null))
        assertNull(themeModeForChip(R.id.chipGroupTheme))
    }

    @Test
    fun `every leave chip round trips through its behavior`() {
        for (behavior in LeaveBehavior.entries) {
            assertEquals(behavior.name, behavior, leaveBehaviorForChip(chipForLeaveBehavior(behavior)))
        }
    }

    @Test
    fun `an empty selection or a foreign id is no leave behavior`() {
        assertNull(leaveBehaviorForChip(null))
        assertNull(leaveBehaviorForChip(R.id.chipGroupLeave))
    }

    @Test
    fun `a phone that floats shows the stored choice as it is`() {
        for (behavior in LeaveBehavior.entries) {
            assertEquals(behavior, leaveBehaviorShown(behavior, FLOATS))
        }
    }

    @Test
    fun `a phone that cannot float shows a stored tile as pause, which is how it behaves`() {
        assertEquals(LeaveBehavior.PAUSE, leaveBehaviorShown(LeaveBehavior.TILE, NO_TILE))
        assertEquals(LeaveBehavior.BACKGROUND, leaveBehaviorShown(LeaveBehavior.BACKGROUND, NO_TILE))
    }

    @Test
    fun `pausing says the controllers pause`() {
        assertEquals(LeaveDetail.Plain(R.string.settings_leave_pause_detail), leaveDetailFor(LeaveBehavior.PAUSE, FLOATS))
    }

    @Test
    fun `the tile says Dish shrinks by itself where Android floats it on leave`() {
        assertEquals(LeaveDetail.Plain(R.string.settings_leave_tile_detail), leaveDetailFor(LeaveBehavior.TILE, FLOATS))
    }

    @Test
    fun `the tile says to tap the pill where Android only floats by hand`() {
        val byHand = LeaveDetail.Plain(R.string.settings_leave_tile_detail_by_hand)

        assertEquals(byHand, leaveDetailFor(LeaveBehavior.TILE, FLOATS_BY_HAND_ONLY))
    }

    @Test
    fun `background play names the minutes it waits for input before it stops`() {
        val detail = leaveDetailFor(LeaveBehavior.BACKGROUND, FLOATS)

        assertEquals(LeaveDetail.WithMinutes(R.plurals.settings_leave_background_detail, IDLE_STOP_MINUTES), detail)
    }

    @Test
    fun `with notifications off for Dish a behavior that carries on warns that Dish cannot say so`() {
        assertEquals(LeaveWarning.NOTIFICATIONS_OFF, leaveWarningFor(LeaveBehavior.BACKGROUND, NotificationAccess.OFF_FOR_DISH))
        assertEquals(LeaveWarning.NOTIFICATIONS_OFF, leaveWarningFor(LeaveBehavior.TILE, NotificationAccess.OFF_FOR_DISH))
    }

    @Test
    fun `with only the streaming notification switched off the warning names that one`() {
        assertEquals(LeaveWarning.STREAMING_NOTICE_OFF, leaveWarningFor(LeaveBehavior.BACKGROUND, NotificationAccess.OFF_FOR_STREAMING))
        assertEquals(LeaveWarning.STREAMING_NOTICE_OFF, leaveWarningFor(LeaveBehavior.TILE, NotificationAccess.OFF_FOR_STREAMING))
    }

    @Test
    fun `pausing needs no notification, so it never warns`() {
        for (access in NotificationAccess.entries) {
            assertEquals(access.name, LeaveWarning.NONE, leaveWarningFor(LeaveBehavior.PAUSE, access))
        }
    }

    @Test
    fun `with the notification allowed nothing warns`() {
        for (behavior in LeaveBehavior.entries) {
            assertEquals(behavior.name, LeaveWarning.NONE, leaveWarningFor(behavior, NotificationAccess.ALLOWED))
        }
    }

    @Test
    fun `choosing a behavior that carries on asks for notifications where Android has a prompt and Dish is switched off`() {
        assertTrue(asksForNotifications(LeaveBehavior.BACKGROUND, NotificationAccess.OFF_FOR_DISH, sdkInt = 33))
        assertTrue(asksForNotifications(LeaveBehavior.TILE, NotificationAccess.OFF_FOR_DISH, sdkInt = 37))
    }

    @Test
    fun `an Android without the prompt is never asked`() {
        assertFalse(asksForNotifications(LeaveBehavior.BACKGROUND, NotificationAccess.OFF_FOR_DISH, sdkInt = 32))
    }

    @Test
    fun `a channel a person switched off is theirs to switch on, so no prompt is raised for it`() {
        assertFalse(asksForNotifications(LeaveBehavior.BACKGROUND, NotificationAccess.OFF_FOR_STREAMING, sdkInt = 37))
    }

    @Test
    fun `pausing, or notifications already allowed, asks for nothing`() {
        assertFalse(asksForNotifications(LeaveBehavior.PAUSE, NotificationAccess.OFF_FOR_DISH, sdkInt = 37))
        assertFalse(asksForNotifications(LeaveBehavior.BACKGROUND, NotificationAccess.ALLOWED, sdkInt = 37))
    }

    @Test
    fun `the privacy host drops the scheme and the trailing slash`() {
        assertEquals("tinkernorth.com/privacy", hostOf("https://tinkernorth.com/privacy/"))
        assertEquals("tinkernorth.com", hostOf("http://tinkernorth.com"))
    }

    @Test
    fun `a bare host is left alone`() {
        assertEquals("tinkernorth.com", hostOf("tinkernorth.com"))
    }

    private companion object {
        val FLOATS = TileSupport(canFloat = true, floatsOnLeave = true)
        val FLOATS_BY_HAND_ONLY = TileSupport(canFloat = true, floatsOnLeave = false)
        val NO_TILE = TileSupport(canFloat = false, floatsOnLeave = false)
    }
}
