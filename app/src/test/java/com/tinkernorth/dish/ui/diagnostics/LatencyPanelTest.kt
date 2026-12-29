// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyPanelTest {
    @Test
    fun `a full snapshot decodes every field and halves the rtt`() {
        val summary =
            doubleArrayOf(
                1.0,
                10.0,
                100.0,
                150.0,
                500.0,
                900.0,
                1000.0,
                200.0,
                10.0,
                3000.0,
                4000.0,
                6000.0,
                8000.0,
                9000.0,
                4500.0,
                32.0,
                3000.0,
                6000.0,
                8000.0,
                9000.0,
                10000.0,
                6100.0,
            )
        val panel = latencyPanelFromNative(summary, doubleArrayOf(7000.0, 3000.0), recentCount = 2)!!
        assertEquals(0.15, panel.phonePathP50Ms!!, 1e-6)
        assertEquals(0.9, panel.phonePathP99Ms!!, 1e-6)
        assertEquals(4.0, panel.pollingJitterP50Ms!!, 1e-6)
        assertEquals(3.0, panel.networkOneWayP50Ms!!, 1e-6)
        assertEquals(32, panel.rttSamples)
        assertEquals(listOf(7f, 3f), panel.rttHistoryMs)
    }

    @Test
    fun `an empty metric group decodes to nulls, not zeros`() {
        val summary = DoubleArray(BENCH_SUMMARY_FIELDS).also { it[0] = 1.0 }
        val panel = latencyPanelFromNative(summary, DoubleArray(0), recentCount = 0)!!
        assertNull(panel.networkOneWayP50Ms)
        assertNull(panel.phonePathP50Ms)
        assertEquals(0, panel.rttSamples)
    }

    @Test
    fun `negative recent count or short array decodes to null`() {
        assertNull(latencyPanelFromNative(DoubleArray(BENCH_SUMMARY_FIELDS), DoubleArray(0), recentCount = -1))
        assertNull(latencyPanelFromNative(DoubleArray(4), DoubleArray(0), recentCount = 0))
    }

    @Test
    fun `a single rtt sample hides the sparkline history`() {
        val panel = latencyPanelFromNative(DoubleArray(BENCH_SUMMARY_FIELDS), doubleArrayOf(5000.0), recentCount = 1)!!
        assertTrue(panel.rttHistoryMs.isEmpty())
    }
}
