// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a pause while away stops streaming until Dish is back`() {
        val paused = streamingRunPausedOffScreen(away)

        assertEquals(stoppedAway, paused)
        assertFalse(streamingRunAfter(paused, play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))).running)
    }

    @Test
    fun `a pause while Dish is visible changes nothing`() {
        assertEquals(onScreen, streamingRunPausedOffScreen(onScreen))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
    }
}
