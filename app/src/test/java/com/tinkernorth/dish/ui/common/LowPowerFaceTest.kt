// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.lowpower.LowPowerManager
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.TileSupport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the dim shows under its clock. It says what the floating tile says, so a glance at a dimmed
 * phone answers the same question a glance at the tile does: what streams, and where. How to wake
 * it shows only for the dim's first moments: every lit pixel costs power and wears the panel. What
 * leaving Dish would cost the pads that play shows for as long as the dim lasts.
 */
class LowPowerFaceTest {
    @Test
    fun `the chip counts the seconds down only until the dim`() {
        val counting = LowPowerManager.ChromeState(phase = LowPowerManager.State.COUNTDOWN, countdownSeconds = 3)
        val dimmed = LowPowerManager.ChromeState(phase = LowPowerManager.State.ACTIVE)

        assertEquals(ChipFace(secondsUntilDim = 3, showsPill = false), chipFaceFor(counting))
        assertEquals(ChipFace(secondsUntilDim = null, showsPill = false), chipFaceFor(dimmed))
    }

    @Test
    fun `the chip shows the pill while a lit screen streams`() {
        val streaming = LowPowerManager.ChromeState(showStreamingHint = true)

        assertEquals(ChipFace(secondsUntilDim = null, showsPill = true), chipFaceFor(streaming))
    }

    @Test
    fun `the dim says what the tile says`() {
        val face = lowPowerFaceFor(STREAMING, ON_SCREEN_PAD_PLAYING, hintsShown = true)

        assertEquals(STREAMING, face.tile)
    }

    @Test
    fun `tap to wake shows while the hints do`() {
        val face = lowPowerFaceFor(NOTHING_STREAMING, NOTHING_PLAYING, hintsShown = true)

        assertTrue(face.showsTapToWake)
    }

    @Test
    fun `tap to wake goes dark with the hints`() {
        val face = lowPowerFaceFor(STREAMING, ON_SCREEN_PAD_PLAYING, hintsShown = false)

        assertFalse(face.showsTapToWake)
    }

    @Test
    fun `while a pad that needs Dish in front plays the dim says not to close Dish`() {
        val face = lowPowerFaceFor(STREAMING, ON_SCREEN_PAD_PLAYING, hintsShown = true)

        assertEquals(LowPowerNote.KEEP_DISH_OPEN, face.note)
    }

    @Test
    fun `the reminder to keep Dish open outlasts the hints`() {
        val face = lowPowerFaceFor(STREAMING, ON_SCREEN_PAD_PLAYING, hintsShown = false)

        assertEquals(LowPowerNote.KEEP_DISH_OPEN, face.note)
    }

    @Test
    fun `beside a Direct pad a pad that needs Dish in front still keeps the reminder`() {
        val face = lowPowerFaceFor(STREAMING, BOTH_PLAYING, hintsShown = false)

        assertEquals(LowPowerNote.KEEP_DISH_OPEN, face.note)
    }

    @Test
    fun `when every pad could play on in the background the dim says Dish streams best left dimmed`() {
        val face = lowPowerFaceFor(STREAMING, DIRECT_PAD_PLAYING, hintsShown = true)

        assertEquals(LowPowerNote.BEST_LEFT_DIMMED, face.note)
    }

    @Test
    fun `the advice to leave Dish dimmed outlasts the hints`() {
        val face = lowPowerFaceFor(STREAMING, DIRECT_PAD_PLAYING, hintsShown = false)

        assertEquals(LowPowerNote.BEST_LEFT_DIMMED, face.note)
    }

    @Test
    fun `the dim speaks of the background only while the pill offers it and no pad would pause`() {
        val plays = EVERY_PLAY.flatMap { play -> LeaveBehavior.entries.map { play.copy(leaveBehavior = it) } }

        val untrue =
            plays.flatMap { play -> EVERY_TILE.map { tile -> play to tile } }.filter { (play, tile) ->
                val offered = streamingPillFor(play, tile).offersBackground && play.playingThroughTheWindow.isEmpty()
                (lowPowerNoteFor(play) == LowPowerNote.BEST_LEFT_DIMMED) != offered
            }

        assertEquals(emptyList<Pair<PlayState, TileSupport>>(), untrue)
    }

    @Test
    fun `with nothing playing the dim says nothing of leaving Dish`() {
        val face = lowPowerFaceFor(NOTHING_STREAMING, NOTHING_PLAYING, hintsShown = true)

        assertEquals(null, face.note)
    }

    @Test
    fun `a pad waiting for its link plays nothing, so the dim says nothing of leaving Dish`() {
        val face = lowPowerFaceFor(WAITING_FOR_THE_LINK, ON_SCREEN_PAD_WAITING_FOR_THE_LINK, hintsShown = true)

        assertEquals(null, face.note)
    }

    @Test
    fun `every note has words of its own`() {
        val words = LowPowerNote.entries.map(::lowPowerNoteTextFor).toSet()

        assertEquals(LowPowerNote.entries.size, words.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the hints show from the start and go dark once their time is up`() =
        runTest {
            val seen = hintsShownFor(HINTS_MS).map { shown -> testScheduler.currentTime to shown }.toList()

            assertEquals(listOf(0L to true, HINTS_MS to false), seen)
        }

    private companion object {
        const val HINTS_MS = 8_000L
        const val DIRECT_SLOT = "-1000"
        const val ON_SCREEN_SLOT = "virtual"

        val ON_SCREEN_PAD_PLAYING = PlayState(presence = DishPresence.ON_SCREEN, playing = setOf(ON_SCREEN_SLOT))
        val DIRECT_PAD_PLAYING = PlayState(presence = DishPresence.ON_SCREEN, playing = setOf(DIRECT_SLOT))
        val BOTH_PLAYING = PlayState(presence = DishPresence.ON_SCREEN, playing = setOf(DIRECT_SLOT, ON_SCREEN_SLOT))
        val NOTHING_PLAYING = PlayState(presence = DishPresence.ON_SCREEN)
        val ON_SCREEN_PAD_WAITING_FOR_THE_LINK =
            PlayState(presence = DishPresence.ON_SCREEN, waitingForTheLink = setOf(ON_SCREEN_SLOT))
        val EVERY_PLAY =
            listOf(ON_SCREEN_PAD_PLAYING, DIRECT_PAD_PLAYING, BOTH_PLAYING, NOTHING_PLAYING, ON_SCREEN_PAD_WAITING_FOR_THE_LINK)
        val EVERY_TILE =
            listOf(
                TileSupport(canFloat = false, floatsOnLeave = false),
                TileSupport(canFloat = true, floatsOnLeave = false),
                TileSupport(canFloat = true, floatsOnLeave = true),
            )

        val STREAMING =
            TilePaint(
                TileFace(TileStatus.PLAYING, playing = 2, host = "Gaming PC", paused = 0),
                MicIndicatorState.LIVE,
            )

        val WAITING_FOR_THE_LINK =
            TilePaint(
                TileFace(TileStatus.WAITING_FOR_THE_LINK, playing = 0, host = "Gaming PC", paused = 0),
                MicIndicatorState.HIDDEN,
            )

        val NOTHING_STREAMING =
            TilePaint(
                TileFace(TileStatus.NOTHING_TO_PLAY, playing = 0, host = null, paused = 0),
                MicIndicatorState.HIDDEN,
            )
    }
}
