// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleStopTest {
    private val started = IdleWatch(counts = mapOf(DIRECT_SLOT to 10L), lastInputAtMs = START_MS)

    @Test
    fun `a watch begins at the moment it starts, with whatever was already sent`() {
        assertEquals(started, idleWatchStartedAt(mapOf(DIRECT_SLOT to 10L), START_MS))
    }

    @Test
    fun `input that went out since the last look moves the clock`() {
        val looked = idleWatchAfter(started, mapOf(DIRECT_SLOT to 11L), nowMs = START_MS + MINUTE_MS)

        assertEquals(IdleWatch(mapOf(DIRECT_SLOT to 11L), lastInputAtMs = START_MS + MINUTE_MS), looked)
    }

    @Test
    fun `counts that stand still leave the clock where it was`() {
        val looked = idleWatchAfter(started, mapOf(DIRECT_SLOT to 10L), nowMs = START_MS + MINUTE_MS)

        assertEquals(started, looked)
    }

    @Test
    fun `a pad that joins is no input until it sends`() {
        val joined = mapOf(DIRECT_SLOT to 10L, OTHER_SLOT to 3L)

        val looked = idleWatchAfter(started, joined, nowMs = START_MS + MINUTE_MS)

        assertEquals(IdleWatch(joined, lastInputAtMs = START_MS), looked)
    }

    @Test
    fun `just short of the limit it is not idle`() {
        assertFalse(hasIdledOut(started, nowMs = START_MS + IDLE_STOP_MS - 1))
    }

    @Test
    fun `at the limit it has idled out`() {
        assertTrue(hasIdledOut(started, nowMs = START_MS + IDLE_STOP_MS))
    }

    @Test
    fun `the limit is the minutes the settings screen names`() {
        assertEquals(IDLE_STOP_MINUTES * MINUTE_MS, IDLE_STOP_MS)
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
        const val OTHER_SLOT = "-1001"
        const val START_MS = 1_000_000L
        const val MINUTE_MS = 60_000L
    }
}
