// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingRunTest {
    private fun play(
        presence: DishPresence,
        leaveBehavior: LeaveBehavior = LeaveBehavior.BACKGROUND,
        playing: Set<String> = emptySet(),
        waitingForTheLink: Set<String> = emptySet(),
    ) = PlayState(
        presence = presence,
        leaveBehavior = leaveBehavior,
        playing = playing,
        waitingForTheLink = waitingForTheLink,
    )

    private val onScreen = StreamingRun(running = true, presence = DishPresence.ON_SCREEN)
    private val away = StreamingRun(running = true, presence = DishPresence.OFF_SCREEN)
    private val stoppedAway = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN)

    @Test
    fun `before anything is seen streaming is stopped and off screen`() {
        assertEquals(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN), StreamingRun.Stopped)
    }

    @Test
    fun `streaming is away only while it runs with no screen of Dish to be seen`() {
        assertTrue(StreamingRun(running = true, presence = DishPresence.OFF_SCREEN).isAway)
        assertFalse(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN).isAway)
        assertFalse(StreamingRun(running = true, presence = DishPresence.ON_SCREEN).isAway)
        assertFalse(StreamingRun(running = true, presence = DishPresence.TILE).isAway)
    }

    @Test
    fun `on screen streaming runs`() {
        assertTrue(streamingRunAfter(StreamingRun.Stopped, play(DishPresence.ON_SCREEN)).running)
    }

    @Test
    fun `a tile keeps streaming running`() {
        assertTrue(streamingRunAfter(onScreen, play(DishPresence.TILE, LeaveBehavior.PAUSE)).running)
    }

    @Test
    fun `leaving stops streaming when leaving pauses the controllers`() {
        val left = play(DishPresence.OFF_SCREEN, LeaveBehavior.PAUSE, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(onScreen, left).running)
    }

    @Test
    fun `leaving without the tile stops streaming when the tile was the choice`() {
        val left = play(DishPresence.OFF_SCREEN, LeaveBehavior.TILE, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(onScreen, left).running)
    }

    @Test
    fun `leaving keeps streaming with background play chosen and a pad that plays off screen`() {
        val left = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertEquals(away, streamingRunAfter(onScreen, left))
    }

    @Test
    fun `closing the tile keeps streaming the same way leaving the screen does`() {
        val tile = StreamingRun(running = true, presence = DishPresence.TILE)
        val closed = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertTrue(streamingRunAfter(tile, closed).running)
    }

    @Test
    fun `leaving with nothing playing stops, even with a pad still waiting for its link`() {
        val left = play(DishPresence.OFF_SCREEN, waitingForTheLink = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(onScreen, left).running)
    }

    @Test
    fun `while away a link that drops keeps streaming up for its return`() {
        val dropped = play(DishPresence.OFF_SCREEN, waitingForTheLink = setOf(DIRECT_SLOT))

        assertTrue(streamingRunAfter(away, dropped).running)
    }

    @Test
    fun `while away streaming stops once no pad is left that could play`() {
        assertFalse(streamingRunAfter(away, play(DishPresence.OFF_SCREEN)).running)
    }

    @Test
    fun `while away a change of mind about background play stops streaming`() {
        val paused = play(DishPresence.OFF_SCREEN, LeaveBehavior.PAUSE, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(away, paused).running)
    }

    @Test
    fun `once stopped off screen a pad that plays again does not start streaming`() {
        val playingAgain = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(stoppedAway, playingAgain).running)
    }

    @Test
    fun `coming back on screen starts streaming again`() {
        assertEquals(onScreen, streamingRunAfter(stoppedAway, play(DishPresence.ON_SCREEN, LeaveBehavior.PAUSE)))
    }

    @Test
    fun `an idle stop while away stops streaming, says why, and holds until Dish is back`() {
        val idled = streamingRunStoppedForIdle(away)

        assertEquals(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN, idle = true), idled)
        val stillIdle = streamingRunAfter(idled, play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT)))
        assertEquals(idled, stillIdle)
    }

    @Test
    fun `an idle stop while Dish is visible changes nothing`() {
        assertEquals(onScreen, streamingRunStoppedForIdle(onScreen))
    }

    @Test
    fun `coming back on screen forgets the idle stop`() {
        val idled = streamingRunStoppedForIdle(away)

        assertEquals(onScreen, streamingRunAfter(idled, play(DishPresence.ON_SCREEN, LeaveBehavior.PAUSE)))
    }

    @Test
    fun `going from a screen to none is a leave that carries both sides of it`() {
        val before = play(DishPresence.ON_SCREEN, playing = setOf(DIRECT_SLOT, FRAMEWORK_SLOT))
        val after = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertEquals(Leave(before, after, keepsStreaming = true), leaveBetween(before, after, keepsStreaming = true))
    }

    @Test
    fun `closing a tile is a leave too`() {
        val before = play(DishPresence.TILE, playing = setOf(DIRECT_SLOT))
        val after = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertEquals(Leave(before, after, keepsStreaming = false), leaveBetween(before, after, keepsStreaming = false))
    }

    @Test
    fun `a screen shrinking to a tile is no leave`() {
        assertNull(leaveBetween(play(DishPresence.ON_SCREEN), play(DishPresence.TILE), keepsStreaming = true))
    }

    @Test
    fun `a change while already away is no leave`() {
        assertNull(leaveBetween(play(DishPresence.OFF_SCREEN), play(DishPresence.OFF_SCREEN), keepsStreaming = true))
    }

    @Test
    fun `coming back is no leave`() {
        assertNull(leaveBetween(play(DishPresence.OFF_SCREEN), play(DishPresence.ON_SCREEN), keepsStreaming = true))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
        const val FRAMEWORK_SLOT = "7"
    }
}
