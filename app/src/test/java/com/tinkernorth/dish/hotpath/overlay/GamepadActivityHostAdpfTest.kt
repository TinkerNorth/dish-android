// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class GamepadActivityHostAdpfTest {
    @Test
    fun `adpfTargetWorkDurationNsForFps clamps below 30 fps and computes exact frame budgets`() {
        assertEquals(16_666_666L, adpfTargetWorkDurationNsForFps(null))
        assertEquals(33_333_333L, adpfTargetWorkDurationNsForFps(24))
        assertEquals(8_333_333L, adpfTargetWorkDurationNsForFps(120))
        assertEquals(4_166_666L, adpfTargetWorkDurationNsForFps(240))
    }

    @Test
    fun `computeAdpfWorkDurationNs returns zero on non-positive delta and caps runaway frames`() {
        val target = 16_666_666L
        assertEquals(0L, computeAdpfWorkDurationNs(frameTimeNanos = 1000L, nowNanos = 1000L, targetDurationNs = target))
        assertEquals(0L, computeAdpfWorkDurationNs(frameTimeNanos = 2000L, nowNanos = 1000L, targetDurationNs = target))
        assertEquals(4_500_000L, computeAdpfWorkDurationNs(frameTimeNanos = 1_000_000L, nowNanos = 5_500_000L, targetDurationNs = target))
        assertEquals(
            target * 4L,
            computeAdpfWorkDurationNs(frameTimeNanos = 0L, nowNanos = target * 10L, targetDurationNs = target),
        )
    }
}
