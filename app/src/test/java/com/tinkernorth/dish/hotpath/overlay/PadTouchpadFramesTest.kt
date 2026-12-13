// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import android.view.MotionEvent
import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.hotpath.input.EVERY_POINTER_LIFTING
import com.tinkernorth.dish.hotpath.input.NO_POINTER_LIFTING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

private const val FRAME_HELPER_CYCLES = 2000

private class PadTouchpadFramesCycle :
    Runnable,
    LongSupplier {
    private var checksum = 0L

    override fun run() {
        repeat(FRAME_HELPER_CYCLES) { i ->
            val action =
                when (i and 3) {
                    0 -> MotionEvent.ACTION_DOWN
                    1 -> MotionEvent.ACTION_MOVE
                    2 -> MotionEvent.ACTION_POINTER_UP
                    else -> MotionEvent.ACTION_CANCEL
                }
            val lifting = liftingIndexOf(action, actionIndex = 1)
            val step = resendStepFor(due = (i and 1) == 0, hasSink = true, routed = (i and 2) == 0)
            if (lifting >= 0 || step === ResendStep.SEND) checksum++
        }
    }

    override fun getAsLong(): Long = checksum
}

class PadTouchpadFramesTest {
    @Test
    fun `liftingIndexOf maps UP and POINTER_UP to actionIndex and CANCEL or hover to every pointer`() {
        assertEquals(0, liftingIndexOf(MotionEvent.ACTION_UP, actionIndex = 0))
        assertEquals(1, liftingIndexOf(MotionEvent.ACTION_POINTER_UP, actionIndex = 1))
        assertEquals(EVERY_POINTER_LIFTING, liftingIndexOf(MotionEvent.ACTION_CANCEL, actionIndex = 0))
        assertEquals(EVERY_POINTER_LIFTING, liftingIndexOf(MotionEvent.ACTION_HOVER_MOVE, actionIndex = 0))
        assertEquals(NO_POINTER_LIFTING, liftingIndexOf(MotionEvent.ACTION_DOWN, actionIndex = 0))
        assertEquals(NO_POINTER_LIFTING, liftingIndexOf(MotionEvent.ACTION_MOVE, actionIndex = 0))
    }

    @Test
    fun `resendStepFor sends when due with sink, forgets unrouted quiet slots, and keeps otherwise`() {
        assertEquals(ResendStep.SEND, resendStepFor(due = true, hasSink = true, routed = true))
        assertEquals(ResendStep.SEND, resendStepFor(due = true, hasSink = true, routed = false))
        assertEquals(ResendStep.KEEP, resendStepFor(due = true, hasSink = false, routed = true))
        assertEquals(ResendStep.FORGET, resendStepFor(due = false, hasSink = true, routed = false))
        assertEquals(ResendStep.KEEP, resendStepFor(due = false, hasSink = true, routed = true))
    }

    @Test
    fun `per-frame lifting and resend helpers allocate nothing`() {
        val cycle = freshAppInstanceOf(PadTouchpadFramesCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("helpers ran", (cycle as LongSupplier).asLong != 0L)
        assertEquals("expected zero bytes allocated across $FRAME_HELPER_CYCLES frames", 0L, allocated)
    }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}
