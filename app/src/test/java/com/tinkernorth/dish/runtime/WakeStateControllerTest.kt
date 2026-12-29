// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayComposerHarness
import com.tinkernorth.dish.composer.WakeStateComposer
import com.tinkernorth.dish.composer.summary
import com.tinkernorth.dish.core.model.LeaveBehavior
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeStateControllerTest {
    private class TestOwner : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private lateinit var context: Context
    private lateinit var powerManager: PowerManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiManager: WifiManager
    private lateinit var wifiLock: WifiManager.WifiLock
    private lateinit var play: PlayComposerHarness
    private lateinit var scope: TestScope

    private val bindingsFlow get() = play.bindings
    private val connectionsFlow get() = play.connections

    @Before
    fun setUp() {
        wakeLock =
            mockk(relaxed = true) {
                every { isHeld } returns true
            }
        powerManager =
            mockk {
                every { newWakeLock(any(), any()) } returns wakeLock
            }
        wifiLock =
            mockk(relaxed = true) {
                every { isHeld } returns true
            }
        wifiManager =
            mockk {
                every { createWifiLock(any<Int>(), any<String>()) } returns wifiLock
            }
        context =
            mockk {
                every { getSystemService(Context.POWER_SERVICE) } returns powerManager
                every { getSystemService(Context.WIFI_SERVICE) } returns wifiManager
            }
        scope = TestScope(StandardTestDispatcher())
        play = PlayComposerHarness(scope, padIds = setOf(PAD))
        play.comeOnScreen()
    }

    // The renewal never ends on its own, so it runs in the scope runTest cancels when the test
    // body is done: left in any other, runTest would advance through renewals for ever.
    private fun controllerIn(renewals: CoroutineScope) = WakeStateController(context, WakeStateComposer(play.composer, scope), renewals)

    private fun TestScope.buildAndStart(): Pair<WakeStateController, TestOwner> {
        val controller = controllerIn(backgroundScope)
        val owner = TestOwner()
        owner.registry.addObserver(controller)
        owner.registry.currentState = Lifecycle.State.STARTED
        scope.testScheduler.runCurrent()
        return controller to owner
    }

    private fun summary(
        id: String,
        live: LinkState,
    ) = ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = id,
        detail = "",
        live = live,
        boundSlotIds = emptyList(),
    )

    @Test
    fun `before ON_START both flows hold their initial defaults`() {
        val controller = controllerIn(scope.backgroundScope)
        assertEquals(0, controller.streamingSlotCount.value)
        assertFalse(controller.shouldKeepScreenOn.value)
    }

    @Test
    fun `ON_START with empty hub leaves shouldKeepScreenOn false`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            assertEquals(0, controller.streamingSlotCount.value)
            assertFalse(controller.shouldKeepScreenOn.value)
            verify(exactly = 0) { powerManager.newWakeLock(any(), any()) }
        }

    @Test
    fun `bound slot on CONNECTED connection sets shouldKeepScreenOn`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            assertEquals(1, controller.streamingSlotCount.value)
            assertTrue(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) {
                powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, any())
            }
            // Timeout overload required for lint's WakelockTimeout check.
            verify(exactly = 1) { wakeLock.acquire(any<Long>()) }
        }

    @Test
    fun `bound slot on CONNECTING connection does NOT count as streaming`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connecting))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            assertEquals(0, controller.streamingSlotCount.value)
            assertFalse(controller.shouldKeepScreenOn.value)
            verify(exactly = 0) { powerManager.newWakeLock(any(), any()) }
        }

    @Test
    fun `bound slot whose connection is missing from summaries does not count`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            bindingsFlow.value = mapOf("virtual" to "s:gone")
            scope.testScheduler.runCurrent()

            assertEquals(0, controller.streamingSlotCount.value)
            assertFalse(controller.shouldKeepScreenOn.value)
        }

    @Test
    fun `multiple bound slots on one CONNECTED connection count separately`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1", "5" to "s:1")
            scope.testScheduler.runCurrent()

            assertEquals(2, controller.streamingSlotCount.value)
            assertTrue(controller.shouldKeepScreenOn.value)
        }

    @Test
    fun `releasing the last bound connection turns shouldKeepScreenOn back off`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()
            assertTrue(controller.shouldKeepScreenOn.value)

            connectionsFlow.value = listOf(summary("s:1", LinkState.Saved))
            scope.testScheduler.runCurrent()

            assertEquals(0, controller.streamingSlotCount.value)
            assertFalse(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) { wakeLock.release() }
        }

    @Test
    fun `repeated CONNECTED state does not re-acquire the wake lock`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            bindingsFlow.value = mapOf("virtual" to "s:1", "5" to "s:1")
            scope.testScheduler.runCurrent()

            assertEquals(2, controller.streamingSlotCount.value)
            assertTrue(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) { powerManager.newWakeLock(any(), any()) }
            verify(exactly = 1) { wakeLock.acquire(any<Long>()) }
        }

    @Test
    fun `ON_STOP releases the wake lock and zeros both flows`() =
        runTest(scope.testScheduler) {
            val (controller, owner) = buildAndStart()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()
            assertTrue(controller.shouldKeepScreenOn.value)

            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.runCurrent()

            assertEquals(0, controller.streamingSlotCount.value)
            assertFalse(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) { wakeLock.release() }
        }

    @Test
    fun `re-START after STOP starts a fresh collector and re-derives state`() =
        runTest(scope.testScheduler) {
            val (controller, owner) = buildAndStart()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.runCurrent()
            assertFalse(controller.shouldKeepScreenOn.value)

            owner.registry.currentState = Lifecycle.State.STARTED
            scope.testScheduler.runCurrent()

            // onStop nulls the cached wakeLock so onStart goes through newWakeLock again.
            assertTrue(controller.shouldKeepScreenOn.value)
            assertEquals(1, controller.streamingSlotCount.value)
            verify(exactly = 2) { powerManager.newWakeLock(any(), any()) }
        }

    @Test
    fun `ON_STOP without an active wake lock is a no-op on release`() =
        runTest(scope.testScheduler) {
            val (_, owner) = buildAndStart()
            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.runCurrent()

            verify(exactly = 0) { wakeLock.acquire() }
            verify(exactly = 0) { wakeLock.release() }
        }

    @Test
    fun `an upstream change after ON_STOP does not repopulate the streaming count`() =
        runTest(scope.testScheduler) {
            val (controller, owner) = buildAndStart()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()
            assertEquals(1, controller.streamingSlotCount.value)

            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.runCurrent()
            assertEquals(0, controller.streamingSlotCount.value)

            // Once stopped, a late upstream change must keep the count at zero so the foreground service
            // is not restarted while the app is backgrounded.
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1", "5" to "s:1")
            scope.testScheduler.runCurrent()
            assertEquals(0, controller.streamingSlotCount.value)
        }

    @Test
    fun `bound slot on CONNECTED connection acquires the wifi lock`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            assertTrue(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) { wifiManager.createWifiLock(any<Int>(), any<String>()) }
            verify(exactly = 1) { wifiLock.acquire() }
        }

    @Test
    fun `releasing the last bound connection releases the wifi lock`() =
        runTest(scope.testScheduler) {
            buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Saved))
            scope.testScheduler.runCurrent()

            verify(exactly = 1) { wifiLock.release() }
        }

    @Test
    fun `repeated CONNECTED state does not re-acquire the wifi lock`() =
        runTest(scope.testScheduler) {
            buildAndStart()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            bindingsFlow.value = mapOf("virtual" to "s:1", "5" to "s:1")
            scope.testScheduler.runCurrent()

            verify(exactly = 1) { wifiManager.createWifiLock(any<Int>(), any<String>()) }
            verify(exactly = 1) { wifiLock.acquire() }
        }

    @Test
    fun `ON_STOP releases the wifi lock`() =
        runTest(scope.testScheduler) {
            val (_, owner) = buildAndStart()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.runCurrent()

            verify(exactly = 1) { wifiLock.release() }
        }

    @Test
    fun `a lock the OS already dropped is not released twice`() =
        runTest(scope.testScheduler) {
            buildAndStart()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf("virtual" to "s:1")
            scope.testScheduler.runCurrent()

            every { wakeLock.isHeld } returns false
            every { wifiLock.isHeld } returns false
            connectionsFlow.value = listOf(summary("s:1", LinkState.Saved))
            scope.testScheduler.runCurrent()

            verify(exactly = 0) { wakeLock.release() }
            verify(exactly = 0) { wifiLock.release() }
        }

    @Test
    fun `below Q the high-performance lock is the only full lock there is`() {
        // 3 is the platform's WIFI_MODE_FULL_HIGH_PERF, pinned as a literal so the legacy branch is
        // checked against the value the OS defines, not against its own constant.
        assertEquals(3, WIFI_MODE_FULL_HIGH_PERF_LEGACY)
        assertEquals(listOf(WIFI_MODE_FULL_HIGH_PERF_LEGACY), wifiLockModes(Build.VERSION_CODES.P))
    }

    @Test
    fun `from Q to Tiramisu low latency is held with high performance for the screen off`() {
        val both = listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WIFI_MODE_FULL_HIGH_PERF_LEGACY)

        assertEquals(both, wifiLockModes(Build.VERSION_CODES.Q))
        assertEquals(both, wifiLockModes(Build.VERSION_CODES.TIRAMISU))
    }

    @Test
    fun `from Upside Down Cake low latency is the one lock, the other folded into it`() {
        assertEquals(listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY), wifiLockModes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }

    @Test
    fun `the wake lock is not reference counted, so a renewal replaces its timeout`() =
        runTest(scope.testScheduler) {
            buildAndStart()
            startStreaming()

            verify(exactly = 1) { wakeLock.setReferenceCounted(false) }
            verify(exactly = 1) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }

    @Test
    fun `a held wake lock is renewed inside its timeout for as long as it is needed`() =
        runTest(scope.testScheduler) {
            buildAndStart()
            startStreaming()

            scope.testScheduler.advanceTimeBy(WAKE_LOCK_RENEW_MS)
            scope.testScheduler.runCurrent()
            verify(exactly = 2) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }

            scope.testScheduler.advanceTimeBy(WAKE_LOCK_RENEW_MS)
            scope.testScheduler.runCurrent()
            verify(exactly = 3) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }

    @Test
    fun `the renewal lands before the timeout would let the lock go`() {
        assertTrue(WAKE_LOCK_RENEW_MS < WAKE_LOCK_TIMEOUT_MS)
    }

    @Test
    fun `a released wake lock is renewed no more`() =
        runTest(scope.testScheduler) {
            buildAndStart()
            startStreaming()
            connectionsFlow.value = listOf(summary("s:1", LinkState.Saved))
            scope.testScheduler.runCurrent()

            scope.testScheduler.advanceTimeBy(WAKE_LOCK_RENEW_MS * 3)
            scope.testScheduler.runCurrent()

            verify(exactly = 1) { wakeLock.acquire(any<Long>()) }
        }

    @Test
    fun `ON_STOP ends the renewal with the lock`() =
        runTest(scope.testScheduler) {
            val (_, owner) = buildAndStart()
            startStreaming()

            owner.registry.currentState = Lifecycle.State.CREATED
            scope.testScheduler.advanceTimeBy(WAKE_LOCK_RENEW_MS * 3)
            scope.testScheduler.runCurrent()

            verify(exactly = 1) { wakeLock.acquire(any<Long>()) }
        }

    @Test
    fun `with background play chosen a Direct pad on screen holds the locks and the screen`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()
            play.plugIn(setOf(DIRECT_PAD))
            play.choose(LeaveBehavior.BACKGROUND)

            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf(DIRECT_PAD.toString() to "s:1")
            scope.testScheduler.runCurrent()

            assertEquals(1, controller.streamingSlotCount.value)
            assertTrue(controller.shouldKeepScreenOn.value)
            verify(exactly = 1) { wakeLock.acquire(any<Long>()) }
            verify(exactly = 1) { wifiLock.acquire() }
        }

    @Test
    fun `off screen a Direct pad whose link dropped keeps the locks for the reconnect`() =
        runTest(scope.testScheduler) {
            val (controller, _) = buildAndStart()
            play.plugIn(setOf(DIRECT_PAD))
            play.choose(LeaveBehavior.BACKGROUND)
            connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
            bindingsFlow.value = mapOf(DIRECT_PAD.toString() to "s:1")
            play.leaveTheScreen()
            scope.testScheduler.runCurrent()

            connectionsFlow.value = listOf(summary("s:1", LinkState.Saved))
            scope.testScheduler.runCurrent()

            assertEquals(0, controller.streamingSlotCount.value)
            verify(exactly = 0) { wakeLock.release() }
            verify(exactly = 0) { wifiLock.release() }
        }

    private fun startStreaming() {
        connectionsFlow.value = listOf(summary("s:1", LinkState.Connected))
        bindingsFlow.value = mapOf("virtual" to "s:1")
        scope.testScheduler.runCurrent()
    }

    private companion object {
        const val PAD = 5
        const val DIRECT_PAD = -1000
    }
}
