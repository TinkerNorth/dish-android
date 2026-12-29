// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsParsersTest {
    @Test
    fun `session stats carry the window, the recent tail and the tallies`() {
        val summary = doubleArrayOf(3.0, 4000.0, 5000.0, 6000.0, 6000.0, 6000.0, 5000.0, 12.0, 11.0, 1.0)
        val recent = doubleArrayOf(4000.0, 6000.0, 5000.0)
        val stats = sessionStatsFromNative(summary, recent, recentCount = 3) ?: error("no stats")
        assertEquals(5.0, stats.rttP50Ms ?: 0.0, 1e-9)
        assertEquals(6.0, stats.rttP99Ms ?: 0.0, 1e-9)
        assertEquals(3, stats.rttSamples)
        assertEquals(listOf(4f, 6f, 5f), stats.rttRecentMs)
        assertEquals(12L, stats.pings)
        assertEquals(11L, stats.acks)
        assertEquals(1, stats.missed)
    }

    @Test
    fun `an empty window reads as no samples and no sparkline`() {
        val stats = sessionStatsFromNative(DoubleArray(SESSION_STATS_FIELDS), DoubleArray(0), recentCount = 0) ?: error("no stats")
        assertNull(stats.rttP50Ms)
        assertEquals(0, stats.rttSamples)
        assertTrue(stats.rttRecentMs.isEmpty())
        assertNull(sessionStatsFromNative(DoubleArray(SESSION_STATS_FIELDS), DoubleArray(0), recentCount = -1))
    }

    @Test
    fun `message counts map the 14 native tallies by kind`() {
        val raw = longArrayOf(12345, 1, 3, 0, 7, 12, 2, 0, 1, 0, 40, 41, 1, 3)
        val counts = messageCountsFromNative(raw) ?: error("no counts")
        assertEquals(12345L, counts.sent["input"])
        assertEquals(7L, counts.sent["mic"])
        assertEquals(12L, counts.received["rumble"])
        assertEquals(1L, counts.received["sessionClose"])
        assertEquals(3L, counts.received["pointerRefused"])
    }

    @Test
    fun `a closed session has no message counts`() {
        assertNull(messageCountsFromNative(null))
        assertNull(messageCountsFromNative(LongArray(3)))
    }

    @Test
    fun `device latency and device info decode the native arrays`() {
        val latencyFields =
            doubleArrayOf(
                9.0,
                100.0,
                120.0,
                300.0,
                400.0,
                500.0,
                150.0,
                9.0,
                900.0,
                1000.0,
                1050.0,
                1100.0,
                1200.0,
                1000.0,
            )
        val latency = deviceLatencyFromNative(latencyFields)
        assertEquals(9, latency?.samples)
        assertEquals(0.12, latency?.stage1P50Ms ?: 0.0, 1e-9)
        assertEquals(1.1, latency?.gapP99Ms ?: 0.0, 1e-9)

        val info =
            deviceInfoFromNative(
                ints = intArrayOf(64, 1, -32, 0x0221),
                strings = arrayOf("DualSense", "DualSense protocol", ""),
            )
        assertEquals("DualSense", info?.model)
        assertEquals(64, info?.reportBytes)
        assertEquals(true, info?.endpointOut)
        assertEquals(-32, info?.lastUrbStatus)
        assertEquals("2.21", info?.firmware)
        assertNull(deviceInfoFromNative(IntArray(2), arrayOf("x")))
    }
}
