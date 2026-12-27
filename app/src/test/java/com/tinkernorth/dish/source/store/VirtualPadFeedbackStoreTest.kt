// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.source.lights.opaqueArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class VirtualPadFeedbackStoreTest {
    @Test
    fun `concurrent updates to disjoint feedback fields never lose an update`() {
        repeat(CONCURRENT_ROUNDS) { round ->
            val store = VirtualPadFeedbackStore()
            val start = CountDownLatch(1)
            val r = (round * 11 + 1) and 0xFF
            val g = (round * 17 + 2) and 0xFF
            val b = (round * 23 + 3) and 0xFF
            val mask = (round and 0x1E) or 0x01

            val workers =
                listOf(
                    startAfter(start) { store.setLightbar(r, g, b) },
                    startAfter(start) { store.setPlayerLeds(mask) },
                    startAfter(start) { store.setTriggerEffects(leftActive = true, rightActive = true) },
                    startAfter(start) { store.setMicLed(MIC_LED_PULSE) },
                )
            start.countDown()
            workers.forEach { it.join(JOIN_TIMEOUT_MS) }

            val snap = store.state.value
            assertEquals("lightbar lost on round $round", opaqueArgb(r, g, b), snap.lightbarColor)
            assertEquals("player LEDs lost on round $round", mask, snap.playerLedMask)
            assertTrue("left trigger effect lost on round $round", snap.leftTriggerEffect)
            assertTrue("right trigger effect lost on round $round", snap.rightTriggerEffect)
            assertEquals("mic LED lost on round $round", MIC_LED_PULSE, snap.micLedState)
        }
    }

    private fun startAfter(
        latch: CountDownLatch,
        action: () -> Unit,
    ): Thread = Thread(GateRunnable(latch, action)).also(Thread::start)

    private class GateRunnable(
        private val latch: CountDownLatch,
        private val action: () -> Unit,
    ) : Runnable {
        override fun run() {
            latch.await()
            action()
        }
    }

    private companion object {
        const val CONCURRENT_ROUNDS = 20
        const val JOIN_TIMEOUT_MS = 5_000L
    }
}
