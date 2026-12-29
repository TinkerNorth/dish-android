// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.runtime.LifecycleRegistryFactory
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.source.connection.SentInputReader
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

// Background play watched on virtual time: the test's clock is the scheduler's, so a look that
// lands after the idle limit sees exactly that much time gone.
@OptIn(ExperimentalCoroutinesApi::class)
class IdleStopControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val sent = mockk<SentInputReader>()
    private var sentCount = 0L

    private fun TestScope.playingAway(): StreamingLifecycle {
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
        every { sent.countsFor(any()) } answers { mapOf(DIRECT_SLOT to sentCount) }
        val idleStop = IdleStopController(streaming, play.composer, sent, backgroundScope)
        streaming.install()
        backgroundScope.launch(dispatcher) { idleStop.watch { testScheduler.currentTime } }
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        testScheduler.runCurrent()
        play.leaveTheScreen()
        testScheduler.runCurrent()
        return streaming
    }

    @Test
    fun `background play with no input stops itself at the idle limit and says why`() =
        runTest(dispatcher) {
            val streaming = playingAway()

            testScheduler.advanceTimeBy(IDLE_STOP_MS - IDLE_LOOK_MS)
            testScheduler.runCurrent()
            assertEquals(true, streaming.run.value.running)

            testScheduler.advanceTimeBy(IDLE_LOOK_MS)
            testScheduler.runCurrent()
            assertEquals(false, streaming.run.value.running)
            assertEquals(true, streaming.run.value.idle)
        }

    @Test
    fun `input that keeps going out keeps background play going past the limit`() =
        runTest(dispatcher) {
            val streaming = playingAway()

            repeat(LOOKS_PAST_THE_LIMIT) {
                sentCount += 1
                testScheduler.advanceTimeBy(IDLE_LOOK_MS)
                testScheduler.runCurrent()
            }

            assertEquals(true, streaming.run.value.running)
        }

    @Test
    fun `the limit counts from the last input, not from when Dish was left`() =
        runTest(dispatcher) {
            val streaming = playingAway()
            testScheduler.advanceTimeBy(IDLE_STOP_MS - IDLE_LOOK_MS)
            testScheduler.runCurrent()
            sentCount += 1

            testScheduler.advanceTimeBy(IDLE_STOP_MS - IDLE_LOOK_MS)
            testScheduler.runCurrent()
            assertEquals(true, streaming.run.value.running)

            testScheduler.advanceTimeBy(IDLE_LOOK_MS * 2)
            testScheduler.runCurrent()
            assertEquals(false, streaming.run.value.running)
        }

    private companion object {
        const val PC = "sat:pc"
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val LOOKS_PAST_THE_LIMIT = 40
    }
}
