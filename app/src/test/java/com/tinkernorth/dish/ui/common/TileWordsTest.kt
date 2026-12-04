// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.res.Resources
import com.tinkernorth.dish.R
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The words under the status light, which the floating tile and the dim both show: how many pads
 * play and where, the host a pad waits for, and how many wait for Dish's window.
 */
class TileWordsTest {
    private val resources = mockk<Resources>()

    @Before
    fun setUp() {
        every { resources.getString(R.string.satellite_fallback_name) } returns FALLBACK
        every { resources.getQuantityString(R.plurals.streaming_notification_body, 2, 2, PC) } returns "2 streaming to $PC"
        every { resources.getQuantityString(R.plurals.streaming_notification_body, 1, 1, FALLBACK) } returns "1 streaming to $FALLBACK"
        every { resources.getString(R.string.tile_waiting_detail, PC) } returns "Waiting for $PC"
        every { resources.getQuantityString(R.plurals.tile_paused, 2, 2) } returns "2 paused"
    }

    @Test
    fun `pads playing read as how many play and where`() {
        val face = TileFace(TileStatus.PLAYING, playing = 2, host = PC, paused = 0)

        assertEquals("2 streaming to $PC", tileDetailFor(face, resources))
    }

    @Test
    fun `a host without a name reads as the satellite`() {
        val face = TileFace(TileStatus.PLAYING, playing = 1, host = null, paused = 0)

        assertEquals("1 streaming to $FALLBACK", tileDetailFor(face, resources))
    }

    @Test
    fun `a pad waiting for its link names the host it waits for`() {
        val face = TileFace(TileStatus.WAITING_FOR_THE_LINK, playing = 0, host = PC, paused = 0)

        assertEquals("Waiting for $PC", tileDetailFor(face, resources))
    }

    @Test
    fun `with nothing to stream there are no words under the status`() {
        val face = TileFace(TileStatus.NOTHING_TO_PLAY, playing = 0, host = null, paused = 0)

        assertNull(tileDetailFor(face, resources))
    }

    @Test
    fun `with no pad waiting for the window nothing reads as paused`() {
        val face = TileFace(TileStatus.PLAYING, playing = 2, host = PC, paused = 0)

        assertNull(tilePausedFor(face, resources))
    }

    @Test
    fun `pads waiting for the window are counted as paused`() {
        val face = TileFace(TileStatus.PLAYING, playing = 1, host = PC, paused = 2)

        assertEquals("2 paused", tilePausedFor(face, resources))
    }

    private companion object {
        const val PC = "Gaming PC"
        const val FALLBACK = "satellite"
    }
}
