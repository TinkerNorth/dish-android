// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Test

class DepartureTest {
    private val none = Departure()

    private fun askedOnScreen(): Departure = departureAfter(none, DishPresence.ON_SCREEN, taps = ONE_TAP)

    @Test
    fun `with no tap nothing is asked wherever Dish is`() {
        for (presence in DishPresence.entries) {
            assertEquals(BackgroundAsk.NONE, departureAfter(none, presence, taps = NO_TAP).ask)
        }
    }

    @Test
    fun `a tap asks the next departure to keep playing`() {
        assertEquals(BackgroundAsk.ASKED, askedOnScreen().ask)
    }

    @Test
    fun `the ask waits while Dish has not left`() {
        assertEquals(BackgroundAsk.ASKED, departureAfter(askedOnScreen(), DishPresence.ON_SCREEN, taps = ONE_TAP).ask)
    }

    @Test
    fun `floating into the tile is not leaving, so the ask waits`() {
        assertEquals(BackgroundAsk.ASKED, departureAfter(askedOnScreen(), DishPresence.TILE, taps = ONE_TAP).ask)
    }

    @Test
    fun `leaving takes the ask along, and it holds while Dish is away`() {
        val away = departureAfter(askedOnScreen(), DishPresence.OFF_SCREEN, taps = ONE_TAP)

        assertEquals(BackgroundAsk.AWAY, away.ask)
        assertEquals(BackgroundAsk.AWAY, departureAfter(away, DishPresence.OFF_SCREEN, taps = ONE_TAP).ask)
    }

    @Test
    fun `coming back on screen ends the ask`() {
        val away = Departure(BackgroundAsk.AWAY, tapsSeen = ONE_TAP)

        assertEquals(BackgroundAsk.NONE, departureAfter(away, DishPresence.ON_SCREEN, taps = ONE_TAP).ask)
    }

    @Test
    fun `coming back as the tile ends the ask too`() {
        val away = Departure(BackgroundAsk.AWAY, tapsSeen = ONE_TAP)

        assertEquals(BackgroundAsk.NONE, departureAfter(away, DishPresence.TILE, taps = ONE_TAP).ask)
    }

    @Test
    fun `a tap already answered is not taken for a new one on the next departure`() {
        val back = departureAfter(Departure(BackgroundAsk.AWAY, tapsSeen = ONE_TAP), DishPresence.ON_SCREEN, taps = ONE_TAP)

        assertEquals(BackgroundAsk.NONE, departureAfter(back, DishPresence.OFF_SCREEN, taps = ONE_TAP).ask)
    }

    @Test
    fun `while an ask stands leaving keeps playing whatever was chosen`() {
        for (chosen in LeaveBehavior.entries) {
            assertEquals(LeaveBehavior.BACKGROUND, leaveBehaviorFor(chosen, BackgroundAsk.ASKED))
            assertEquals(LeaveBehavior.BACKGROUND, leaveBehaviorFor(chosen, BackgroundAsk.AWAY))
        }
    }

    @Test
    fun `with no ask leaving does what was chosen`() {
        for (chosen in LeaveBehavior.entries) {
            assertEquals(chosen, leaveBehaviorFor(chosen, BackgroundAsk.NONE))
        }
    }

    private companion object {
        const val NO_TAP = 0
        const val ONE_TAP = 1
    }
}
