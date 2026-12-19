// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.lowpower

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class LowPowerManagerTest {
    private lateinit var window: Window
    private lateinit var streamingHint: LinearLayout
    private lateinit var lpm: LowPowerManager

    @Before
    fun setUp() {
        mockkStatic(Looper::class)
        every { Looper.getMainLooper() } returns mockk(relaxed = true)

        val params = WindowManager.LayoutParams()
        window =
            mockk(relaxed = true) {
                every { attributes } returns params
            }
        val countdownBanner = mockk<LinearLayout>(relaxed = true)
        val countdownSeconds = mockk<TextView>(relaxed = true)
        streamingHint = mockk(relaxed = true)

        lpm = LowPowerManager(window)
        lpm.views =
            LowPowerManager.Views(
                llCountdownBanner = countdownBanner,
                tvCountdownSeconds = countdownSeconds,
                llStreamingHint = streamingHint,
            )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    // Drives the state through the source's own protected setter (AbstractStateSource.setState),
    // which is what the manager's transitions call, rather than reaching into the flow.
    private fun setStateDirect(state: LowPowerManager.State) {
        val setter = LowPowerManager::class.java.superclass!!.getDeclaredMethod("setState", Any::class.java)
        setter.isAccessible = true
        setter.invoke(lpm, state)
    }

    @Test
    fun `state flow starts at IDLE`() {
        assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
    }

    @Test
    fun `state flow reflects ACTIVE when internal state advances`() {
        setStateDirect(LowPowerManager.State.ACTIVE)

        assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
    }

    @Test
    fun `state flow reflects COUNTDOWN when internal state advances`() {
        setStateDirect(LowPowerManager.State.COUNTDOWN)

        assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
    }

    @Test
    fun `state flow value reaches every enum entry`() {
        for (target in LowPowerManager.State.entries) {
            setStateDirect(target)
            assertEquals("state.value must mirror set state for $target", target, lpm.state.value)
        }
    }

    private fun setPrivateField(
        name: String,
        value: Any,
    ) {
        val field = LowPowerManager::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(lpm, value)
    }

    @Test
    fun `dismissing the dim re-arms the inactivity timer`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)

        setStateDirect(LowPowerManager.State.ACTIVE)

        lpm.onUserInteraction()

        assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        verify { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `dismissing the countdown still re-arms the inactivity timer`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)

        setStateDirect(LowPowerManager.State.COUNTDOWN)

        lpm.onUserInteraction()

        assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
        verify { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `streaming hint shows when wake state goes active while idle`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)

        lpm.onLockStateChanged(active = true)

        verify { streamingHint.visibility = View.VISIBLE }
    }

    @Test
    fun `streaming hint hides when wake state clears`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        lpm.onLockStateChanged(active = true)

        lpm.onLockStateChanged(active = false)

        val captured = mutableListOf<Int>()
        verify(atLeast = 1) { streamingHint.visibility = capture(captured) }
        assertEquals(View.GONE, captured.last())
    }

    @Test
    fun `streaming hint stays hidden while countdown banner is showing`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        setStateDirect(LowPowerManager.State.COUNTDOWN)

        lpm.onLockStateChanged(active = true)

        verify { streamingHint.visibility = View.GONE }
    }

    @Test
    fun `streaming hint reappears after user wakes from dim while still streaming`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        lpm.onLockStateChanged(active = true)
        setStateDirect(LowPowerManager.State.ACTIVE)

        lpm.onUserInteraction()

        val captured = mutableListOf<Int>()
        verify(atLeast = 1) { streamingHint.visibility = capture(captured) }
        assertEquals(View.VISIBLE, captured.last())
    }

    @Test
    fun `a screen hold without streaming arms the dim but keeps the streaming hint hidden`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)

        lpm.onLockStateChanged(active = true, streaming = false)

        verify { inactivityHandler.postDelayed(any(), 15_000L) }
        verify { streamingHint.visibility = View.GONE }
        verify(exactly = 0) { streamingHint.visibility = View.VISIBLE }
    }

    @Test
    fun `a lock while already counting down does not restart the timer`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        setStateDirect(LowPowerManager.State.COUNTDOWN)

        lpm.onLockStateChanged(active = true)

        verify(exactly = 0) { inactivityHandler.postDelayed(any(), any()) }
        assertEquals(LowPowerManager.State.COUNTDOWN, lpm.state.value)
    }

    @Test
    fun `a lock while already dimmed does not re-arm or reset`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        setStateDirect(LowPowerManager.State.ACTIVE)

        lpm.onLockStateChanged(active = true)

        verify(exactly = 0) { inactivityHandler.postDelayed(any(), any()) }
        assertEquals(LowPowerManager.State.ACTIVE, lpm.state.value)
    }

    @Test
    fun `losing the lock cancels from any state`() {
        val inactivityHandler = mockk<Handler>(relaxed = true)
        setPrivateField("inactivityHandler", inactivityHandler)
        for (state in LowPowerManager.State.entries) {
            setStateDirect(state)

            lpm.onLockStateChanged(active = false)

            assertEquals("from $state", LowPowerManager.State.IDLE, lpm.state.value)
        }
        verify(atLeast = 3) { inactivityHandler.removeCallbacks(any()) }
    }

    // ── the countdown tick: it counts the second in progress, floor(ms / 1000) + 1 ──

    @Test
    fun `the last moment of the countdown reads one`() {
        assertEquals(1L, countdownSecondsShown(millisUntilFinished = 0L))
        assertEquals(1L, countdownSecondsShown(millisUntilFinished = 999L))
    }

    @Test
    fun `a tick just short of a whole second reads that second`() {
        assertEquals(3L, countdownSecondsShown(millisUntilFinished = 2_999L))
        assertEquals(5L, countdownSecondsShown(millisUntilFinished = 4_999L))
    }

    @Test
    fun `a tick on an exact whole second reads the next one up`() {
        assertEquals(2L, countdownSecondsShown(millisUntilFinished = 1_000L))
        assertEquals(4L, countdownSecondsShown(millisUntilFinished = 3_000L))
    }

    @Test
    fun `a tick between whole seconds reads the second in progress`() {
        assertEquals(4L, countdownSecondsShown(millisUntilFinished = 3_500L))
    }

    // ── D-82 Pillar 3: 500 ms IDLE debounce prevents looper thrash on scroll ACTION_MOVE ──

    private fun managerWithClock(
        clock: () -> Long,
        inactivityHandler: Handler,
    ): LowPowerManager =
        LowPowerManager(window, clock).also { instance ->
            LowPowerManager::class.java.getDeclaredField("inactivityHandler").apply {
                isAccessible = true
                set(instance, inactivityHandler)
            }
        }

    private fun setInstanceState(
        instance: LowPowerManager,
        state: LowPowerManager.State,
    ) {
        LowPowerManager::class.java.superclass!!.getDeclaredMethod("setState", Any::class.java).apply {
            isAccessible = true
            invoke(instance, state)
        }
    }

    @Test
    fun `rapid user interaction while IDLE is debounced within 500 ms window`() {
        var nowMs = 1_000L
        val inactivityHandler = mockk<Handler>(relaxed = true)
        val debounced = managerWithClock({ nowMs }, inactivityHandler)
        debounced.onLockStateChanged(active = true)
        clearMocks(inactivityHandler, answers = false)

        debounced.onUserInteraction()
        nowMs = 1_100L
        debounced.onUserInteraction()
        nowMs = 1_499L
        debounced.onUserInteraction()

        verify(exactly = 1) { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `user interaction after 500 ms window re-arms timer once per window`() {
        var nowMs = 1_000L
        val inactivityHandler = mockk<Handler>(relaxed = true)
        val debounced = managerWithClock({ nowMs }, inactivityHandler)
        debounced.onLockStateChanged(active = true)
        clearMocks(inactivityHandler, answers = false)

        debounced.onUserInteraction()
        nowMs = 1_500L
        debounced.onUserInteraction()

        verify(exactly = 2) { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `waking from ACTIVE bypasses the 500 ms IDLE debounce immediately`() {
        var nowMs = 1_000L
        val inactivityHandler = mockk<Handler>(relaxed = true)
        val debounced = managerWithClock({ nowMs }, inactivityHandler)
        debounced.onLockStateChanged(active = true)
        debounced.onUserInteraction()
        setInstanceState(debounced, LowPowerManager.State.ACTIVE)
        clearMocks(inactivityHandler, answers = false)

        nowMs = 1_050L
        debounced.onUserInteraction()

        assertEquals(LowPowerManager.State.IDLE, debounced.state.value)
        verify(exactly = 1) { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `waking from COUNTDOWN bypasses the 500 ms IDLE debounce immediately`() {
        var nowMs = 1_000L
        val inactivityHandler = mockk<Handler>(relaxed = true)
        val debounced = managerWithClock({ nowMs }, inactivityHandler)
        debounced.onLockStateChanged(active = true)
        debounced.onUserInteraction()
        setInstanceState(debounced, LowPowerManager.State.COUNTDOWN)
        clearMocks(inactivityHandler, answers = false)

        nowMs = 1_050L
        debounced.onUserInteraction()

        assertEquals(LowPowerManager.State.IDLE, debounced.state.value)
        verify(exactly = 1) { inactivityHandler.postDelayed(any(), 15_000L) }
    }

    @Test
    fun `starting countdown without attached views keeps state IDLE`() {
        lpm.views = null
        val startCountdown = LowPowerManager::class.java.getDeclaredMethod("startCountdown")
        startCountdown.isAccessible = true

        startCountdown.invoke(lpm)

        assertEquals(LowPowerManager.State.IDLE, lpm.state.value)
    }
}
