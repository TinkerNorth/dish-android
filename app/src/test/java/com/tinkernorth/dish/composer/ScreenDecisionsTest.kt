// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDecisionsTest {
    private val tv = ScreenPlace.Cast("cast:8f3a", "TV")
    private val nowhere = ScreenPlace.Nowhere
    private val here = ScreenPlace.Here
    private val other = ScreenPlace.AnotherDevice

    private fun withThePicture(place: ScreenPlace) = ScreenSound(place, SoundRoute.WITH_THE_PICTURE)

    private fun alone(place: ScreenPlace) = ScreenSound(place, SoundRoute.ONE_DEVICE)

    private val off = ScreenSound(nowhere, SoundRoute.OFF)

    private fun state(
        video: ScreenPlace = nowhere,
        audio: ScreenSound = withThePicture(video),
        app: String? = "playnite",
    ) = ScreenState(epoch = 1, app = app?.let { CurrentApp(it, starting = false) }, video = video, audio = audio)

    private fun stream(
        id: Long,
        sound: Boolean = true,
        tag: String = "a",
    ) = ScreenStream(id, 9880, "00".repeat(16), tag, MediaCipher.CHACHA20_POLY1305, null, sound, 1, 1000)

    @Test
    fun `the sound goes back as its route`() {
        val rows =
            listOf(
                withThePicture(nowhere) to "picture",
                withThePicture(here) to "picture",
                withThePicture(other) to "picture",
                withThePicture(tv) to "picture",
                alone(here) to "self",
                alone(other) to "other",
                // The PC cannot capture its sound now. Whose it was is not said, so no device is started.
                alone(nowhere) to "none",
                off to "none",
                ScreenSound(nowhere, null) to "none",
                ScreenSound(here, null) to "self",
                ScreenSound(other, null) to "other",
                ScreenSound(tv, null) to "picture",
            )
        for ((sound, sent) in rows) assertEquals("$sound", sent, soundAsRead(sound))
    }

    @Test
    fun `the picture goes back to where it was read`() {
        val rows = listOf(nowhere to "none", here to "self", other to "other", tv to "cast:8f3a")
        for ((place, sent) in rows) assertEquals("$place", sent, wishAsRead(state(place)).video)
    }

    @Test
    fun `playing here brings the sound with the picture`() {
        val wish = screenWishFor(state(app = null), ScreenAsk.PlayHere("desktop"))
        assertEquals(ScreenWish("desktop", "self", "picture"), wish)
        assertTrue(wish.landsHere)
        assertEquals("picture", screenWishFor(state(other), ScreenAsk.PlayHere("playnite")).audio)
    }

    @Test
    fun `a tile changes the app and leaves the picture and the sound where they are`() {
        val rows =
            listOf(
                state(nowhere) to ("self" to "picture"),
                state(nowhere, alone(here)) to ("self" to "self"),
                state(nowhere, alone(other)) to ("self" to "other"),
                state(here) to ("self" to "picture"),
                state(here, off) to ("self" to "none"),
                state(here, alone(other)) to ("self" to "other"),
                state(other) to ("other" to "picture"),
                state(other, off) to ("other" to "none"),
                state(other, alone(here)) to ("other" to "self"),
                state(other, alone(other)) to ("other" to "other"),
                state(tv) to ("cast:8f3a" to "picture"),
                state(tv, off) to ("cast:8f3a" to "none"),
                state(tv, alone(here)) to ("cast:8f3a" to "self"),
            )
        for ((read, sent) in rows) {
            val (video, audio) = sent
            assertEquals("$read", ScreenWish("steam", video, audio), screenWishFor(read, ScreenAsk.Play("steam")))
        }
    }

    @Test
    fun `playing here takes the picture from wherever it is`() {
        for (place in listOf(nowhere, here, other, tv)) {
            assertEquals("self", screenWishFor(state(place), ScreenAsk.PlayHere("desktop")).video)
        }
    }

    @Test
    fun `a sound that follows a picture elsewhere is never sent back as another device's`() {
        for (ask in listOf(ScreenAsk.Play("desktop"), ScreenAsk.PlayHere("desktop"), ScreenAsk.StopThePicture)) {
            assertEquals("$ask", "picture", screenWishFor(state(other), ask).audio)
        }
    }

    @Test
    fun `the sound moves alone, and the picture is sent back as it was read`() {
        assertEquals(ScreenWish("playnite", "other", "self"), screenWishFor(state(other), ScreenAsk.TakeTheSoundHere))
        assertEquals("cast:8f3a", screenWishFor(state(tv), ScreenAsk.TakeTheSoundHere).video)
        assertEquals(ScreenWish("playnite", "other", "picture"), screenWishFor(state(other, alone(here)), ScreenAsk.GiveTheSoundBack))
    }

    @Test
    fun `a sound that stopped here by no one's choice goes nowhere else`() {
        assertEquals(ScreenWish("playnite", "other", "none"), screenWishFor(state(other, alone(here)), ScreenAsk.SilenceTheSound))
        assertEquals(ScreenWish("playnite", "self", "none"), screenWishFor(state(here), ScreenAsk.SilenceTheSound))
    }

    @Test
    fun `stopping the picture names the current app, or the desktop when there is none`() {
        val wish = screenWishFor(state(here), ScreenAsk.StopThePicture)
        assertEquals(ScreenWish("playnite", "none", "picture"), wish)
        assertFalse(wish.landsHere)
        assertEquals("desktop", screenWishFor(state(app = null), ScreenAsk.StopThePicture).app)
    }

    @Test
    fun `a cast device takes the picture and its sound`() {
        val wish = screenWishFor(state(here), ScreenAsk.PlayOnCast("playnite", "cast:8f3a"))
        assertEquals(ScreenWish("playnite", "cast:8f3a", "picture"), wish)
        assertFalse(wish.landsHere)
    }

    @Test
    fun `taking a lost viewer off this device touches nothing else`() {
        val rows =
            listOf(
                state(here) to ("none" to "picture"),
                state(here, off) to ("none" to "none"),
                state(here, alone(other)) to ("none" to "other"),
                state(other, alone(here)) to ("other" to "none"),
                state(tv, alone(here)) to ("cast:8f3a" to "none"),
                state(nowhere, alone(here)) to ("none" to "none"),
                state(other) to ("other" to "picture"),
            )
        for ((read, sent) in rows) {
            val (video, audio) = sent
            assertEquals("$read", ScreenWish("playnite", video, audio), wishAsRead(withNothingHere(read)))
            assertFalse(withNothingHere(read).putsSomethingHere)
        }
    }

    @Test
    fun `the viewer opens what was made for it, once, and nothing else`() {
        assertEquals(ViewerStep.Nothing, viewerStepFor(null, null, emptySet(), stream(7)))
        assertEquals(ViewerStep.Open(stream(7)), viewerStepFor("a", null, emptySet(), stream(7)))
        assertEquals(ViewerStep.Keep(stream(7, false)), viewerStepFor("a", 7, setOf(7), stream(7, false)))
        assertEquals(ViewerStep.Open(stream(8)), viewerStepFor("a", 7, setOf(7), stream(8)))
        assertEquals(ViewerStep.Nothing, viewerStepFor("a", null, setOf(7), stream(7)))
        assertEquals(ViewerStep.Close, viewerStepFor("a", 7, setOf(7), null))
        // A stream of an earlier process, whose id says nothing.
        assertEquals(ViewerStep.Close, viewerStepFor("a", null, emptySet(), stream(7, tag = "b")))
        assertEquals(ViewerStep.Close, viewerStepFor("a", 7, setOf(7), stream(7, tag = "b")))
    }
}
