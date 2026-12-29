// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.runtime.LifecycleRegistryFactory
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.source.connection.HeartbeatCount
import com.tinkernorth.dish.source.connection.HeartbeatReader
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Background play measured on virtual time: the test's clock is the scheduler's, so the minutes
// told are exactly the time the test let pass.
@OptIn(ExperimentalCoroutinesApi::class)
class AwayMeterTest {
    private val dispatcher = StandardTestDispatcher()
    private val heartbeats = mockk<HeartbeatReader>()
    private var session = FIRST_SESSION
    private var sent = 100L
    private var answered = 100L

    private class Metering(
        val play: PlayComposerHarness,
        val streaming: StreamingLifecycle,
        val meter: AwayMeter,
    )

    private fun TestScope.onScreen(behavior: LeaveBehavior = LeaveBehavior.BACKGROUND): Metering {
        val play =
            PlayComposerHarness(
                backgroundScope,
                bindings = mapOf(DIRECT_SLOT to PC),
                connections = listOf(satelliteLink(PC, LinkState.Connected)),
                padIds = setOf(DIRECT_PAD),
            )
        val streaming =
            StreamingLifecycle(
                play.composer,
                serviceUp(),
                backgroundScope,
                dispatcher,
                LifecycleRegistryFactory(LifecycleRegistry::createUnsafe),
            )
        every { heartbeats.countsFor(any()) } answers { mapOf(PC to HeartbeatCount(session, sent, answered)) }
        val meter = AwayMeter(streaming, play.composer, heartbeats, backgroundScope)
        streaming.install()
        backgroundScope.launch(dispatcher) { meter.measure { testScheduler.currentTime } }
        play.choose(behavior)
        play.comeOnScreen()
        testScheduler.runCurrent()
        return Metering(play, streaming, meter)
    }

    private fun TestScope.pass(ms: Long) {
        testScheduler.advanceTimeBy(ms)
        testScheduler.runCurrent()
    }

    private fun TestScope.leave(metering: Metering) {
        metering.play.leaveTheScreen()
        testScheduler.runCurrent()
    }

    private fun TestScope.comeBack(metering: Metering) {
        metering.play.comeOnScreen()
        testScheduler.runCurrent()
    }

    private fun TestScope.setTheLink(
        metering: Metering,
        live: LinkState,
    ) {
        metering.play.connections.value = listOf(satelliteLink(PC, live))
        testScheduler.runCurrent()
    }

    @Test
    fun `coming back tells how long Dish streamed off screen and what the link answered meanwhile`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            sent += 300
            answered += 298

            pass(TEN_MINUTES)
            comeBack(metering)

            assertEquals(AwayNumbers(minutes = 10, checksSent = 300, checksAnswered = 298, drops = 0), metering.meter.state.value)
        }

    @Test
    fun `a drop shorter than the gap between two looks is still counted`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            pass(A_FEW_SECONDS)

            setTheLink(metering, LinkState.Connecting)
            pass(A_FEW_SECONDS)
            setTheLink(metering, LinkState.Connected)
            pass(TEN_MINUTES)
            comeBack(metering)

            assertEquals(
                1,
                metering.meter.state.value
                    ?.drops,
            )
        }

    @Test
    fun `what a session counted before it reopened is kept, because the meter looks while away`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            sent += 150
            answered += 150
            pass(TEN_MINUTES)

            session = REOPENED_SESSION
            sent = 10
            answered = 10
            pass(TEN_MINUTES)
            comeBack(metering)

            assertEquals(AwayNumbers(minutes = 20, checksSent = 160, checksAnswered = 160, drops = 0), metering.meter.state.value)
        }

    @Test
    fun `a quick trip away tells nothing`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)

            pass(A_FEW_SECONDS)
            comeBack(metering)

            assertNull(metering.meter.state.value)
        }

    @Test
    fun `with pausing chosen nothing streams off screen, so nothing is told`() =
        runTest(dispatcher) {
            val metering = onScreen(LeaveBehavior.PAUSE)
            leave(metering)

            pass(TEN_MINUTES)
            comeBack(metering)

            assertNull(metering.meter.state.value)
        }

    @Test
    fun `background play that stops by itself is told for the time it lasted`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            pass(TEN_MINUTES)

            metering.streaming.stopForIdle()
            testScheduler.runCurrent()
            pass(TEN_MINUTES)

            assertEquals(
                10,
                metering.meter.state.value
                    ?.minutes,
            )
        }

    @Test
    fun `what was told stays until it is acknowledged`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            pass(TEN_MINUTES)
            comeBack(metering)
            pass(TEN_MINUTES)
            assertEquals(
                10,
                metering.meter.state.value
                    ?.minutes,
            )

            metering.meter.acknowledge()

            assertNull(metering.meter.state.value)
        }

    @Test
    fun `a second trip is told on its own`() =
        runTest(dispatcher) {
            val metering = onScreen()
            leave(metering)
            pass(TEN_MINUTES)
            comeBack(metering)
            metering.meter.acknowledge()
            sent += 1_000
            answered += 1_000

            leave(metering)
            sent += 60
            answered += 60
            pass(2 * AWAY_WORTH_TELLING_MS)
            comeBack(metering)

            assertEquals(AwayNumbers(minutes = 2, checksSent = 60, checksAnswered = 60, drops = 0), metering.meter.state.value)
        }

    private companion object {
        const val PC = "sat:pc"
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val FIRST_SESSION = 1
        const val REOPENED_SESSION = 2
        const val A_FEW_SECONDS = 5_000L
        const val TEN_MINUTES = 600_000L
    }
}
