// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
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
    private val streaming =
        StreamingLifecycle(play.composer, scope.backgroundScope, dispatcher, LifecycleRegistryFactory(LifecycleRegistry::createUnsafe))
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
    fun `unplugging the last Direct pad while away stops what follows it`() {
        installed()
        playingAwayInTheBackground()

        play.plugIn(emptySet())
        settle()

        assertEquals(listOf(STARTED, STOPPED), follower.seen)
    }

    @Test
    fun `a pause while away stops what follows it until the screen is back`() {
        installed()
        playingAwayInTheBackground()

        streaming.pauseOffScreen()
        settle()
        assertEquals(listOf(STARTED, STOPPED), follower.seen)

        play.comeOnScreen()
        settle()
        assertEquals(listOf(STARTED, STOPPED, STARTED), follower.seen)
    }

    @Test
    fun `installing twice follows the play state once`() {
        installed()
        streaming.install()

        play.comeOnScreen()
        settle()

        assertEquals(listOf(STARTED), follower.seen)
    }

    private companion object {
        const val PC = "sat:pc"
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val STARTED = "started"
        const val STOPPED = "stopped"
    }
}
