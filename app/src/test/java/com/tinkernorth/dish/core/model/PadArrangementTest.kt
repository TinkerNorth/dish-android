// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// What a person changed about the on-screen pad (#225): where each control sits, how big it is,
// and whether it is there at all, one control at a time.
class PadArrangementTest {
    @Test
    fun `a control nobody touched keeps the skin's own place and size, and is shown`() {
        val untouched = PadArrangement()

        for (control in PadControl.entries) {
            assertEquals("$control", ControlPlacement(), untouched.placementOf(control))
        }
        assertTrue(untouched.hidden.isEmpty())
    }

    @Test
    fun `a moved control remembers where its centre went`() {
        val moved = PadArrangement().withCentre(PadControl.LEFT_STICK, PadPoint(0.3f, 0.6f))

        assertEquals(PadPoint(0.3f, 0.6f), moved.placementOf(PadControl.LEFT_STICK).centre)
    }

    @Test
    fun `a centre past an edge of the pad is held at that edge`() {
        val moved = PadArrangement().withCentre(PadControl.HOME, PadPoint(-0.2f, 1.4f))

        assertEquals(PadPoint(0f, 1f), moved.placementOf(PadControl.HOME).centre)
    }

    @Test
    fun `a centre that is no point at all leaves the control where it was`() {
        val placed = PadArrangement().withCentre(PadControl.HOME, PadPoint(0.4f, 0.4f))

        val notANumber = placed.withCentre(PadControl.HOME, PadPoint(Float.NaN, 0.5f))
        val infinite = placed.withCentre(PadControl.HOME, PadPoint(0.5f, Float.POSITIVE_INFINITY))

        assertEquals(placed, notANumber)
        assertEquals(placed, infinite)
    }

    @Test
    fun `a size is held between half and twice the skin's own`() {
        val tiny = PadArrangement().withSize(PadControl.DPAD, 20)
        val huge = PadArrangement().withSize(PadControl.DPAD, 300)

        assertEquals(MIN_SIZE_PERCENT, tiny.placementOf(PadControl.DPAD).sizePercent)
        assertEquals(MAX_SIZE_PERCENT, huge.placementOf(PadControl.DPAD).sizePercent)
    }

    @Test
    fun `sizes step by ten percent and stop at either end of the range`() {
        assertEquals(110, largerSize(DEFAULT_SIZE_PERCENT))
        assertEquals(90, smallerSize(DEFAULT_SIZE_PERCENT))
        assertEquals(MAX_SIZE_PERCENT, largerSize(MAX_SIZE_PERCENT))
        assertEquals(MIN_SIZE_PERCENT, smallerSize(MIN_SIZE_PERCENT))
    }

    @Test
    fun `a size between two steps moves to the next step, not by a whole step`() {
        assertEquals(120, largerSize(117))
        assertEquals(110, smallerSize(117))
    }

    @Test
    fun `a hidden control is listed as hidden until it is shown again`() {
        val hidden = PadArrangement().withHidden(PadControl.MIC_MUTE, hidden = true)
        val shownAgain = hidden.withHidden(PadControl.MIC_MUTE, hidden = false)

        assertEquals(setOf(PadControl.MIC_MUTE), hidden.hidden)
        assertTrue(shownAgain.hidden.isEmpty())
    }

    @Test
    fun `a hidden control keeps its place and size for when it comes back`() {
        val arranged =
            PadArrangement()
                .withCentre(PadControl.LB, PadPoint(0.2f, 0.1f))
                .withSize(PadControl.LB, 130)
        val backAgain = arranged.withHidden(PadControl.LB, hidden = true).withHidden(PadControl.LB, hidden = false)

        assertEquals(arranged, backAgain)
    }

    @Test
    fun `a control put back the way the skin has it leaves nothing behind`() {
        val restored =
            PadArrangement()
                .withSize(PadControl.START, 110)
                .withSize(PadControl.START, DEFAULT_SIZE_PERCENT)

        assertEquals(PadArrangement(), restored)
    }

    @Test
    fun `changing one control leaves every other control as it was`() {
        val before = PadArrangement().withSize(PadControl.RIGHT_STICK, 140)

        val after = before.withCentre(PadControl.LEFT_STICK, PadPoint(0.5f, 0.5f))

        assertEquals(before.placementOf(PadControl.RIGHT_STICK), after.placementOf(PadControl.RIGHT_STICK))
    }
}
