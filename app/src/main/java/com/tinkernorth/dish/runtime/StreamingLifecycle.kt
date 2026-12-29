// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.Leave
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.composer.StreamingRun
import com.tinkernorth.dish.composer.StreamingRunPort
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.composer.leaveBetween
import com.tinkernorth.dish.composer.streamingRunAfter
import com.tinkernorth.dish.composer.streamingRunStoppedByThePerson
import com.tinkernorth.dish.composer.streamingRunStoppedForIdle
import com.tinkernorth.dish.di.MainDispatcher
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
    ) : LifecycleOwner,
        StreamingRunPort {
        private val registry = registries.create(this)
        private val _run = MutableStateFlow(StreamingRun.Stopped)
        private val _leaves = MutableSharedFlow<Leave>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private var lastPlay = PlayState.Idle
        private var job: Job? = null

        override val lifecycle: Lifecycle get() = registry

        override val run: StateFlow<StreamingRun> = _run.asStateFlow()

        // One per time Dish leaves the screen, sent after the lifecycle has settled for it.
        override val leaves: SharedFlow<Leave> = _leaves.asSharedFlow()

        // Main thread, once, before any observer is added.
        fun install() {
            if (job != null) return
            registry.currentState = Lifecycle.State.CREATED
            job = scope.launch(main) { combine(play.state, serviceLiveness.state, ::Pair).collect(::follow) }
        }

        // Ends background play, for want of input, until Dish is next on screen.
        override fun stopForIdle() {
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
