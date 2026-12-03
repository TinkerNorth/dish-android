// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.TileSupport

// One emission of everything the streaming service reads: the notification's facts and the
// foreground declaration's.
internal data class StreamingSnapshot(
    val streamingSlots: Int,
    val connections: List<ConnectionSummary>,
    val directClaims: Int,
    val micArmed: Boolean,
    val micState: MicIndicatorState,
    val away: AwayPlay = AwayPlay.NONE,
    val waitingHost: String? = null,
    val waitingSlots: Int = 0,
)

// What background play is doing while Dish is off screen: nothing of its own (Dish is visible, or
// leaving paused the controllers), streaming, waiting for a host whose link dropped, or stopped
// for want of input.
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
        else -> AwayPlay.RECONNECTING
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

// A held Direct claim keeps the service alive on its own for the pad's eventual restore, and a pad
// waiting for its link keeps it for the link's return: a link re-keys the moment a controller is
// first bound, and a service that stopped for that instant is not started again while the work
// it saw vanish is still held. The microphone type only ever moves through another startForeground.
internal fun refreshActionFor(
    snapshot: StreamingSnapshot,
    micTypeHeld: Boolean,
): RefreshAction {
    val hasPadsAtWork = snapshot.streamingSlots > 0 || snapshot.waitingSlots > 0
    val hasWork = hasPadsAtWork || snapshot.directClaims > 0 || snapshot.away.carriesOn
    if (!hasWork) return RefreshAction.STOP
    val micTypeMoved = snapshot.micArmed != micTypeHeld
    return if (micTypeMoved) RefreshAction.REDECLARE else RefreshAction.NOTIFY
}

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

internal data class SessionsToStop(
    val satelliteIds: List<String>,
    val bluetoothIds: List<String>,
)

// A link that is up, faltering, or on its way back: left alone it would stream again after Stop.
private val LINKS_STOP_CLOSES = setOf(LinkState.Connected, LinkState.Unstable, LinkState.Connecting)

internal fun sessionsToStop(summaries: List<ConnectionSummary>): SessionsToStop {
    val toClose = summaries.filter { it.live in LINKS_STOP_CLOSES }
    val satelliteIds = toClose.filter { it.kind == ConnectionKind.SATELLITE }.map { it.id }
    val bluetoothIds = toClose.filter { it.kind == ConnectionKind.BLUETOOTH }.map { it.id }
    return SessionsToStop(satelliteIds, bluetoothIds)
}
