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

    // What the cases below take for granted unless they say otherwise: the foreground service is
    // up, as it is whenever a pad streams.
    private fun withTheServiceUp(
        before: StreamingRun,
        play: PlayState,
    ) = streamingRunAfter(before, play, serviceKeepsDishAlive = true)

    private val onScreen = StreamingRun(running = true, presence = DishPresence.ON_SCREEN)
    private val away = StreamingRun(running = true, presence = DishPresence.OFF_SCREEN)
    private val stoppedAway = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN)

    @Test
    fun `before anything is seen streaming is stopped and off screen`() {
        assertEquals(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN), StreamingRun.Stopped)
    }

    @Test
    fun `leaving does not carry on without the foreground service that keeps Android from stopping Dish`() {
        val left = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(onScreen, left, serviceKeepsDishAlive = false).running)
    }

    @Test
    fun `while away the foreground service going away ends background play`() {
        val stillPlaying = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(away, stillPlaying, serviceKeepsDishAlive = false).running)
    }

    @Test
    fun `while away a stop that took the service down ends the wait for a link too`() {
        val waiting = play(DishPresence.OFF_SCREEN, waitingForTheLink = setOf(DIRECT_SLOT))

        assertFalse(streamingRunAfter(away, waiting, serviceKeepsDishAlive = false).running)
    }

    @Test
    fun `on screen streaming runs whether or not the service is up yet`() {
        val visible = play(DishPresence.ON_SCREEN, playing = setOf(DIRECT_SLOT))

        assertTrue(streamingRunAfter(StreamingRun.Stopped, visible, serviceKeepsDishAlive = false).running)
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
        assertTrue(withTheServiceUp(StreamingRun.Stopped, play(DishPresence.ON_SCREEN)).running)
    }

    @Test
    fun `a tile keeps streaming running`() {
        assertTrue(withTheServiceUp(onScreen, play(DishPresence.TILE, LeaveBehavior.PAUSE)).running)
    }

    @Test
    fun `leaving stops streaming when leaving pauses the controllers`() {
        val left = play(DishPresence.OFF_SCREEN, LeaveBehavior.PAUSE, playing = setOf(DIRECT_SLOT))

        assertFalse(withTheServiceUp(onScreen, left).running)
    }

    @Test
    fun `leaving without the tile stops streaming when the tile was the choice`() {
        val left = play(DishPresence.OFF_SCREEN, LeaveBehavior.TILE, playing = setOf(DIRECT_SLOT))

        assertFalse(withTheServiceUp(onScreen, left).running)
    }

    @Test
    fun `leaving keeps streaming with background play chosen and a pad that plays off screen`() {
        val left = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertEquals(away, withTheServiceUp(onScreen, left))
    }

    @Test
    fun `closing the tile keeps streaming the same way leaving the screen does`() {
        val tile = StreamingRun(running = true, presence = DishPresence.TILE)
        val closed = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertTrue(withTheServiceUp(tile, closed).running)
    }

    @Test
    fun `leaving with nothing playing stops, even with a pad still waiting for its link`() {
        val left = play(DishPresence.OFF_SCREEN, waitingForTheLink = setOf(DIRECT_SLOT))

        assertFalse(withTheServiceUp(onScreen, left).running)
    }

    @Test
    fun `while away a link that drops keeps streaming up for its return`() {
        val dropped = play(DishPresence.OFF_SCREEN, waitingForTheLink = setOf(DIRECT_SLOT))

        assertTrue(withTheServiceUp(away, dropped).running)
    }

    @Test
    fun `while away streaming stops once no pad is left that could play`() {
        assertFalse(withTheServiceUp(away, play(DishPresence.OFF_SCREEN)).running)
    }

    @Test
    fun `while away a change of mind about background play stops streaming`() {
        val paused = play(DishPresence.OFF_SCREEN, LeaveBehavior.PAUSE, playing = setOf(DIRECT_SLOT))

        assertFalse(withTheServiceUp(away, paused).running)
    }

    @Test
    fun `once stopped off screen a pad that plays again does not start streaming`() {
        val playingAgain = play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))

        assertFalse(withTheServiceUp(stoppedAway, playingAgain).running)
    }

    @Test
    fun `coming back on screen starts streaming again`() {
        assertEquals(onScreen, withTheServiceUp(stoppedAway, play(DishPresence.ON_SCREEN, LeaveBehavior.PAUSE)))
    }

    @Test
    fun `a Stop while away ends streaming at once, without calling it idle`() {
        assertEquals(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN), streamingRunStoppedByThePerson(away))
    }

    @Test
    fun `after a Stop while away a pad that plays again does not start streaming`() {
        val stopped = streamingRunStoppedByThePerson(away)

        assertFalse(withTheServiceUp(stopped, play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT))).running)
    }

    @Test
    fun `a Stop while Dish is visible leaves streaming to the screen`() {
        assertEquals(onScreen, streamingRunStoppedByThePerson(onScreen))
    }

    @Test
    fun `a Stop while Dish is a tile leaves streaming to the tile`() {
        val aTile = StreamingRun(running = true, presence = DishPresence.TILE)

        assertEquals(aTile, streamingRunStoppedByThePerson(aTile))
    }

    @Test
    fun `an idle stop while away stops streaming, says why, and holds until Dish is back`() {
        val idled = streamingRunStoppedForIdle(away)

        assertEquals(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN, idle = true), idled)
        val stillIdle = withTheServiceUp(idled, play(DishPresence.OFF_SCREEN, playing = setOf(DIRECT_SLOT)))
        assertEquals(idled, stillIdle)
    }

    @Test
    fun `an idle stop while Dish is visible changes nothing`() {
        assertEquals(onScreen, streamingRunStoppedForIdle(onScreen))
    }

    @Test
    fun `coming back on screen forgets the idle stop`() {
        val idled = streamingRunStoppedForIdle(away)

        assertEquals(onScreen, withTheServiceUp(idled, play(DishPresence.ON_SCREEN, LeaveBehavior.PAUSE)))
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
