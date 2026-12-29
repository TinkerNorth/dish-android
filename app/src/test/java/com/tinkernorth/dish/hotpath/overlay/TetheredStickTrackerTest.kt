// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class TetheredStickCycle : Runnable {
    private val tracker = TetheredStickTracker()
    private val out = ShortArray(2)

    init {
        tracker.configure(120f, 300f, 60f, 0f, 150f, 400f, 500f)
    }

    override fun run() {
        repeat(500) { i ->
            val x = 100f + (i % 200).toFloat()
            val y = 260f + (i % 100).toFloat()
            tracker.onDown(x, y, floating = true, outAxes2 = out)
            tracker.onMove(x + 90f, y - 40f, floating = true, outAxes2 = out)
            tracker.onUpOrCancel(out)
        }
    }
}

class TetheredStickTrackerTest {
    @Test
    fun `floating mode anchors on touch down, tethers origin on over-drag, and resets home on release`() {
        val tracker = TetheredStickTracker()
        val out = ShortArray(2)
        tracker.configure(homeX = 120f, homeY = 300f, radius = 50f, zoneLeft = 0f, zoneTop = 100f, zoneRight = 400f, zoneBottom = 500f)

        tracker.onDown(180f, 280f, floating = true, outAxes2 = out)
        assertEquals(180f, tracker.originX, 0.01f)
        assertEquals(280f, tracker.originY, 0.01f)
        assertEquals(0.toShort(), out[0])
        assertEquals(0.toShort(), out[1])

        // Dragging 100 px right exceeds radius 50 px -> origin tethers to 230 px while emitting full +32767.
        val haptics = tracker.onMove(280f, 280f, floating = true, outAxes2 = out)
        assertEquals(230f, tracker.originX, 0.01f)
        assertEquals(32_767.toShort(), out[0])
        assertTrue((haptics and STICK_HAPTIC_DEADZONE_EXIT) != 0)
        assertTrue((haptics and STICK_HAPTIC_RIM_HIT) != 0)

        tracker.onUpOrCancel(out)
        assertEquals(120f, tracker.originX, 0.01f)
        assertEquals(300f, tracker.originY, 0.01f)
        assertEquals(0.toShort(), out[0])
    }

    @Test
    fun `fixed mode keeps origin anchored at home and computes immediate deflection`() {
        val tracker = TetheredStickTracker()
        val out = ShortArray(2)
        tracker.configure(homeX = 100f, homeY = 200f, radius = 50f, zoneLeft = 0f, zoneTop = 0f, zoneRight = 400f, zoneBottom = 400f)

        tracker.onDown(125f, 200f, floating = false, outAxes2 = out)
        assertEquals(100f, tracker.originX, 0.01f)
        assertEquals(16_384.toShort(), out[0])
    }

    @Test
    fun `steady-state stick tracking allocates zero bytes`() {
        val cycle = TetheredStickCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
