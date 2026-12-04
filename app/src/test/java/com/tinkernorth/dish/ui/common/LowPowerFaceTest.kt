// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.source.audio.MicIndicatorState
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
 * phone answers the same question a glance at the tile does: what streams, and where. The hints
 * show only for the dim's first moments: every lit pixel costs power and wears the panel.
 */
class LowPowerFaceTest {
    @Test
    fun `the dim says what the tile says`() {
        val face = lowPowerFaceFor(STREAMING, hintsShown = true)

        assertEquals(STREAMING, face.tile)
    }

    @Test
    fun `tap to wake shows while the hints do`() {
        val face = lowPowerFaceFor(NOTHING_STREAMING, hintsShown = true)

        assertTrue(face.showsTapToWake)
    }

    @Test
    fun `tap to wake goes dark with the hints`() {
        val face = lowPowerFaceFor(STREAMING, hintsShown = false)

        assertFalse(face.showsTapToWake)
    }

    @Test
    fun `while a pad streams the dim says Dish must stay open`() {
        val face = lowPowerFaceFor(STREAMING, hintsShown = true)

        assertTrue(face.saysDishMustStayOpen)
    }

    @Test
    fun `the reminder to keep Dish open goes dark with the hints`() {
        val face = lowPowerFaceFor(STREAMING, hintsShown = false)

        assertFalse(face.saysDishMustStayOpen)
    }

    @Test
    fun `with nothing streaming the dim does not ask to keep Dish open`() {
        val face = lowPowerFaceFor(NOTHING_STREAMING, hintsShown = true)

        assertFalse(face.saysDishMustStayOpen)
    }

    @Test
    fun `a pad waiting for its link streams nothing, so the dim does not ask to keep Dish open`() {
        val face = lowPowerFaceFor(WAITING_FOR_THE_LINK, hintsShown = true)

        assertFalse(face.saysDishMustStayOpen)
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
