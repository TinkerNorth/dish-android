// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.app.Notification
import android.app.NotificationManager
import com.tinkernorth.dish.source.notification.SOUND_NOTIFICATION_ID
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundNotificationKeysTest {
    private val shade = mutableMapOf<Pair<String?, Int>, Notification>()
    private val manager =
        mockk<NotificationManager> {
            every { notify(any(), any(), any()) } answers { shade[firstArg<String?>() to secondArg()] = thirdArg() }
            every { cancel(any(), any()) } answers { shade.remove(firstArg<String?>() to secondArg<Int>()) }
            every { cancel(any()) } answers { shade.remove(null to firstArg<Int>()) }
        }
    private val theServices = null to SOUND_NOTIFICATION_ID
    private val posted = Notification()

    // A controller joins a PC's sound: the service moves on to the controllers' notification, and
    // Android takes the one it left down after Dish has posted the sound's again.
    @Test
    fun `the sound's notification outlives Android's late cancel of the service's own`() {
        shade[theServices] = Notification()

        manager.postSound(posted)
        shade.remove(theServices)

        assertEquals(listOf(posted), shade.values.toList())
        assertEquals("the id a person's phone knows it by", SOUND_NOTIFICATION_ID, shade.keys.single().second)
    }

    @Test
    fun `posting the sound's notification replaces the one a service left behind`() {
        shade[theServices] = Notification()

        manager.postSound(posted)

        assertEquals(listOf(posted), shade.values.toList())
    }

    @Test
    fun `cancelling the sound's notification takes down the service's and the posted one`() {
        manager.postSound(posted)
        shade[theServices] = Notification()

        manager.cancelSound()

        assertEquals(emptyMap<Pair<String?, Int>, Notification>(), shade)
    }
}
