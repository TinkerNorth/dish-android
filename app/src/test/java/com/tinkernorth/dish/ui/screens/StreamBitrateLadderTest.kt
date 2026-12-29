// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamBitrateLadderTest {
    @Test
    fun `canonical 11-stop bitrate ladder matches D-105 exactly`() {
        assertEquals(
            listOf(0, 5, 10, 20, 35, 50, 80, 100, 150, 200, 250),
            STREAM_BITRATE_PRESETS_MBPS,
        )
        assertEquals(11, STREAM_BITRATE_PRESETS_MBPS.size)
        assertEquals(STREAM_BITRATE_AUTO_MBPS, STREAM_BITRATE_PRESETS_MBPS.first())
    }

    @Test
    fun `legacy saved bitrate values are detected as custom so they remain preserved until changed`() {
        val legacyValues = listOf(15, 25, 30, 40, 65, 120, 160, 180)
        for (legacy in legacyValues) {
            assertFalse("legacy $legacy Mbps must not be in canonical 11 stops", legacy in STREAM_BITRATE_PRESETS_MBPS)
            assertTrue(nearestStreamBitratePreset(legacy) in STREAM_BITRATE_PRESETS_MBPS)
        }
        assertEquals(0, nearestStreamBitratePreset(0))
        assertEquals(5, nearestStreamBitratePreset(5))
        assertEquals(150, nearestStreamBitratePreset(150))
        assertEquals(250, nearestStreamBitratePreset(250))
    }
}
