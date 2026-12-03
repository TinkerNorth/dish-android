// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.ui.common.NotificationsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `with notifications allowed the card says so and leads to Android's settings for them`() {
        assertEquals(
            NotificationsRow(R.string.settings_notifications_on, R.string.settings_notifications_manage),
            notificationsRowFor(NotificationAccess.ALLOWED, NotificationsRoute.DISH_SETTINGS),
        )
    }

    @Test
    fun `with notifications off and Android still prompting the button turns them on`() {
        assertEquals(
            NotificationsRow(R.string.settings_notifications_off, R.string.settings_notifications_turn_on),
            notificationsRowFor(NotificationAccess.OFF_FOR_DISH, NotificationsRoute.PROMPT),
        )
    }

    @Test
    fun `once Android stops prompting the button says it goes to Android's settings`() {
        assertEquals(
            NotificationsRow(R.string.settings_notifications_off, R.string.settings_notifications_turn_on_in_android),
            notificationsRowFor(NotificationAccess.OFF_FOR_DISH, NotificationsRoute.DISH_SETTINGS),
        )
    }

    @Test
    fun `a streaming notification switched off is named, and switched on in Android's settings`() {
        assertEquals(
            NotificationsRow(R.string.settings_notifications_streaming_off, R.string.settings_notifications_turn_on_in_android),
            notificationsRowFor(NotificationAccess.OFF_FOR_STREAMING, NotificationsRoute.CHANNEL_SETTINGS),
        )
    }

    @Test
    fun `each state of notifications has words of its own`() {
        val states =
            NotificationAccess.entries
                .map { access -> notificationsRowFor(access, NotificationsRoute.PROMPT).stateRes }
                .toSet()

        assertEquals(NotificationAccess.entries.size, states.size)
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
