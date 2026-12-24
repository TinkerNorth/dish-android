// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDecisionsTest {
    private val tv = ScreenPlace.Cast("cast:8f3a", "TV")

    private fun state(
        video: ScreenPlace = ScreenPlace.Nowhere,
        audio: ScreenPlace = ScreenPlace.Nowhere,
        app: String? = "playnite",
    ) = ScreenState(epoch = 1, app = app?.let { CurrentApp(it, starting = false) }, video = video, audio = audio)

    private fun stream(
        id: Long,
        sound: Boolean = true,
    ) = ScreenStream(id, 9880, "00".repeat(16), MediaCipher.CHACHA20_POLY1305, null, sound, 1, 1000)

    @Test
    fun `playing here brings the sound with the picture`() {
        val wish = screenWishFor(state(app = null), ScreenAsk.PlayHere("desktop"))
        assertEquals(ScreenWish("desktop", "self", "picture"), wish)
        assertTrue(wish.landsHere)
        val takenOver = state(ScreenPlace.AnotherDevice, ScreenPlace.AnotherDevice)
        assertEquals("picture", screenWishFor(takenOver, ScreenAsk.PlayHere("playnite")).audio)
    }

    @Test
    fun `a sound someone put elsewhere stays where it was read`() {
        assertEquals("none", screenWishFor(state(ScreenPlace.Here, ScreenPlace.Nowhere), ScreenAsk.PlayHere("desktop")).audio)
        assertEquals("other", screenWishFor(state(ScreenPlace.Here, ScreenPlace.AnotherDevice), ScreenAsk.PlayHere("desktop")).audio)
        assertEquals("self", screenWishFor(state(tv, ScreenPlace.Here), ScreenAsk.PlayOnCast("desktop", "cast:1")).audio)
    }

    @Test
    fun `the sound moves alone, and the picture is sent back as it was read`() {
        val onATv = state(ScreenPlace.AnotherDevice, ScreenPlace.AnotherDevice)
        assertEquals(ScreenWish("playnite", "other", "self"), screenWishFor(onATv, ScreenAsk.TakeTheSoundHere))
        val split = state(ScreenPlace.AnotherDevice, ScreenPlace.Here)
        assertEquals(ScreenWish("playnite", "other", "picture"), screenWishFor(split, ScreenAsk.GiveTheSoundBack))
        assertEquals("cast:8f3a", screenWishFor(state(tv, tv), ScreenAsk.TakeTheSoundHere).video)
    }

    @Test
    fun `stopping the picture names the current app, or the desktop when there is none`() {
        val wish = screenWishFor(state(ScreenPlace.Here, ScreenPlace.Here), ScreenAsk.StopThePicture)
        assertEquals(ScreenWish("playnite", "none", "picture"), wish)
        assertFalse(wish.landsHere)
        assertEquals("desktop", screenWishFor(state(app = null), ScreenAsk.StopThePicture).app)
    }

    @Test
    fun `a cast device takes the picture and its sound`() {
        val wish = screenWishFor(state(ScreenPlace.Here, ScreenPlace.Here), ScreenAsk.PlayOnCast("playnite", "cast:8f3a"))
        assertEquals(ScreenWish("playnite", "cast:8f3a", "picture"), wish)
        assertFalse(wish.landsHere)
    }

    @Test
    fun `the viewer follows the stream, and never opens one twice`() {
        assertEquals(ViewerStep.Nothing, viewerStepFor(hasViewer = false, openId = null, spentId = null, stream(7)))
        assertEquals(ViewerStep.Open(stream(7)), viewerStepFor(hasViewer = true, openId = null, spentId = null, stream(7)))
        assertEquals(ViewerStep.Keep(stream(7, false)), viewerStepFor(hasViewer = true, openId = 7, spentId = 7, stream(7, false)))
        assertEquals(ViewerStep.Open(stream(8)), viewerStepFor(hasViewer = true, openId = 7, spentId = 7, stream(8)))
        assertEquals(ViewerStep.Nothing, viewerStepFor(hasViewer = true, openId = null, spentId = 7, stream(7)))
        assertEquals(ViewerStep.Close, viewerStepFor(hasViewer = true, openId = 7, spentId = 7, null))
    }
}
