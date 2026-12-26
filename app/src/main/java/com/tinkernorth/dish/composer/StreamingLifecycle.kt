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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// Whether streaming runs, and where Dish was when that was decided: leaving and being away are
// judged differently, so the last place seen is part of the state. [idle] says background play
// stopped itself for want of input, which holds until Dish is next visible.
data class StreamingRun(
    val running: Boolean,
    val presence: DishPresence,
    val idle: Boolean = false,
) {
    // Streaming with no screen of Dish to be seen: background play.
    val isAway: Boolean get() = running && presence == DishPresence.OFF_SCREEN

    companion object {
        val Stopped = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN)
    }
}

internal fun streamingRunAfter(
    before: StreamingRun,
    play: PlayState,
    serviceKeepsDishAlive: Boolean,
): StreamingRun {
    val isStillAway = play.presence == DishPresence.OFF_SCREEN
    return StreamingRun(
        running = runsWhere(before, play, serviceKeepsDishAlive),
        presence = play.presence,
        idle = before.idle && isStillAway,
    )
}

private fun runsWhere(
    before: StreamingRun,
    play: PlayState,
    serviceKeepsDishAlive: Boolean,
): Boolean =
    when (play.presence) {
        DishPresence.ON_SCREEN, DishPresence.TILE -> true
        DishPresence.OFF_SCREEN -> keepsRunningOffScreen(before, play, serviceKeepsDishAlive)
    }

// Streaming never starts off screen: Android refuses a foreground service started from there, so
// it can only carry on, and only for as long as that service is up or on its way, since without
// it Android may stop Dish at any moment and nothing would say so. A PC's sound taken alone plays
// on off screen whatever Settings -> Leaving Dish says (which governs controllers only). For
// controllers it carries on past the moment of leaving when Background is chosen, and from then
// on also for a pad whose link dropped and may come back.
private fun keepsRunningOffScreen(
    before: StreamingRun,
    play: PlayState,
    serviceKeepsDishAlive: Boolean,
): Boolean {
    if (!serviceKeepsDishAlive) return false
    if (play.viewing == ViewingHere.SOUND) return true
    if (!before.running || play.leaveBehavior != LeaveBehavior.BACKGROUND) return false
    val hasJustLeft = before.presence != DishPresence.OFF_SCREEN
    val isPlaying = play.playing.isNotEmpty()
    val isWaitingForALink = play.waitingForTheLink.isNotEmpty()
    return if (hasJustLeft) isPlaying else isPlaying || isWaitingForALink
}

internal fun streamingRunStoppedForIdle(before: StreamingRun): StreamingRun =
    if (before.presence == DishPresence.OFF_SCREEN) before.copy(running = false, idle = true) else before

internal fun streamingRunStoppedByThePerson(before: StreamingRun): StreamingRun =
    if (before.presence == DishPresence.OFF_SCREEN) before.copy(running = false) else before

// Dish going from somewhere a person can see it to nowhere: what was playing just before, what
// still can, and whether streaming carries on.
data class Leave(
    val before: PlayState,
    val after: PlayState,
    val keepsStreaming: Boolean,
)

internal fun leaveBetween(
    before: PlayState,
    after: PlayState,
    keepsStreaming: Boolean,
): Leave? {
    val wasVisible = before.presence != DishPresence.OFF_SCREEN
    val isAway = after.presence == DishPresence.OFF_SCREEN
    return if (wasVisible && isAway) Leave(before, after, keepsStreaming) else null
}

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
        private val serviceLiveness: StreamingServiceLiveness,
        private val scope: CoroutineScope,
        @param:MainDispatcher private val main: CoroutineDispatcher,
        registries: LifecycleRegistryFactory,
    ) : LifecycleOwner {
        private val registry = registries.create(this)
        private val _run = MutableStateFlow(StreamingRun.Stopped)
        private val _leaves = MutableSharedFlow<Leave>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private var lastPlay = PlayState.Idle
        private var job: Job? = null

        override val lifecycle: Lifecycle get() = registry

        val run: StateFlow<StreamingRun> = _run.asStateFlow()

        // One per time Dish leaves the screen, sent after the lifecycle has settled for it.
        val leaves: SharedFlow<Leave> = _leaves.asSharedFlow()

        // Main thread, once, before any observer is added.
        fun install() {
            if (job != null) return
            registry.currentState = Lifecycle.State.CREATED
            job = scope.launch(main) { combine(play.state, serviceLiveness.state, ::Pair).collect(::follow) }
        }

        // Ends background play, for want of input, until Dish is next on screen.
        fun stopForIdle() {
            scope.launch(main) { settle(streamingRunStoppedForIdle(_run.value)) }
        }

        // Stop, on the main thread: settled before it returns, so what follows streaming lets go
        // of the pads and the locks before any link is closed.
        fun stopByThePerson() = settle(streamingRunStoppedByThePerson(_run.value))

        private suspend fun follow(seen: Pair<PlayState, ServiceLife>) {
            val (state, service) = seen
            val before = lastPlay
            lastPlay = state
            val next = streamingRunAfter(_run.value, state, serviceKeepsDishAlive = service.keepsDishAlive)
            settle(next)
            leaveBetween(before, state, next.running)?.let { _leaves.emit(it) }
        }

        private fun settle(next: StreamingRun) {
            if (next.running) {
                _run.value = next
                registry.currentState = Lifecycle.State.STARTED
            } else {
                // Stop observers (including clearing native physical slots) before exposing
                // running == false to cross-thread collectors of [run].
                registry.currentState = Lifecycle.State.CREATED
                _run.value = next
            }
        }
    }
