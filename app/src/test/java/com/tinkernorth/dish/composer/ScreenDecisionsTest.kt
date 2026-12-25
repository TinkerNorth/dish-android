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

    // Row 1 (phone/desktop): a tile, or Play on the page.
    @Test
    fun `a tile names the app, asks for self only when the picture is nowhere, and unmutes only when bringing the picture here`() {
        assertEquals(ScreenWish(app = "steam", video = "self"), screenWishFor(state(nowhere), ScreenAsk.Play("steam")))
        assertEquals(
            ScreenWish(app = "steam", video = "self", audio = "picture"),
            screenWishFor(state(nowhere, off), ScreenAsk.Play("steam")),
        )
        assertEquals(
            ScreenWish(app = "steam", video = "self"),
            screenWishFor(state(here), ScreenAsk.Play("steam"), holdsViewer = false),
        )
        for (read in listOf(
            state(here),
            state(here, off),
            state(other),
            state(other, off),
            state(other, alone(here)),
            state(tv),
            state(tv, off),
            state(tv, alone(here)),
        )) {
            assertEquals("$read", ScreenWish(app = "steam"), screenWishFor(read, ScreenAsk.Play("steam")))
        }
    }

    // Row 1 (TV): a tile on a television always brings the picture here and unmutes when route read none.
    @Test
    fun `playing here names the app and self, and restores audio only when muted`() {
        assertEquals(ScreenWish(app = "desktop", video = "self"), screenWishFor(state(app = null), ScreenAsk.PlayHere("desktop")))
        assertTrue(screenWishFor(state(app = null), ScreenAsk.PlayHere("desktop")).landsHere)
        for (place in listOf(nowhere, here, other, tv)) {
            assertEquals(ScreenWish(app = "playnite", video = "self"), screenWishFor(state(place), ScreenAsk.PlayHere("playnite")))
            assertEquals(
                ScreenWish(app = "playnite", video = "self", audio = "picture"),
                screenWishFor(state(place, off), ScreenAsk.PlayHere("playnite")),
            )
            assertEquals(
                ScreenWish(app = "playnite", video = "self"),
                screenWishFor(state(place, alone(here)), ScreenAsk.PlayHere("playnite")),
            )
        }
    }

    // Row 2: Show here, or this device under Show on.
    @Test
    fun `show here names desktop only when no app is current and restores audio only when muted`() {
        assertEquals(ScreenWish(app = "desktop", video = "self"), screenWishFor(state(app = null), ScreenAsk.ShowHere))
        assertEquals(ScreenWish(video = "self"), screenWishFor(state(other), ScreenAsk.ShowHere))
        assertEquals(ScreenWish(video = "self"), screenWishFor(state(tv, alone(here)), ScreenAsk.ShowHere))
        assertEquals(ScreenWish(video = "self", audio = "picture"), screenWishFor(state(tv, off), ScreenAsk.ShowHere))
        assertEquals(
            ScreenWish(video = "self"),
            screenWishFor(state(tv, ScreenSound(tv, route = null)), ScreenAsk.ShowHere),
        )
    }

    // Row 3: A TV under Show on.
    @Test
    fun `playing on a cast device names desktop only when no app is current and leaves audio out`() {
        assertEquals(ScreenWish(app = "desktop", video = "cast:8f3a"), screenWishFor(state(app = null), ScreenAsk.PlayOnCast("cast:8f3a")))
        val wish = screenWishFor(state(here), ScreenAsk.PlayOnCast("cast:8f3a"))
        assertEquals(ScreenWish(video = "cast:8f3a"), wish)
        assertFalse(wish.landsHere)
        assertEquals(ScreenWish(video = "cast:8f3a"), screenWishFor(state(tv, off), ScreenAsk.PlayOnCast("cast:8f3a")))
    }

    // Rows 4 & 5: Stop, Off under Show on, Back from play surface, leaving Dish, or unplayable picture.
    @Test
    fun `stopping the picture names no app and leaves audio out`() {
        for (read in listOf(state(here), state(other), state(tv, off), state(app = null))) {
            val wish = screenWishFor(read, ScreenAsk.StopThePicture)
            assertEquals("$read", ScreenWish(video = "none"), wish)
            assertFalse(wish.landsHere)
        }
    }

    // Row 6: Sound here on, or this device under Sound.
    @Test
    fun `taking the sound here names desktop only when no app is current and leaves video out`() {
        assertEquals(ScreenWish(app = "desktop", audio = "self"), screenWishFor(state(app = null), ScreenAsk.TakeTheSoundHere))
        assertEquals(ScreenWish(audio = "self"), screenWishFor(state(other), ScreenAsk.TakeTheSoundHere))
        assertEquals(ScreenWish(audio = "self"), screenWishFor(state(tv), ScreenAsk.TakeTheSoundHere))
        assertTrue(screenWishFor(state(tv), ScreenAsk.TakeTheSoundHere).landsHere)
    }

    // Row 7: Sound here off, Sound with the screen, or With the screen under Sound.
    @Test
    fun `giving the sound back names no app and leaves video out`() {
        for (read in listOf(state(other, alone(here)), state(tv, off), state(app = null))) {
            assertEquals("$read", ScreenWish(audio = "picture"), screenWishFor(read, ScreenAsk.GiveTheSoundBack))
        }
    }

    // Rows 8, 9 & 10: Off under Sound, system stopped sound, or another PC took this device.
    @Test
    fun `silencing the sound names no app and leaves video out`() {
        for (read in listOf(state(other, alone(here)), state(here), state(tv), state(app = null))) {
            assertEquals("$read", ScreenWish(audio = "none"), screenWishFor(read, ScreenAsk.SilenceTheSound))
        }
    }

    // Row 11: Putting right a state that puts the picture or sound here for a viewer not held.
    @Test
    fun `taking an unheld viewer off this device touches only what is here`() {
        assertEquals(ScreenWish(video = "none"), takeOffThisDeviceWish(state(here)))
        assertEquals(ScreenWish(video = "none"), takeOffThisDeviceWish(state(here, off)))
        assertEquals(ScreenWish(video = "none"), takeOffThisDeviceWish(state(here, alone(other))))
        assertEquals(ScreenWish(video = "none", audio = "none"), takeOffThisDeviceWish(state(here, alone(here))))
        assertEquals(ScreenWish(audio = "none"), takeOffThisDeviceWish(state(other, alone(here))))
        assertEquals(ScreenWish(audio = "none"), takeOffThisDeviceWish(state(tv, alone(here))))
        assertEquals(ScreenWish(audio = "none"), takeOffThisDeviceWish(state(nowhere, alone(here))))
        assertTrue(takeOffThisDeviceWish(state(other)).isEmpty)
        assertTrue(takeOffThisDeviceWish(state(nowhere)).isEmpty)
    }

    @Test
    fun `nothing is ever written that the person did not touch across every ask and state`() {
        val asks =
            listOf(
                ScreenAsk.Play("steam"),
                ScreenAsk.PlayHere("steam"),
                ScreenAsk.ShowHere,
                ScreenAsk.PlayOnCast("cast:8f3a"),
                ScreenAsk.StopThePicture,
                ScreenAsk.TakeTheSoundHere,
                ScreenAsk.GiveTheSoundBack,
                ScreenAsk.SilenceTheSound,
            )
        for (read in everyKindOfState()) {
            for (holds in listOf(true, false)) {
                for (ask in asks) assertTouchedOnly(read, holds, ask)
            }
        }
    }

    private fun everyKindOfState(): List<ScreenState> {
        val places = listOf(nowhere, here, other, tv)
        val routes = listOf(SoundRoute.WITH_THE_PICTURE, SoundRoute.ONE_DEVICE, SoundRoute.OFF, null)
        return listOf(null, "playnite").flatMap { app ->
            places.flatMap { video ->
                places.flatMap { audioOn ->
                    routes.map { route -> state(video = video, audio = ScreenSound(audioOn, route), app = app) }
                }
            }
        }
    }

    private fun assertTouchedOnly(
        read: ScreenState,
        holds: Boolean,
        ask: ScreenAsk,
    ) {
        val wish = screenWishFor(read, ask, holdsViewer = holds)
        assertFalse("empty write for $ask on $read", wish.isEmpty)
        assertFalse("wrote 'other' video for $ask on $read", wish.video == "other")
        assertFalse("wrote 'other' audio for $ask on $read", wish.audio == "other")
        val unmute = if (read.audio.route == SoundRoute.OFF) "picture" else null
        val desktopIfNone = if (read.app == null) "desktop" else null
        when (ask) {
            is ScreenAsk.Play -> {
                assertEquals("steam", wish.app)
                if (wish.video != "self") assertEquals(null, wish.audio) else assertEquals(unmute, wish.audio)
            }
            is ScreenAsk.PlayHere -> assertEquals(ScreenWish(app = "steam", video = "self", audio = unmute), wish)
            ScreenAsk.ShowHere -> assertEquals(ScreenWish(app = desktopIfNone, video = "self", audio = unmute), wish)
            is ScreenAsk.PlayOnCast -> assertEquals(ScreenWish(app = desktopIfNone, video = "cast:8f3a"), wish)
            ScreenAsk.StopThePicture -> assertEquals(ScreenWish(video = "none"), wish)
            ScreenAsk.TakeTheSoundHere -> assertEquals(ScreenWish(app = desktopIfNone, audio = "self"), wish)
            ScreenAsk.GiveTheSoundBack -> assertEquals(ScreenWish(audio = "picture"), wish)
            ScreenAsk.SilenceTheSound -> assertEquals(ScreenWish(audio = "none"), wish)
        }
    }

    @Test
    fun `a press for the sound fails only when an app is current and the sound is still nowhere`() {
        val silentOnTv = state(video = tv, audio = ScreenSound(nowhere, SoundRoute.WITH_THE_PICTURE))
        val heardOnTv = state(video = tv, audio = ScreenSound(tv, SoundRoute.WITH_THE_PICTURE))
        val noPicture = state(video = nowhere, audio = ScreenSound(nowhere, SoundRoute.WITH_THE_PICTURE))
        val exited = state(video = nowhere, audio = ScreenSound(nowhere, SoundRoute.WITH_THE_PICTURE), app = null)

        assertTrue(didSoundFail("self", null))
        assertTrue(didSoundFail("self", silentOnTv))
        assertTrue(didSoundFail("picture", silentOnTv))
        assertFalse(didSoundFail("picture", heardOnTv))
        assertFalse(didSoundFail("picture", noPicture))
        assertFalse(didSoundFail("self", exited))
        assertFalse(didSoundFail("none", silentOnTv))
        assertFalse(didSoundFail(null, silentOnTv))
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
