// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightLaunchOptionsTest {
    @Test
    fun `surroundAudioInfoFor encodes stereo, 5_1, and 7_1 channel masks accurately`() {
        assertEquals((0x03 shl 16) or 2, surroundAudioInfoFor(2))
        assertEquals((0x03 shl 16) or 2, surroundAudioInfoFor(0))
        assertEquals((0x3F shl 16) or 6, surroundAudioInfoFor(6))
        assertEquals((0x63F shl 16) or 8, surroundAudioInfoFor(8))
    }

    @Test
    fun `appAsset builds canonical Moonlight cover-art URL`() {
        val url = appAsset("192.168.1.10", 47984, "uid-1", "app-42")
        assertTrue(url.startsWith("https://192.168.1.10:47984/appasset?"))
        assertTrue(url.contains("uniqueid=uid-1"))
        assertTrue(url.contains("appid=app-42"))
        assertTrue(url.contains("AssetType=2"))
        assertTrue(url.contains("AssetIdx=0"))
    }
}
