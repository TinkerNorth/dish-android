// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.endReasonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SystemBroadcastRegistrationTest {
    private val projectRoot: File =
        listOf(File("app"), File("."))
            .first { File(it, "src/main").isDirectory }

    @Test
    fun `all 5 system broadcast receivers register with RECEIVER_EXPORTED and audio focus uses USAGE_GAME`() {
        val receivers =
            listOf(
                "src/main/java/com/tinkernorth/dish/composer/ScreenSoundFocus.kt",
                "src/main/java/com/tinkernorth/dish/source/sensor/PhoneBatterySource.kt",
                "src/main/java/com/tinkernorth/dish/source/sensor/PhysicalBatterySource.kt",
                "src/main/java/com/tinkernorth/dish/source/system/PhoneFactsReader.kt",
                "src/main/java/com/tinkernorth/dish/source/notification/NotificationAccess.kt",
            )
        for (path in receivers) {
            val content = File(projectRoot, path).readText()
            assertTrue("$path must use ContextCompat.RECEIVER_EXPORTED for system broadcasts", content.contains("RECEIVER_EXPORTED"))
            assertFalse("$path must not use RECEIVER_NOT_EXPORTED for system broadcasts", content.contains("RECEIVER_NOT_EXPORTED"))
        }
        val soundFocus = File(projectRoot, "src/main/java/com/tinkernorth/dish/composer/ScreenSoundFocus.kt").readText()
        assertTrue("ScreenSoundFocus must request AudioAttributes.USAGE_GAME", soundFocus.contains("AudioAttributes.USAGE_GAME"))
        assertFalse("ScreenSoundFocus must not request USAGE_MEDIA", soundFocus.contains("AudioAttributes.USAGE_MEDIA"))
    }

    @Test
    fun `EndReason ADMIN_STOPPED wire 14 round-trips cleanly`() {
        assertEquals(EndReason.ADMIN_STOPPED, endReasonOf(14))
        assertEquals(EndReason.ADMIN_STOPPED, endReasonOf("adminStopped"))
        assertEquals(14, EndReason.ADMIN_STOPPED.wire)
        assertEquals("adminStopped", EndReason.ADMIN_STOPPED.word)
    }
}
