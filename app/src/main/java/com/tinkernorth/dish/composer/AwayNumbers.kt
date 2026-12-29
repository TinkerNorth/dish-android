// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.ElapsedClock
import com.tinkernorth.dish.core.model.ZeroElapsedClock
import com.tinkernorth.dish.source.connection.HeartbeatCount
import com.tinkernorth.dish.source.connection.HeartbeatReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// A trip away shorter than this is an app switch, not a session worth a line when Dish is back.
internal const val AWAY_WORTH_TELLING_MS = 60_000L
internal const val AWAY_LOOK_MS = 30_000L
private const val MS_PER_MINUTE = 60_000L

// One look at background play: whether it is under way, whether a pad is waiting for its link,
// what the links' heartbeats have counted, and when.
internal data class AwayMoment(
    val isAway: Boolean,
    val isLinkDown: Boolean,
    val heartbeats: Map<String, HeartbeatCount>,
    val atMs: Long,
)

// What one trip away has added up to so far.
internal data class AwayTally(
    val startedAtMs: Long,
    val heartbeats: Map<String, HeartbeatCount>,
    val sent: Long,
    val answered: Long,
    val drops: Int,
    val isLinkDown: Boolean,
)

// What Dish counted while it streamed off screen, for a person to read when they are back. A
// check is one heartbeat to the PC; nothing here is an estimate.
data class AwayNumbers(
    val minutes: Int,
    val checksSent: Long,
    val checksAnswered: Long,
    val drops: Int,
)

// The trip under way, if any, and the numbers of one that has just ended.
internal data class AwayWatch(
    val tally: AwayTally? = null,
    val ended: AwayNumbers? = null,
)

private val NOTHING_COUNTED = HeartbeatCount(session = 0, sent = 0, answered = 0)

// What a link's heartbeat has counted since the look before. A link seen for the first time is no
// evidence of when it counted what it holds; a session that reopened started again from nothing,
// so all it holds was counted since.
private fun risenSince(
    before: HeartbeatCount?,
    now: HeartbeatCount,
): HeartbeatCount {
    if (before == null) return NOTHING_COUNTED
    if (before.session != now.session) return now
    return HeartbeatCount(now.session, now.sent - before.sent, now.answered - before.answered)
}

private fun awayTallyStartedAt(moment: AwayMoment): AwayTally =
    AwayTally(
        startedAtMs = moment.atMs,
        heartbeats = moment.heartbeats,
        sent = 0,
        answered = 0,
        drops = 0,
        isLinkDown = moment.isLinkDown,
    )

private fun awayTallyAfter(
    tally: AwayTally,
    moment: AwayMoment,
): AwayTally {
    val risen = moment.heartbeats.map { (link, now) -> risenSince(tally.heartbeats[link], now) }
    val hasJustDropped = moment.isLinkDown && !tally.isLinkDown
    return tally.copy(
        heartbeats = tally.heartbeats + moment.heartbeats,
        sent = tally.sent + risen.sumOf(HeartbeatCount::sent),
        answered = tally.answered + risen.sumOf(HeartbeatCount::answered),
        drops = if (hasJustDropped) tally.drops + 1 else tally.drops,
        isLinkDown = moment.isLinkDown,
    )
}

// The answer to a check sent just before leaving arrives after it, so the answers counted can
// run one ahead of the checks: never more answers told than checks.
private fun awayNumbersFor(
    tally: AwayTally,
    endedAtMs: Long,
): AwayNumbers? {
    val awayMs = endedAtMs - tally.startedAtMs
    if (awayMs < AWAY_WORTH_TELLING_MS) return null
    return AwayNumbers(
        minutes = (awayMs / MS_PER_MINUTE).toInt(),
        checksSent = tally.sent,
        checksAnswered = minOf(tally.answered, tally.sent),
        drops = tally.drops,
    )
}

internal fun awayWatchAfter(
    watch: AwayWatch,
    moment: AwayMoment,
): AwayWatch {
    val open = watch.tally
    return when {
        moment.isAway && open == null -> AwayWatch(tally = awayTallyStartedAt(moment))
        moment.isAway && open != null -> AwayWatch(tally = awayTallyAfter(open, moment))
        open != null -> AwayWatch(ended = awayNumbersFor(awayTallyAfter(open, moment), moment.atMs))
        else -> AwayWatch()
    }
}

// Whether background play is under way and whether a pad of it waits for its link: a change in
// either is a moment to count at.
private data class AwayScene(
    val isAway: Boolean,
    val isLinkDown: Boolean,
)

/**
 * Counts what happened while Dish streamed off screen, and holds it for the main screen to tell
 * once: how long it lasted, how many of its checks the PC answered, how often the link dropped.
 * What the background costs differs by phone and cannot be known ahead of time, so it is counted
 * where it happens. It reads tallies the links already keep, at each change and every
 * [AWAY_LOOK_MS] while away, and nothing while Dish is on screen.
 */
@Singleton
class AwayMeter
    @Inject
    constructor(
        private val streaming: StreamingRunPort,
        private val play: PlayComposer,
        private val heartbeats: HeartbeatReader,
        private val scope: CoroutineScope,
        private val clock: ElapsedClock,
    ) : AbstractStateSource<AwayNumbers?>(null) {
        internal constructor(
            streaming: StreamingRunPort,
            play: PlayComposer,
            heartbeats: HeartbeatReader,
            scope: CoroutineScope,
        ) : this(streaming, play, heartbeats, scope, ZeroElapsedClock())

        private var job: Job? = null

        fun install() {
            if (job != null) return
            job = scope.launch { measure(clock::elapsedRealtimeMs) }
        }

        fun acknowledge() = setState(null)

        @OptIn(ExperimentalCoroutinesApi::class)
        internal suspend fun measure(nowMs: () -> Long) {
            scenes()
                .flatMapLatest { scene -> momentsOf(scene, nowMs) }
                .scan(AwayWatch(), ::awayWatchAfter)
                .mapNotNull { watch -> watch.ended }
                .collect { numbers -> setState(numbers) }
        }

        private fun scenes(): Flow<AwayScene> = combine(streaming.run, play.state, ::sceneOf).distinctUntilChanged()

        private fun sceneOf(
            run: StreamingRun,
            state: PlayState,
        ): AwayScene = AwayScene(isAway = run.isAway, isLinkDown = state.waitingForTheLink.isNotEmpty())

        private fun momentsOf(
            scene: AwayScene,
            nowMs: () -> Long,
        ): Flow<AwayMoment> =
            flow {
                emit(momentOf(scene, nowMs()))
                while (scene.isAway) {
                    delay(AWAY_LOOK_MS)
                    emit(momentOf(scene, nowMs()))
                }
            }

        private fun momentOf(
            scene: AwayScene,
            atMs: Long,
        ): AwayMoment = AwayMoment(scene.isAway, scene.isLinkDown, heartbeats.countsFor(slotsThatStream()), atMs)

        private fun slotsThatStream(): Set<String> {
            val state = play.state.value
            return state.playing + state.waitingForTheLink
        }
    }
