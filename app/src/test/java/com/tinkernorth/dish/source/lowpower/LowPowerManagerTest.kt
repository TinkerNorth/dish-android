// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.lowpower

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TOUCHES_PER_CYCLE = 1_000
private const val TOUCH_INTERVAL_MS = 5L

// Five seconds of a finger on the on-screen pad: every hundredth touch puts the dim off again.
private class TouchesOnThePad : Runnable {
    private var nowMs = 0L
    private val lpm = LowPowerManager(CoroutineScope(StandardTestDispatcher())) { nowMs }

    init {
        lpm.onLockStateChanged(active = true)
    }

    override fun run() {
        repeat(TOUCHES_PER_CYCLE) {
            nowMs += TOUCH_INTERVAL_MS
            lpm.onUserInteraction()
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LowPowerManagerTest {
    private fun TestScope.manager(): LowPowerManager = LowPowerManager(backgroundScope) { testScheduler.currentTime }

    @Test
    fun `state starts IDLE and transitions through 5 second countdown into ACTIVE`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            assertFalse(lpm.chrome.value.showStreamingHint)

            lpm.onLockStateChanged(active = true)
            assertTrue(lpm.chrome.value.showStreamingHint)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS - 1L)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
            assertEquals(5, lpm.chrome.value.countdownSeconds)
            assertFalse(lpm.chrome.value.showStreamingHint)

            for (expected in 4 downTo 1) {
                advanceTimeBy(LowPowerManager.MS_PER_SECOND)
                runCurrent()
                assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
                assertEquals(expected, lpm.chrome.value.countdownSeconds)
            }

            advanceTimeBy(LowPowerManager.MS_PER_SECOND)
            runCurrent()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
            assertEquals(0, lpm.chrome.value.countdownSeconds)
            assertFalse(lpm.chrome.value.showStreamingHint)
        }

    @Test
    fun `waking from ACTIVE or COUNTDOWN returns to IDLE and re-arms the inactivity timer`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)

            // Reach COUNTDOWN, wake up, verify timer re-armed for full inactivity window.
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            assertTrue(lpm.chrome.value.showStreamingHint)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS - 1L)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            // Reach ACTIVE, wake up, verify timer re-armed again.
            advanceTimeBy(1L + LowPowerManager.COUNTDOWN_SECONDS * LowPowerManager.MS_PER_SECOND)
            runCurrent()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)

            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            assertTrue(lpm.chrome.value.showStreamingHint)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
        }

    @Test
    fun `screen hold without streaming arms the dim while keeping the streaming hint hidden`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true, streaming = false)

            assertFalse(lpm.chrome.value.showStreamingHint)
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
        }

    @Test
    fun `suppressStreamingHint hides the streaming pill even while streaming`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true, streaming = true)
            assertTrue(lpm.chrome.value.showStreamingHint)

            lpm.suppressStreamingHint()
            assertFalse(lpm.chrome.value.showStreamingHint)
        }

    @Test
    fun `dimNow enters ACTIVE immediately only when streaming`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.dimNow()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            lpm.onLockStateChanged(active = true, streaming = true)
            lpm.dimNow()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
            assertFalse(lpm.chrome.value.showStreamingHint)
        }

    @Test
    fun `repeated lock updates while counting down or active do not reset phase`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            lpm.onLockStateChanged(active = true)
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
            assertFalse(lpm.chrome.value.showStreamingHint)

            advanceTimeBy(LowPowerManager.COUNTDOWN_SECONDS * LowPowerManager.MS_PER_SECOND)
            runCurrent()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)

            lpm.onLockStateChanged(active = true)
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
        }

    @Test
    fun `losing the lock cancels timer and returns to IDLE from every phase`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)
            lpm.onLockStateChanged(active = false)
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            assertFalse(lpm.chrome.value.showStreamingHint)

            lpm.onLockStateChanged(active = true)
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
            lpm.onLockStateChanged(active = false)
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            lpm.onLockStateChanged(active = true)
            lpm.dimNow()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
            lpm.onLockStateChanged(active = false)
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS * 2)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        }

    @Test
    fun `null inactivity delay disables automatic dimming`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)
            lpm.setInactivityDelayMs(null)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS * 3)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        }

    @Test
    fun `a shorter dim timeout is waited for at once`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)
            advanceTimeBy(1_000L)

            lpm.setInactivityDelayMs(5_000L)

            advanceTimeBy(4_999L)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
        }

    @Test
    fun `putting the dim off allocates nothing on the way to an input send`() {
        val touches = freshAppInstanceOf(TouchesOnThePad::class.java) as Runnable
        repeat(WARMUP_CYCLES) { touches.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, touches::run)

        assertEquals("expected zero bytes allocated across $TOUCHES_PER_CYCLE touches", 0L, allocated)
    }

    @Test
    fun `rapid user interaction while IDLE is debounced within 500 ms and re-arms after 500 ms`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)

            // First interaction at t=5000 re-arms timer.
            advanceTimeBy(5_000L)
            runCurrent()
            lpm.onUserInteraction()

            // Interactions at +100ms and +499ms are debounced (do NOT push the deadline further).
            advanceTimeBy(100L)
            lpm.onUserInteraction()
            advanceTimeBy(399L)
            lpm.onUserInteraction()

            // 15_000ms after the first interaction (14_501ms from now), countdown MUST start.
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS - 499L)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            // Wake and verify interaction after >= 500 ms window DOES push the deadline forward.
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            lpm.onUserInteraction()
            advanceTimeBy(500L)
            lpm.onUserInteraction()

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS - 1L)
            runCurrent()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
        }

    @Test
    fun `waking from ACTIVE or COUNTDOWN bypasses the 500 ms IDLE debounce immediately`() =
        runTest(StandardTestDispatcher()) {
            val lpm = manager()
            lpm.onLockStateChanged(active = true)
            lpm.onUserInteraction()
            lpm.dimNow()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)

            advanceTimeBy(50L)
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            advanceTimeBy(30L)
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}
