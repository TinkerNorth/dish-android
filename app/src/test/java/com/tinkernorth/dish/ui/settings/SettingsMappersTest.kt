// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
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
    fun `with notifications off a behavior that carries on warns that Dish cannot say so`() {
        assertTrue(warnsNotificationsAreOff(LeaveBehavior.BACKGROUND, notificationsOn = false))
        assertTrue(warnsNotificationsAreOff(LeaveBehavior.TILE, notificationsOn = false))
    }

    @Test
    fun `pausing needs no notification, so it never warns`() {
        assertFalse(warnsNotificationsAreOff(LeaveBehavior.PAUSE, notificationsOn = false))
    }

    @Test
    fun `with notifications on nothing warns`() {
        for (behavior in LeaveBehavior.entries) {
            assertFalse(behavior.name, warnsNotificationsAreOff(behavior, notificationsOn = true))
        }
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
