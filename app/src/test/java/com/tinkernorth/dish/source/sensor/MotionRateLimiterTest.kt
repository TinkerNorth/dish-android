// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.sensor

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.source.sensor.MotionRateLimiter.MotionSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

class MotionRateLimiterTest {
    private val emitted = mutableListOf<Pair<MotionSample, Int>>()
    private val emit = MotionRateLimiter.Emit { s, dt -> emitted += s to dt }

    private fun limiter(nowUs: () -> Long) = MotionRateLimiter(MotionRateLimiter.Clock(nowUs))

    private val anySample = MotionSample(1, 2, 3, 4, 5, 6)

    @Test
    fun `first sample emits with delta zero`() {
        val now = 1_000_000L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        assertEquals(1, emitted.size)
        assertEquals(0, emitted[0].second)
    }

    @Test
    fun `sample inside 4 ms gate drops`() {
        var now = 1_000_000L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        now = 1_000_000L + 3_999
        assertFalse(rl.publish(0, anySample, emit))
        assertEquals(1, emitted.size)
    }

    @Test
    fun `sample at exactly 4 ms boundary forwards`() {
        var now = 0L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        now = MotionRateLimiter.MIN_INTERVAL_US
        assertTrue(rl.publish(0, anySample, emit))
        assertEquals(2, emitted.size)
        assertEquals(MotionRateLimiter.MIN_INTERVAL_US.toInt(), emitted[1].second)
    }

    @Test
    fun `dropped attempts do not advance the gate`() {
        var now = 0L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        now = 1_000
        assertFalse(rl.publish(0, anySample, emit))
        now = 2_000
        assertFalse(rl.publish(0, anySample, emit))
        now = 3_000
        assertFalse(rl.publish(0, anySample, emit))
        now = 4_000
        assertTrue(rl.publish(0, anySample, emit))
        assertEquals(2, emitted.size)
    }

    @Test
    fun `gate is per-controller`() {
        var now = 0L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        assertTrue(rl.publish(1, anySample, emit))
        now = 1_000
        assertFalse(rl.publish(0, anySample, emit))
        assertFalse(rl.publish(1, anySample, emit))
        assertEquals(2, emitted.size)
    }

    @Test
    fun `clear resets the per-controller gate`() {
        var now = 0L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        rl.clear(0)
        now = 1
        assertTrue(rl.publish(0, anySample, emit))
        assertEquals(2, emitted.size)
        assertEquals(0, emitted[1].second)
    }

    @Test
    fun `sample data passes through verbatim`() {
        val now = 0L
        val rl = limiter { now }

        val s = MotionSample(100, -200, 300, -400, 500, -600)
        rl.publish(0, s, emit)
        assertEquals(s, emitted[0].first)
    }

    @Test
    fun `documented default rate is 250 Hz with 4000 us interval`() {
        assertEquals(250, MotionRateLimiter.RATE_LIMIT_HZ)
        assertEquals(4_000L, MotionRateLimiter.MIN_INTERVAL_US)
    }

    @Test
    fun `delta clamps at uint32 max for absurd gaps`() {
        var now = 0L
        val rl = limiter { now }

        assertTrue(rl.publish(0, anySample, emit))
        now = 0x1_0000_0000L
        assertTrue(rl.publish(0, anySample, emit))
        assertEquals(-1, emitted[1].second)
    }

    @Test
    fun `admitDeltaUs admits without allocating across steady-state motion bursts`() {
        val cycle = freshAppInstanceOf(MotionAdmitCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("motion samples admitted", (cycle as LongSupplier).asLong > 0L)
        assertEquals("expected zero bytes allocated on admitDeltaUs", 0L, allocated)
    }

    @Test
    fun `clearAll wipes every controller`() {
        var now = 0L
        val rl = limiter { now }

        rl.publish(0, anySample, emit)
        rl.publish(1, anySample, emit)
        rl.clearAll()
        now = 1
        assertTrue(rl.publish(0, anySample, emit))
        assertTrue(rl.publish(1, anySample, emit))
        assertEquals(0, emitted[2].second)
        assertEquals(0, emitted[3].second)
    }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}

private const val MOTION_ADMIT_CYCLES = 2000

private class MotionAdmitCycle :
    Runnable,
    LongSupplier {
    private var nowUs = 0L
    private val limiter = MotionRateLimiter(MotionRateLimiter.Clock { nowUs })
    private var admitted = 0L

    override fun run() {
        repeat(MOTION_ADMIT_CYCLES) {
            nowUs += MotionRateLimiter.MIN_INTERVAL_US
            val delta = limiter.admitDeltaUs(0)
            if (delta != MotionRateLimiter.RATE_LIMITED) admitted += delta
        }
    }

    override fun getAsLong(): Long = admitted
}
