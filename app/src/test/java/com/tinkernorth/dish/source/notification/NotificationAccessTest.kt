// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationAccessTest {
    @Test
    fun `with notifications off for the whole app nothing of Dish's is shown, whatever the channel says`() {
        assertEquals(NotificationAccess.OFF_FOR_DISH, notificationAccessFor(appEnabled = false, streamingImportance = IMPORTANCE_LOW))
        assertEquals(NotificationAccess.OFF_FOR_DISH, notificationAccessFor(appEnabled = false, streamingImportance = IMPORTANCE_NONE))
    }

    @Test
    fun `with the app allowed and the streaming channel switched off the streaming notification is hidden`() {
        assertEquals(NotificationAccess.OFF_FOR_STREAMING, notificationAccessFor(appEnabled = true, streamingImportance = IMPORTANCE_NONE))
    }

    @Test
    fun `with the app allowed and the channel at any other importance it is shown`() {
        assertEquals(NotificationAccess.ALLOWED, notificationAccessFor(appEnabled = true, streamingImportance = IMPORTANCE_LOW))
        assertEquals(NotificationAccess.ALLOWED, notificationAccessFor(appEnabled = true, streamingImportance = IMPORTANCE_MIN))
    }

    @Test
    fun `an Android without channels, or a channel not made yet, leaves it to the app's own switch`() {
        assertEquals(NotificationAccess.ALLOWED, notificationAccessFor(appEnabled = true, streamingImportance = null))
    }

    @Test
    fun `Android has a prompt for notifications from 13, and none before`() {
        assertTrue(hasNotificationPrompt(sdkInt = 33))
        assertTrue(hasNotificationPrompt(sdkInt = 37))
        assertFalse(hasNotificationPrompt(sdkInt = 32))
    }

    @Test
    fun `the importance that means switched off is the platform's`() {
        assertEquals(NotificationManager.IMPORTANCE_NONE, IMPORTANCE_NONE)
    }

    @Test
    fun `every channel has an id of its own, and they are the ids phones already hold`() {
        assertEquals(listOf("dish.streaming", "dish.sound", "dish.moonlight", "dish.leaving"), DISH_CHANNELS.map(ChannelSpec::id))
    }

    @Test
    fun `the session channels are quiet, and the leaving one pops up without a sound`() {
        val byId = DISH_CHANNELS.associateBy(ChannelSpec::id)

        assertEquals(NotificationManager.IMPORTANCE_LOW, byId.getValue(STREAMING_CHANNEL).importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, byId.getValue(SOUND_CHANNEL).importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, byId.getValue(MOONLIGHT_CHANNEL).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, byId.getValue(LEAVING_CHANNEL).importance)
        assertTrue(byId.getValue(LEAVING_CHANNEL).isSilent)
    }

    private companion object {
        const val IMPORTANCE_LOW = NotificationManager.IMPORTANCE_LOW
        const val IMPORTANCE_MIN = NotificationManager.IMPORTANCE_MIN
    }
}
