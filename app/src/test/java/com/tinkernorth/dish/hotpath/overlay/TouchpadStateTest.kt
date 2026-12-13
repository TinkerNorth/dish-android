// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

private const val TOUCHPAD_COPY_CYCLES = 2000

private class TouchpadStateCopyCycle :
    Runnable,
    LongSupplier {
    private val source =
        TouchpadState(
            finger0Active = true,
            finger1Active = true,
            buttonPressed = true,
            finger0TrackingId = 7,
            finger0X = 1200,
            finger0Y = -300,
            finger1TrackingId = 8,
            finger1X = -1500,
            finger1Y = 900,
            eventTimeMs = 1_234_567L,
        )
    private val target = TouchpadState()
    private var copies = 0L

    override fun run() {
        repeat(TOUCHPAD_COPY_CYCLES) { i ->
            source.finger0X = (i and 0x3FF).toShort()
            target.copyFrom(source)
            if (target.anyFingerDown()) copies++
        }
    }

    override fun getAsLong(): Long = copies
}

class TouchpadStateTest {
    @Test
    fun `default state reports no fingers down`() {
        val s = TouchpadState()
        assertFalse(s.anyFingerDown())
    }

    @Test
    fun `finger0 alone counts as a finger down`() {
        val s = TouchpadState(finger0Active = true)
        assertTrue(s.anyFingerDown())
    }

    @Test
    fun `finger1 alone counts as a finger down`() {
        val s = TouchpadState(finger1Active = true)
        assertTrue(s.anyFingerDown())
    }

    @Test
    fun `both fingers down counts as a finger down`() {
        val s =
            TouchpadState(
                finger0Active = true,
                finger1Active = true,
            )
        assertTrue(s.anyFingerDown())
    }

    @Test
    fun `buttonPressed field is independent of finger state`() {
        val s =
            TouchpadState(
                buttonPressed = true,
                finger0Active = false,
                finger1Active = false,
            )
        assertFalse(s.anyFingerDown())
    }

    @Test
    fun `eventTimeMs field defaults to zero and is independently settable`() {
        val default = TouchpadState()
        assertEquals(0L, default.eventTimeMs)
        val set =
            TouchpadState(
                finger0Active = true,
                eventTimeMs = 1_234_567L,
            )
        assertEquals(1_234_567L, set.eventTimeMs)
        assertTrue(set.anyFingerDown())
    }

    // Every field differs from its default, so copying any one of them wrong shows.
    @Test
    fun `copyFrom takes every field of the other state in place`() {
        val source =
            TouchpadState(
                finger0Active = true,
                finger1Active = true,
                buttonPressed = true,
                finger0TrackingId = 7,
                finger0X = 1200,
                finger0Y = -300,
                finger1TrackingId = 8,
                finger1X = -1500,
                finger1Y = 900,
                eventTimeMs = 1_234_567L,
            )
        val target = TouchpadState()
        target.copyFrom(source)
        assertEquals(source, target)
    }

    @Test
    fun `in-place copyFrom and finger checks allocate nothing per frame`() {
        val cycle = freshAppInstanceOf(TouchpadStateCopyCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("copies ran", (cycle as LongSupplier).asLong > 0)
        assertEquals("expected zero bytes allocated across $TOUCHPAD_COPY_CYCLES copies", 0L, allocated)
    }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}
