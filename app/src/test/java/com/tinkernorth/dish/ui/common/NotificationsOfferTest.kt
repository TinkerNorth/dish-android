// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsOfferTest {
    private fun playing(vararg slots: String) = PlayState(DishPresence.ON_SCREEN, playing = slots.toSet())

    @Test
    fun `the first Direct pad to play while Dish's notifications are off brings the offer`() {
        assertTrue(notificationsOfferIsDue(playing(DIRECT_SLOT), NotificationAccess.OFF_FOR_DISH, answered = false))
    }

    @Test
    fun `a streaming notification switched off brings it too`() {
        assertTrue(notificationsOfferIsDue(playing(DIRECT_SLOT), NotificationAccess.OFF_FOR_STREAMING, answered = false))
    }

    @Test
    fun `an offer answered once is not made again`() {
        assertFalse(notificationsOfferIsDue(playing(DIRECT_SLOT), NotificationAccess.OFF_FOR_DISH, answered = true))
    }

    @Test
    fun `with notifications allowed there is nothing to offer`() {
        assertFalse(notificationsOfferIsDue(playing(DIRECT_SLOT), NotificationAccess.ALLOWED, answered = false))
    }

    @Test
    fun `a pad Android feeds the window is not a Direct connection`() {
        assertFalse(notificationsOfferIsDue(playing(FRAMEWORK_SLOT), NotificationAccess.OFF_FOR_DISH, answered = false))
    }

    @Test
    fun `with nothing playing nothing is offered`() {
        assertFalse(notificationsOfferIsDue(playing(), NotificationAccess.OFF_FOR_DISH, answered = false))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
        const val FRAMEWORK_SLOT = "7"
    }
}
