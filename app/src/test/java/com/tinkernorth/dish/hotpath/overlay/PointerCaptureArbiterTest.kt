// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import org.junit.Assert.assertEquals
import org.junit.Test

private class PointerCaptureArbiterCycle : Runnable {
    private val arbiter = PointerCaptureArbiter()

    override fun run() {
        repeat(1000) { i ->
            val blocking = (i and 1) == 0
            arbiter.reconcile(
                windowHasFocus = true,
                padTouchpadNeedsCapture = false,
                hardwareMouseConnected = true,
                chromeOrImeBlocking = blocking,
            )
        }
    }
}

class PointerCaptureArbiterTest {
    @Test
    fun `coordinates hardware mouse and pad touchpad capture and releases whenever chrome or IME opens`() {
        val arbiter = PointerCaptureArbiter()
        assertEquals(
            CaptureTransition.REQUEST,
            arbiter.reconcile(
                windowHasFocus = true,
                padTouchpadNeedsCapture = false,
                hardwareMouseConnected = true,
                chromeOrImeBlocking = false,
            ),
        )
        assertEquals(
            CaptureTransition.NONE,
            arbiter.reconcile(
                windowHasFocus = true,
                padTouchpadNeedsCapture = true,
                hardwareMouseConnected = true,
                chromeOrImeBlocking = false,
            ),
        )
        assertEquals(
            CaptureTransition.RELEASE,
            arbiter.reconcile(
                windowHasFocus = true,
                padTouchpadNeedsCapture = true,
                hardwareMouseConnected = true,
                chromeOrImeBlocking = true,
            ),
        )
        assertEquals(
            CaptureTransition.REQUEST,
            arbiter.reconcile(
                windowHasFocus = true,
                padTouchpadNeedsCapture = true,
                hardwareMouseConnected = false,
                chromeOrImeBlocking = false,
            ),
        )
        assertEquals(
            CaptureTransition.RELEASE,
            arbiter.reconcile(
                windowHasFocus = false,
                padTouchpadNeedsCapture = true,
                hardwareMouseConnected = false,
                chromeOrImeBlocking = false,
            ),
        )
    }

    @Test
    fun `steady-state reconciliation allocates zero bytes`() {
        val cycle = PointerCaptureArbiterCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
