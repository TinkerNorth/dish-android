// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.source.notification.NotificationAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsAskTest {
    @Test
    fun `Android prompts an app that has not asked yet`() {
        assertTrue(androidStillPrompts(askedBefore = false, offersRationale = false))
    }

    @Test
    fun `after one refusal Android prompts once more, and offers a rationale`() {
        assertTrue(androidStillPrompts(askedBefore = true, offersRationale = true))
    }

    @Test
    fun `after a second refusal Android answers for the person and shows nothing`() {
        assertFalse(androidStillPrompts(askedBefore = true, offersRationale = false))
    }

    @Test
    fun `notifications off for Dish go through Android's prompt while it still shows`() {
        assertEquals(
            NotificationsRoute.PROMPT,
            notificationsRouteFor(NotificationAccess.OFF_FOR_DISH, sdkInt = FIRST_PROMPT_SDK, stillPrompts = true),
        )
    }

    @Test
    fun `once Android stops prompting Dish's notification settings are the way`() {
        assertEquals(
            NotificationsRoute.DISH_SETTINGS,
            notificationsRouteFor(NotificationAccess.OFF_FOR_DISH, sdkInt = NEWEST_SDK, stillPrompts = false),
        )
    }

    @Test
    fun `an Android without the prompt sends a person to Dish's notification settings`() {
        assertEquals(
            NotificationsRoute.DISH_SETTINGS,
            notificationsRouteFor(NotificationAccess.OFF_FOR_DISH, sdkInt = FIRST_PROMPT_SDK - 1, stillPrompts = true),
        )
    }

    @Test
    fun `a streaming notification switched off is switched on in its own channel, which no prompt reaches`() {
        for (sdkInt in listOf(FIRST_CHANNEL_SDK, FIRST_PROMPT_SDK, NEWEST_SDK)) {
            assertEquals(
                NotificationsRoute.CHANNEL_SETTINGS,
                notificationsRouteFor(NotificationAccess.OFF_FOR_STREAMING, sdkInt, stillPrompts = true),
            )
        }
    }

    @Test
    fun `with notifications allowed the way leads to Dish's notification settings, to manage them`() {
        assertEquals(
            NotificationsRoute.DISH_SETTINGS,
            notificationsRouteFor(NotificationAccess.ALLOWED, sdkInt = NEWEST_SDK, stillPrompts = true),
        )
    }

    private companion object {
        const val FIRST_CHANNEL_SDK = 26
        const val FIRST_PROMPT_SDK = 33
        const val NEWEST_SDK = 37
    }
}
