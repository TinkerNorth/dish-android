// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// Whether streaming runs, and where Dish was when that was decided: leaving and being away are
// judged differently, so the last place seen is part of the state.
data class StreamingRun(
    val running: Boolean,
    val presence: DishPresence,
) {
    companion object {
        val Stopped = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN)
    }
}

internal fun streamingRunAfter(
    before: StreamingRun,
    play: PlayState,
): StreamingRun = StreamingRun(running = runsWhere(before, play), presence = play.presence)

private fun runsWhere(
    before: StreamingRun,
    play: PlayState,
): Boolean =
    when (play.presence) {
        DishPresence.ON_SCREEN, DishPresence.TILE -> true
        DishPresence.OFF_SCREEN -> keepsRunningOffScreen(before, play)
    }

// Streaming never starts off screen: Android refuses a foreground service started from there, so
// it can only carry on. It carries on past the moment of leaving for a pad that is playing, and
// from then on also for one whose link dropped and may come back.
private fun keepsRunningOffScreen(
    before: StreamingRun,
    play: PlayState,
): Boolean {
    val mayPlayOffScreen = before.running && play.leaveBehavior == LeaveBehavior.BACKGROUND
    if (!mayPlayOffScreen) return false
    val hasJustLeft = before.presence != DishPresence.OFF_SCREEN
    val isPlaying = play.playing.isNotEmpty()
    val isWaitingForALink = play.waitingForTheLink.isNotEmpty()
    return if (hasJustLeft) isPlaying else isPlaying || isWaitingForALink
}

internal fun streamingRunPausedOffScreen(before: StreamingRun): StreamingRun =
    if (before.presence == DishPresence.OFF_SCREEN) before.copy(running = false) else before

// A LifecycleRegistry checks that it is on the main thread, which a JVM test has not got: a test
// hands in one that does not look.
fun interface LifecycleRegistryFactory {
    fun create(owner: LifecycleOwner): LifecycleRegistry
}

// The lifecycle streaming follows: STARTED while streaming runs, which is whenever a screen of
// Dish is visible and, off screen, for as long as background play carries on. Everything that
// must outlive the screens for a Direct pad observes this, not the process lifecycle.
@Singleton
class StreamingLifecycle
    @Inject
    constructor(
        private val play: PlayComposer,
        private val scope: CoroutineScope,
        @param:MainDispatcher private val main: CoroutineDispatcher,
        registries: LifecycleRegistryFactory,
    ) : LifecycleOwner {
        private val registry = registries.create(this)
        private val _run = MutableStateFlow(StreamingRun.Stopped)
        private var job: Job? = null

        override val lifecycle: Lifecycle get() = registry

        val run: StateFlow<StreamingRun> = _run.asStateFlow()

        // Main thread, once, before any observer is added.
        fun install() {
            if (job != null) return
            registry.currentState = Lifecycle.State.CREATED
            job = scope.launch(main) { play.state.collect(::follow) }
        }

        // Ends background play until Dish is next on screen.
        fun pauseOffScreen() {
            scope.launch(main) { settle(streamingRunPausedOffScreen(_run.value)) }
        }

        private fun follow(state: PlayState) = settle(streamingRunAfter(_run.value, state))

        private fun settle(next: StreamingRun) {
            _run.value = next
            registry.currentState = if (next.running) Lifecycle.State.STARTED else Lifecycle.State.CREATED
        }
    }
