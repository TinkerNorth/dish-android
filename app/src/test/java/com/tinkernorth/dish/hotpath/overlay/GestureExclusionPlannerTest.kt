// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.core.model.PlayControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class GestureExclusionCycle : Runnable {
    private val planner = GestureExclusionPlanner()
    private val out = IntArray(16)

    override fun run() {
        repeat(500) { i ->
            val mode = PlayControlMode.entries[i % PlayControlMode.entries.size]
            planner.setDockState(visible = (i and 2) != 0, onRight = true, topPx = 200, bottomPx = 700)
            planner.computeBands(
                mode = mode,
                widthPx = 2400,
                heightPx = 1080,
                edgeWidthPx = 96,
                maxBudgetPerSidePx = 600,
                isZoomed = (i and 1) == 0,
                outRects16 = out,
            )
        }
    }
}

class GestureExclusionPlannerTest {
    @Test
    fun `every PlayControlMode strictly obeys Android 200dp per-edge budget invariant`() {
        val planner = GestureExclusionPlanner()
        val out = IntArray(16)
        val maxBudgetPx = 600 // 200 dp @ 3x density

        for (mode in PlayControlMode.entries) {
            for (zoomed in listOf(false, true)) {
                for (dock in listOf(false, true)) {
                    assertBandsWithinBudget(planner, mode, zoomed, dock, maxBudgetPx, out)
                }
            }
        }
        planner.setDockState(visible = true, onRight = true, topPx = 0, bottomPx = 500)
        assertEquals(0, planner.computeBands(PlayControlMode.NONE, 2400, 1080, 96, maxBudgetPx, true, out))
        planner.setDockState(visible = false, onRight = true, topPx = 0, bottomPx = 0)
        assertEquals(0, planner.computeBands(PlayControlMode.TRACKPAD, 2400, 1080, 96, maxBudgetPx, false, out))
    }

    private fun assertBandsWithinBudget(
        planner: GestureExclusionPlanner,
        mode: PlayControlMode,
        zoomed: Boolean,
        dock: Boolean,
        maxBudgetPx: Int,
        out: IntArray,
    ) {
        planner.setDockState(visible = dock, onRight = true, topPx = 120, bottomPx = 960)
        val count =
            planner.computeBands(
                mode = mode,
                widthPx = 2400,
                heightPx = 1080,
                edgeWidthPx = 96,
                maxBudgetPerSidePx = maxBudgetPx,
                isZoomed = zoomed,
                outRects16 = out,
            )
        var leftTotal = 0
        var rightTotal = 0
        for (i in 0 until count) {
            val l = out[i * 4]
            val t = out[i * 4 + 1]
            val r = out[i * 4 + 2]
            val b = out[i * 4 + 3]
            assertTrue("rect height must be positive", b > t)
            if (l == 0) leftTotal += (b - t)
            if (r == 2400) rightTotal += (b - t)
        }
        assertTrue("left budget exceeded for $mode: $leftTotal > $maxBudgetPx", leftTotal <= maxBudgetPx)
        assertTrue("right budget exceeded for $mode: $rightTotal > $maxBudgetPx", rightTotal <= maxBudgetPx)
    }

    @Test
    fun `steady-state exclusion computation allocates zero bytes`() {
        val cycle = GestureExclusionCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
