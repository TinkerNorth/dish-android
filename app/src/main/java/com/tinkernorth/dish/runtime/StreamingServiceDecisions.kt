// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.SoundAloneState
import com.tinkernorth.dish.composer.StreamingRun
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.TileSupport

// One emission of everything the streaming service reads: controller work (connectedDevice /
// microphone) and sound taken alone (mediaPlayback) stay cleanly separated so the controllers'
// notification never changes because of sound (D-91).
internal data class StreamingSnapshot(
    val streamingSlots: Int,
    val connections: List<ConnectionSummary>,
    val directClaims: Int,
    val micArmed: Boolean,
    val micState: MicIndicatorState,
    val away: AwayPlay = AwayPlay.NONE,
    val waitingHost: String? = null,
    val waitingSlots: Int = 0,
    val soundAlone: SoundAloneState = SoundAloneState.Hidden,
) {
    val hasControllerWork: Boolean
        get() = streamingSlots > 0 || waitingSlots > 0 || directClaims > 0 || away.carriesOn

    val hasSoundForeground: Boolean
        get() = soundAlone is SoundAloneState.Playing
}

// What background play is doing while Dish is off screen: nothing of its own (Dish is visible, or
// leaving paused the controllers), streaming, waiting for a host whose link dropped, or stopped
// for want of input. Sound taken alone has its own notification and never drives this.
internal enum class AwayPlay {
    NONE,
    STREAMING,
    RECONNECTING,
    IDLE_STOPPED,
    ;

    // Background play is under way: streaming, or waiting for a link that may return.
    val carriesOn: Boolean get() = this == STREAMING || this == RECONNECTING
}

internal fun awayPlayFor(
    run: StreamingRun,
    play: PlayState,
): AwayPlay {
    val isAway = run.presence == DishPresence.OFF_SCREEN
    return when {
        !isAway -> AwayPlay.NONE
        run.idle -> AwayPlay.IDLE_STOPPED
        !run.running -> AwayPlay.NONE
        play.playing.isNotEmpty() -> AwayPlay.STREAMING
        play.waitingForTheLink.isNotEmpty() -> AwayPlay.RECONNECTING
        else -> AwayPlay.NONE
    }
}

// Nothing streams once streaming has stopped, whatever the play state still lists.
internal fun streamingSlotsFor(
    run: StreamingRun,
    play: PlayState,
): Int = if (run.running) play.playing.size else 0

// The pads of a running stream whose link is down: bound, able to report where Dish is, and
// waiting for their host.
internal fun waitingSlotsFor(
    run: StreamingRun,
    play: PlayState,
): Int = if (run.running) play.waitingForTheLink.size else 0

internal enum class RefreshAction { STOP, REDECLARE, NOTIFY }

internal fun desiredForegroundModeFor(snapshot: StreamingSnapshot): ForegroundMode =
    ForegroundMode(
        controllers = snapshot.hasControllerWork,
        micArmed = snapshot.hasControllerWork && snapshot.micArmed,
        sound = snapshot.hasSoundForeground,
    )

// A held Direct claim keeps the service alive on its own for the pad's eventual restore, a pad
// waiting for its link keeps it for the link's return, and a PC's sound taken alone holds
// mediaPlayback. Any change in active foreground duties (controllers, microphone, or sound) moves
// through another startForeground call.
internal fun refreshActionFor(
    snapshot: StreamingSnapshot,
    declared: ForegroundMode,
): RefreshAction {
    val desired = desiredForegroundModeFor(snapshot)
    if (!desired.hasAny) return RefreshAction.STOP
    return if (desired != declared) RefreshAction.REDECLARE else RefreshAction.NOTIFY
}

internal fun refreshActionFor(
    snapshot: StreamingSnapshot,
    micTypeHeld: Boolean,
): RefreshAction =
    refreshActionFor(
        snapshot = snapshot,
        declared =
            ForegroundMode(
                controllers = snapshot.hasControllerWork,
                micArmed = micTypeHeld,
                sound = snapshot.hasSoundForeground,
            ),
    )

internal fun primaryLabelFor(connections: List<ConnectionSummary>): String? =
    connections.firstOrNull { it.live == LinkState.Connected }?.label

// With nothing streaming and nothing waiting the service is alive only for held Direct claims, so
// a zero count reads as the paused body rather than "0 streaming". A pad waiting for its link
// reads as reconnecting, and off screen the body says what background play is doing instead.
internal enum class StreamingBodyKind { STREAMING, BACKGROUND, RECONNECTING, IDLE_STOPPED, USB_HOLD }

internal fun streamingBodyKind(
    streamingSlots: Int,
    waitingSlots: Int,
    away: AwayPlay = AwayPlay.NONE,
): StreamingBodyKind =
    when (away) {
        AwayPlay.STREAMING -> StreamingBodyKind.BACKGROUND
        AwayPlay.RECONNECTING -> StreamingBodyKind.RECONNECTING
        AwayPlay.IDLE_STOPPED -> StreamingBodyKind.IDLE_STOPPED
        AwayPlay.NONE -> visibleBodyKind(streamingSlots, waitingSlots)
    }

private fun visibleBodyKind(
    streamingSlots: Int,
    waitingSlots: Int,
): StreamingBodyKind =
    when {
        streamingSlots > 0 -> StreamingBodyKind.STREAMING
        waitingSlots > 0 -> StreamingBodyKind.RECONNECTING
        else -> StreamingBodyKind.USB_HOLD
    }

// The notification offers the tile while background play carries on, on a phone that floats one:
// a tap brings Dish back as the tile, where Android treats it as the app in front again.
internal fun offersTheTileFromTheNotification(
    away: AwayPlay,
    tile: TileSupport,
): Boolean = away.carriesOn && tile.canFloat
