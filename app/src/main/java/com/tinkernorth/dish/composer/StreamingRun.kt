// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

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

/**
 * Pure Layer-2 contract exposed by `runtime.StreamingLifecycle` so pure `composer/` observers
 * ([AwayMeter], [IdleStopController]) never depend upward on `runtime/` or `androidx.lifecycle`.
 */
interface StreamingRunPort {
    val run: StateFlow<StreamingRun>
    val leaves: SharedFlow<Leave>

    fun stopForIdle()
}
