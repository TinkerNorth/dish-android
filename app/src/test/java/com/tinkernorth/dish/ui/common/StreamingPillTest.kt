// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingPillTest {
    private val floats = TileSupport(canFloat = true, floatsOnLeave = true)
    private val floatsByHandOnly = TileSupport(canFloat = true, floatsOnLeave = false)
    private val noTile = TileSupport(canFloat = false, floatsOnLeave = false)

    private fun play(
        leaveBehavior: LeaveBehavior,
        playing: Set<String>,
    ) = PlayState(DishPresence.ON_SCREEN, leaveBehavior, playing = playing)

    @Test
    fun `a pad that needs the window keeps the app open, as before`() {
        val pill = streamingPillFor(play(LeaveBehavior.PAUSE, setOf(FRAMEWORK_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.KEEP_APP_OPEN, offersTheTile = false, offersBackground = false), pill)
    }

    @Test
    fun `a Direct pad offers the tile and the background whatever leaving does`() {
        val pill = streamingPillFor(play(LeaveBehavior.PAUSE, setOf(DIRECT_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.LEAVING_PAUSES, offersTheTile = true, offersBackground = true), pill)
    }

    @Test
    fun `on a phone with no picture-in-picture a Direct pad still offers the background`() {
        val pill = streamingPillFor(play(LeaveBehavior.PAUSE, setOf(DIRECT_SLOT)), noTile)

        assertEquals(StreamingPill(StreamingHint.LEAVING_PAUSES, offersTheTile = false, offersBackground = true), pill)
    }

    @Test
    fun `with the tile chosen going home floats it, where Android floats on leave`() {
        val pill = streamingPillFor(play(LeaveBehavior.TILE, setOf(DIRECT_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.GO_HOME_TO_FLOAT, offersTheTile = true, offersBackground = true), pill)
    }

    @Test
    fun `with the tile chosen on an older Android going home pauses and the tile is a tap away`() {
        val pill = streamingPillFor(play(LeaveBehavior.TILE, setOf(DIRECT_SLOT)), floatsByHandOnly)

        assertEquals(StreamingPill(StreamingHint.LEAVING_PAUSES, offersTheTile = true, offersBackground = true), pill)
    }

    @Test
    fun `a tile chosen on another phone pauses on one with no picture-in-picture`() {
        val pill = streamingPillFor(play(LeaveBehavior.TILE, setOf(DIRECT_SLOT)), noTile)

        assertEquals(StreamingPill(StreamingHint.LEAVING_PAUSES, offersTheTile = false, offersBackground = true), pill)
    }

    @Test
    fun `with the tile chosen and no Direct pad there is nothing to offer`() {
        val pill = streamingPillFor(play(LeaveBehavior.TILE, setOf(FRAMEWORK_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.KEEP_APP_OPEN, offersTheTile = false, offersBackground = false), pill)
    }

    @Test
    fun `with background play chosen and only Direct pads it keeps playing off screen`() {
        val pill = streamingPillFor(play(LeaveBehavior.BACKGROUND, setOf(DIRECT_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.KEEPS_PLAYING, offersTheTile = true, offersBackground = true), pill)
    }

    @Test
    fun `with background play chosen and a mix it says which pads keep playing`() {
        val pill = streamingPillFor(play(LeaveBehavior.BACKGROUND, setOf(DIRECT_SLOT, FRAMEWORK_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.DIRECT_KEEPS_PLAYING, offersTheTile = true, offersBackground = true), pill)
    }

    @Test
    fun `with background play chosen and no Direct pad the app stays open`() {
        val pill = streamingPillFor(play(LeaveBehavior.BACKGROUND, setOf(FRAMEWORK_SLOT)), floats)

        assertEquals(StreamingPill(StreamingHint.KEEP_APP_OPEN, offersTheTile = false, offersBackground = false), pill)
    }

    @Test
    fun `every hint has words of its own`() {
        assertEquals(
            StreamingHint.entries.size,
            StreamingHint.entries
                .map(::streamingHintTextFor)
                .toSet()
                .size,
        )
    }

    @Test
    fun `picture-in-picture arrived with Oreo and floating on leave with S`() {
        assertEquals(TileSupport(canFloat = false, floatsOnLeave = false), tileSupportFor(sdkInt = 25, hasPictureInPicture = true))
        assertEquals(TileSupport(canFloat = true, floatsOnLeave = false), tileSupportFor(sdkInt = 26, hasPictureInPicture = true))
        assertEquals(TileSupport(canFloat = true, floatsOnLeave = false), tileSupportFor(sdkInt = 30, hasPictureInPicture = true))
        assertEquals(TileSupport(canFloat = true, floatsOnLeave = true), tileSupportFor(sdkInt = 31, hasPictureInPicture = true))
    }

    @Test
    fun `a device without the feature floats nothing on any Android`() {
        assertEquals(TileSupport(canFloat = false, floatsOnLeave = false), tileSupportFor(sdkInt = 37, hasPictureInPicture = false))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
        const val FRAMEWORK_SLOT = "7"
    }
}
