// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ElapsedClock
import com.tinkernorth.dish.core.model.ZeroElapsedClock
import com.tinkernorth.dish.source.connection.SentInputReader
import com.tinkernorth.dish.source.connection.hasSentInputSince
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// How long background play carries on with no input going out before it stops by itself: long
// enough for a cutscene or a break, short enough that a pad left plugged in does not hold the
// phone awake all night.
internal const val IDLE_STOP_MINUTES = 15
internal const val IDLE_STOP_MS = IDLE_STOP_MINUTES * 60_000L
internal const val IDLE_LOOK_MS = 30_000L

// Sound or a picture from a PC is use too: a person listens without touching a pad.
//
// What was sent as of the last look, and when a count last rose.
internal data class IdleWatch(
    val counts: Map<String, Long>,
    val lastInputAtMs: Long,
)

internal fun idleWatchStartedAt(
    counts: Map<String, Long>,
    nowMs: Long,
): IdleWatch = IdleWatch(counts, lastInputAtMs = nowMs)

internal fun idleWatchAfter(
    watch: IdleWatch,
    counts: Map<String, Long>,
    nowMs: Long,
    isViewing: Boolean = false,
): IdleWatch {
    val isInUse = isViewing || hasSentInputSince(watch.counts, counts)
    val lastInputAtMs = if (isInUse) nowMs else watch.lastInputAtMs
    return IdleWatch(counts, lastInputAtMs)
}

internal fun hasIdledOut(
    watch: IdleWatch,
    nowMs: Long,
): Boolean = nowMs - watch.lastInputAtMs >= IDLE_STOP_MS

// Watches background play for input and stops it once none has gone out for the idle limit. A
// link that is down sends nothing either, so this is also what ends a wait for a host that never
// comes back. Runs only while streaming carries on off screen.
@Singleton
class IdleStopController
    @Inject
    constructor(
        private val streaming: StreamingRunPort,
        private val play: PlayComposer,
        private val sentInput: SentInputReader,
        private val scope: CoroutineScope,
        private val clock: ElapsedClock,
    ) {
        internal constructor(
            streaming: StreamingRunPort,
            play: PlayComposer,
            sentInput: SentInputReader,
            scope: CoroutineScope,
        ) : this(streaming, play, sentInput, scope, ZeroElapsedClock())

        private var job: Job? = null

        fun install() {
            if (job != null) return
            job = scope.launch { watch(clock::elapsedRealtimeMs) }
        }

        internal suspend fun watch(nowMs: () -> Long) {
            streaming.run
                .map { run -> run.isAway }
                .distinctUntilChanged()
                .collectLatest { isAway -> watchWhileAway(isAway, nowMs) }
        }

        private suspend fun watchWhileAway(
            isAway: Boolean,
            nowMs: () -> Long,
        ) {
            if (isAway) stopOnceIdle(nowMs)
        }

        private suspend fun stopOnceIdle(nowMs: () -> Long) {
            val started = idleWatchStartedAt(sentNow(), nowMs())
            looks().scan(started) { watch, _ -> idleWatchAfter(watch, sentNow(), nowMs(), play.state.value.isViewing) }.first {
                hasIdledOut(it, nowMs())
            }
            streaming.stopForIdle()
        }

        private fun sentNow(): Map<String, Long> = sentInput.countsFor(play.state.value.playing)

        private fun looks(): Flow<Unit> =
            flow {
                while (true) {
                    delay(IDLE_LOOK_MS)
                    emit(Unit)
                }
            }
    }
