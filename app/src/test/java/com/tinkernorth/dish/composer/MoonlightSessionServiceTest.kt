// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.os.Build
import com.tinkernorth.dish.runtime.FOREGROUND_TYPE_CONNECTED_DEVICE
import com.tinkernorth.dish.runtime.FOREGROUND_TYPE_MEDIA_PLAYBACK
import com.tinkernorth.dish.runtime.FOREGROUND_TYPE_NONE
import com.tinkernorth.dish.runtime.moonlightForegroundTypesFor
import com.tinkernorth.dish.runtime.tryStartMoonlightForeground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightSessionServiceTest {
    @Test
    fun `Android 14 plus falls back from CONNECTED_DEVICE to MEDIA_PLAYBACK when SecurityException occurs`() {
        val candidates = moonlightForegroundTypesFor(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(listOf(FOREGROUND_TYPE_CONNECTED_DEVICE, FOREGROUND_TYPE_MEDIA_PLAYBACK), candidates)

        val attempted = mutableListOf<Int>()
        val started =
            tryStartMoonlightForeground(candidates) { fgsType ->
                attempted += fgsType
                fgsType == FOREGROUND_TYPE_MEDIA_PLAYBACK
            }
        assertTrue(started)
        assertEquals(listOf(FOREGROUND_TYPE_CONNECTED_DEVICE, FOREGROUND_TYPE_MEDIA_PLAYBACK), attempted)
    }

    @Test
    fun `returns false when every foreground service type is denied`() {
        val candidates = moonlightForegroundTypesFor(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        val started = tryStartMoonlightForeground(candidates) { false }
        assertFalse(started)
    }

    @Test
    fun `pre-Android 14 uses untyped foreground declaration`() {
        assertEquals(listOf(FOREGROUND_TYPE_NONE), moonlightForegroundTypesFor(Build.VERSION_CODES.TIRAMISU))
    }
}
