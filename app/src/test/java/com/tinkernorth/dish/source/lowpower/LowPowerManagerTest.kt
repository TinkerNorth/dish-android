// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.lowpower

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

@OptIn(ExperimentalCoroutinesApi::class)
class LowPowerManagerTest {
    private fun TestScope.manager(clock: () -> Long = { testScheduler.currentTime }): LowPowerManager =
        LowPowerManager(backgroundScope, clock)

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
    fun `rapid user interaction while IDLE is debounced within 500 ms and re-arms after 500 ms`() =
        runTest(StandardTestDispatcher()) {
            var nowMs = 1_000L
            val lpm = manager { nowMs }
            lpm.onLockStateChanged(active = true)

            // First interaction at t=1000 re-arms timer.
            advanceTimeBy(5_000L)
            runCurrent()
            lpm.onUserInteraction()

            // Interactions at +100ms and +499ms are debounced (do NOT push the deadline further).
            advanceTimeBy(100L)
            nowMs = 1_100L
            lpm.onUserInteraction()
            advanceTimeBy(399L)
            nowMs = 1_499L
            lpm.onUserInteraction()

            // 15_000ms after the first interaction (14_501ms from now), countdown MUST start.
            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS - 499L)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            // Wake and verify interaction after >= 500 ms window DOES push the deadline forward.
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
            nowMs = 2_000L
            lpm.onUserInteraction()
            advanceTimeBy(500L)
            nowMs = 2_500L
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
            var nowMs = 1_000L
            val lpm = manager { nowMs }
            lpm.onLockStateChanged(active = true)
            lpm.onUserInteraction()
            lpm.dimNow()
            assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)

            nowMs = 1_050L
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)

            advanceTimeBy(LowPowerManager.INACTIVITY_DELAY_MS)
            runCurrent()
            assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)

            nowMs = 1_080L
            lpm.onUserInteraction()
            assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        }
}
