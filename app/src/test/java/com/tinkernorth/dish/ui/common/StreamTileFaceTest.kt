// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamTileFaceTest {
    private fun host(
        id: String,
        label: String,
    ) = ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = label,
        detail = "",
        live = LinkState.Connected,
        boundSlotIds = emptyList(),
    )

    private val hosts = listOf(host(PC, "Gaming PC"), host(OTHER_PC, "Den PC"))
    private val bindings = mapOf(DIRECT_SLOT to PC, SECOND_DIRECT_SLOT to PC, FRAMEWORK_SLOT to OTHER_PC)

    private fun face(play: PlayState) = tileFaceFor(play, bindings, hosts)

    @Test
    fun `a pad playing shows as playing, with how many and where`() {
        val face = face(PlayState(playing = setOf(DIRECT_SLOT, SECOND_DIRECT_SLOT)))

        assertEquals(TileStatus.PLAYING, face.status)
        assertEquals(2, face.playing)
        assertEquals("Gaming PC", face.host)
    }

    @Test
    fun `the pads waiting for the window are counted as paused beside the ones playing`() {
        val face = face(PlayState(playing = setOf(DIRECT_SLOT), waitingForTheWindow = setOf(FRAMEWORK_SLOT)))

        assertEquals(TileStatus.PLAYING, face.status)
        assertEquals(1, face.paused)
    }

    @Test
    fun `with nothing playing a pad waiting for its link shows as waiting, naming the host it waits for`() {
        val face = face(PlayState(waitingForTheLink = setOf(DIRECT_SLOT)))

        assertEquals(TileStatus.WAITING_FOR_THE_LINK, face.status)
        assertEquals(0, face.playing)
        assertEquals("Gaming PC", face.host)
    }

    @Test
    fun `with only pads that need the window there is nothing to play in a tile`() {
        val face = face(PlayState(waitingForTheWindow = setOf(FRAMEWORK_SLOT)))

        assertEquals(TileStatus.NOTHING_TO_PLAY, face.status)
        assertEquals(1, face.paused)
        assertEquals(null, face.host)
    }

    @Test
    fun `with nothing bound there is nothing to play and nothing paused`() {
        assertEquals(TileFace(TileStatus.NOTHING_TO_PLAY, playing = 0, host = null, paused = 0), face(PlayState()))
    }

    @Test
    fun `a host Dish no longer lists has no name to show`() {
        val face = tileFaceFor(PlayState(playing = setOf(DIRECT_SLOT)), bindings, emptyList())

        assertEquals(null, face.host)
    }

    @Test
    fun `each status has its own words and its own dot`() {
        val paints = TileStatus.entries.map(::tileStatusPaintFor)

        assertEquals(TileStatus.entries.size, paints.map { it.labelRes }.toSet().size)
        assertEquals(TileStatus.entries.size, paints.map { it.dotColorRes }.toSet().size)
        assertEquals(R.string.tile_streaming, tileStatusPaintFor(TileStatus.PLAYING).labelRes)
        assertEquals(R.color.colorSuccess, tileStatusPaintFor(TileStatus.PLAYING).dotColorRes)
    }

    @Test
    fun `leaving floats the tile once the tile is the choice and a Direct pad plays`() {
        val play = PlayState(DishPresence.ON_SCREEN, LeaveBehavior.TILE, playing = setOf(DIRECT_SLOT, FRAMEWORK_SLOT))

        assertTrue(tilePlanFor(play, MicIndicatorState.HIDDEN).floatsOnLeave)
    }

    @Test
    fun `leaving does not float a tile nobody chose`() {
        val play = PlayState(DishPresence.ON_SCREEN, LeaveBehavior.PAUSE, playing = setOf(DIRECT_SLOT))

        assertFalse(tilePlanFor(play, MicIndicatorState.HIDDEN).floatsOnLeave)
    }

    @Test
    fun `leaving does not float a tile with only pads that need the window`() {
        val play = PlayState(DishPresence.ON_SCREEN, LeaveBehavior.TILE, playing = setOf(FRAMEWORK_SLOT))

        assertFalse(tilePlanFor(play, MicIndicatorState.HIDDEN).floatsOnLeave)
    }

    @Test
    fun `with no microphone the tile's menu offers only stop`() {
        assertEquals(listOf(TileAction.STOP), tilePlanFor(PlayState(), MicIndicatorState.HIDDEN).actions)
    }

    @Test
    fun `a live microphone is offered a mute before the stop`() {
        assertEquals(listOf(TileAction.MUTE_MIC, TileAction.STOP), tilePlanFor(PlayState(), MicIndicatorState.LIVE).actions)
    }

    @Test
    fun `a muted microphone is offered an unmute before the stop`() {
        assertEquals(listOf(TileAction.UNMUTE_MIC, TileAction.STOP), tilePlanFor(PlayState(), MicIndicatorState.MUTED).actions)
    }

    @Test
    fun `the tile's pulse beats when a count rose since the look before and rests when none did`() {
        val first = tilePulseAfter(TilePulse(), mapOf(DIRECT_SLOT to 4L))
        val beat = tilePulseAfter(first, mapOf(DIRECT_SLOT to 5L))
        val rest = tilePulseAfter(beat, mapOf(DIRECT_SLOT to 5L))

        assertFalse(first.beat)
        assertTrue(beat.beat)
        assertFalse(rest.beat)
    }

    @Test
    fun `a layout pass that leaves the screen where it was has not moved it`() {
        assertFalse(hasMoved(0, 0, WIDTH, HEIGHT, 0, 0, WIDTH, HEIGHT))
    }

    @Test
    fun `the first layout moves a screen out of nothing`() {
        assertTrue(hasMoved(0, 0, WIDTH, HEIGHT, 0, 0, 0, 0))
    }

    @Test
    fun `any one edge that differs is a move`() {
        assertTrue(hasMoved(1, 0, WIDTH, HEIGHT, 0, 0, WIDTH, HEIGHT))
        assertTrue(hasMoved(0, 1, WIDTH, HEIGHT, 0, 0, WIDTH, HEIGHT))
        assertTrue(hasMoved(0, 0, WIDTH - 1, HEIGHT, 0, 0, WIDTH, HEIGHT))
        assertTrue(hasMoved(0, 0, WIDTH, HEIGHT - 1, 0, 0, WIDTH, HEIGHT))
    }

    private companion object {
        const val PC = "sat:pc"
        const val OTHER_PC = "sat:den"
        const val DIRECT_SLOT = "-1000"
        const val SECOND_DIRECT_SLOT = "-1001"
        const val FRAMEWORK_SLOT = "7"
        const val WIDTH = 1080
        const val HEIGHT = 2400
    }
}
