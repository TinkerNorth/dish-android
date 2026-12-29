// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.Leave
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayComposerHarness
import com.tinkernorth.dish.composer.StreamingRun
import com.tinkernorth.dish.composer.satelliteLink
import com.tinkernorth.dish.composer.serviceUp
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingLifecycleTest {
    private class Follower : DefaultLifecycleObserver {
        val seen = mutableListOf<String>()

        override fun onStart(owner: LifecycleOwner) {
            seen += STARTED
        }

        override fun onStop(owner: LifecycleOwner) {
            seen += STOPPED
        }
    }

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val play =
        PlayComposerHarness(
            scope.backgroundScope,
            bindings = mapOf(DIRECT_SLOT to PC),
            connections = listOf(satelliteLink(PC, LinkState.Connected)),
            padIds = setOf(DIRECT_PAD),
        )
    private val service = serviceUp()
    private val streaming =
        StreamingLifecycle(
            play.composer,
            service,
            scope.backgroundScope,
            dispatcher,
            LifecycleRegistryFactory(LifecycleRegistry::createUnsafe),
        )
    private val follower = Follower()

    private fun installed(): StreamingLifecycle {
        streaming.install()
        streaming.lifecycle.addObserver(follower)
        settle()
        return streaming
    }

    private fun settle() = scope.testScheduler.runCurrent()

    private fun playingAwayInTheBackground() {
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        settle()
        play.leaveTheScreen()
        settle()
    }

    @Test
    fun `installed with no screen it is created and nothing has started`() {
        installed()

        assertEquals(Lifecycle.State.CREATED, streaming.lifecycle.currentState)
        assertEquals(emptyList<String>(), follower.seen)
    }

    @Test
    fun `a screen coming up starts what follows it`() {
        installed()

        play.comeOnScreen()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
        assertEquals(StreamingRun(running = true, presence = DishPresence.ON_SCREEN), streaming.run.value)
    }

    @Test
    fun `leaving stops what follows it when leaving pauses the controllers`() {
        installed()
        play.choose(LeaveBehavior.PAUSE)
        play.comeOnScreen()
        settle()

        play.leaveTheScreen()
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
    }

    @Test
    fun `with Pause chosen a Background tap keeps a Direct pad playing past leaving`() {
        installed()
        play.choose(LeaveBehavior.PAUSE)
        play.comeOnScreen()
        settle()

        play.tapBackground()
        play.leaveTheScreen()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
        assertEquals(StreamingRun(running = true, presence = DishPresence.OFF_SCREEN), streaming.run.value)
    }

    @Test
    fun `after a Background tap's departure, the next leaving does what was chosen again`() {
        installed()
        play.choose(LeaveBehavior.PAUSE)
        play.comeOnScreen()
        settle()
        play.tapBackground()
        play.leaveTheScreen()
        settle()

        play.comeOnScreen()
        settle()
        play.leaveTheScreen()
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
    }

    @Test
    fun `leaving with background play chosen and a Direct pad playing stops nothing`() {
        installed()

        playingAwayInTheBackground()

        assertEquals(listOf(STARTED), follower.seen)
        assertEquals(StreamingRun(running = true, presence = DishPresence.OFF_SCREEN), streaming.run.value)
    }

    @Test
    fun `the foreground service going away while away stops what follows it, as a tap on Stop does`() {
        installed()
        playingAwayInTheBackground()

        service.markGone()
        settle()

        assertEquals(Lifecycle.State.CREATED, streaming.lifecycle.currentState)
        assertEquals(listOf(STARTED, STOPPED), follower.seen)
        assertFalse(streaming.run.value.running)
    }

    @Test
    fun `leaving with the foreground service not up pauses, since nothing would keep Android from stopping Dish`() {
        installed()
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        settle()
        service.markGone()
        settle()

        play.leaveTheScreen()
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
        assertFalse(streaming.run.value.running)
    }

    @Test
    fun `leaving while the service is still on its way up carries on, since a start asked for on screen completes`() {
        installed()
        service.markGone()
        service.markStarting()
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        settle()

        play.leaveTheScreen()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
        assertTrue(streaming.run.value.running)
    }

    @Test
    fun `a start that was asked for and then refused ends background play`() {
        installed()
        service.markGone()
        service.markStarting()
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        settle()
        play.leaveTheScreen()
        settle()

        service.markGone()
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
        assertFalse(streaming.run.value.running)
    }

    @Test
    fun `on screen the service coming and going changes nothing`() {
        installed()
        play.comeOnScreen()
        settle()

        service.markGone()
        settle()
        service.markLive()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
        assertEquals(Lifecycle.State.STARTED, streaming.lifecycle.currentState)
    }

    @Test
    fun `unplugging the last Direct pad while away stops what follows it`() {
        installed()
        playingAwayInTheBackground()

        play.plugIn(emptySet())
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
    }

    @Test
    fun `an idle stop while away stops what follows it until the screen is back`() {
        installed()
        playingAwayInTheBackground()

        streaming.stopForIdle()
        settle()
        assertEquals(listOf(STARTED, STOPPED), follower.seen)
        assertEquals(true, streaming.run.value.idle)

        play.comeOnScreen()
        settle()
        assertEquals(listOf(STARTED, STOPPED, STARTED), follower.seen)
    }

    @Test
    fun `leaving the screen is announced once, with whether streaming carries on`() =
        runTest(dispatcher) {
            installed()
            val leaves = mutableListOf<Leave>()
            backgroundScope.launch(dispatcher) { streaming.leaves.collect { leaves += it } }
            settle()

            playingAwayInTheBackground()
            play.plugIn(emptySet())
            settle()

            assertEquals(1, leaves.size)
            assertEquals(DishPresence.ON_SCREEN, leaves.single().before.presence)
            assertEquals(true, leaves.single().keepsStreaming)
        }

    @Test
    fun `installing twice follows the play state once`() {
        installed()
        streaming.install()

        play.comeOnScreen()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
    }

    private class RunSnapshotOnStop(
        private val run: () -> StreamingRun,
    ) : DefaultLifecycleObserver {
        var runningDuringOnStop: Boolean? = null

        override fun onStop(owner: LifecycleOwner) {
            runningDuringOnStop = run().running
        }
    }

    @Test
    fun `stopping notifies lifecycle observers before exposing running as false`() {
        installed()
        playingAwayInTheBackground()
        val probe = RunSnapshotOnStop(streaming.run::value)
        streaming.lifecycle.addObserver(probe)

        streaming.stopByThePerson()

        assertEquals(true, probe.runningDuringOnStop)
        assertFalse(streaming.run.value.running)
    }

    private companion object {
        const val PC = "sat:pc"
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val STARTED = "started"
        const val STOPPED = "stopped"
    }
}
