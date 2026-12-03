// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.TileSupport

// One of the buttons the streaming notification carries.
internal enum class NoticeAction { MUTE_MIC, UNMUTE_MIC, FLOAT, STOP }

// What a live notification's chip in the status bar shows beside Dish's icon: nothing, the time
// since Dish left the screen, or that it is waiting for its host.
internal enum class NoticeChip { NONE, TIME_AWAY, WAITING }

// Everything the streaming notification says and offers at one moment, decided here so that the
// service only has to draw it. [awaySinceMs] is when background play began, for a running timer.
// [isLive] asks Android 16 to show it as a live notification, with a chip in the status bar: only
// background play asks, since that is when a person is looking at something else.
internal data class StreamingNotice(
    val kind: StreamingBodyKind,
    val actions: List<NoticeAction>,
    val awaySinceMs: Long?,
    val isLive: Boolean,
    val chip: NoticeChip,
)

// The stop is always last, so it is always in the same place; Android shows three buttons, and
// no state has more.
internal fun streamingNoticeFor(
    snapshot: StreamingSnapshot,
    tile: TileSupport,
    awaySinceMs: Long?,
): StreamingNotice {
    val carriesOn = snapshot.away.carriesOn
    return StreamingNotice(
        kind = streamingBodyKind(snapshot.streamingSlots, snapshot.waitingSlots, snapshot.away),
        actions = micActionsFor(snapshot.micState) + tileActionsFor(snapshot.away, tile) + NoticeAction.STOP,
        awaySinceMs = awaySinceMs.takeIf { carriesOn },
        isLive = carriesOn,
        chip = chipFor(snapshot.away),
    )
}

private fun micActionsFor(mic: MicIndicatorState): List<NoticeAction> =
    when (mic) {
        MicIndicatorState.HIDDEN -> emptyList()
        MicIndicatorState.LIVE -> listOf(NoticeAction.MUTE_MIC)
        MicIndicatorState.MUTED -> listOf(NoticeAction.UNMUTE_MIC)
    }

private fun tileActionsFor(
    away: AwayPlay,
    tile: TileSupport,
): List<NoticeAction> = if (offersTheTileFromTheNotification(away, tile)) listOf(NoticeAction.FLOAT) else emptyList()

private fun chipFor(away: AwayPlay): NoticeChip =
    when (away) {
        AwayPlay.STREAMING -> NoticeChip.TIME_AWAY
        AwayPlay.RECONNECTING -> NoticeChip.WAITING
        AwayPlay.NONE, AwayPlay.IDLE_STOPPED -> NoticeChip.NONE
    }

// The title says what the body says: a notification headed "Streaming" over a body that says
// the controllers are paused tells a person two things at once.
@StringRes
internal fun streamingTitleRes(kind: StreamingBodyKind): Int =
    when (kind) {
        StreamingBodyKind.STREAMING, StreamingBodyKind.BACKGROUND -> R.string.streaming_notification_title
        StreamingBodyKind.RECONNECTING -> R.string.streaming_notification_title_reconnecting
        StreamingBodyKind.IDLE_STOPPED -> R.string.streaming_notification_title_stopped
        StreamingBodyKind.USB_HOLD -> R.string.streaming_notification_title_paused
    }

// When background play began: set as it starts, held while it carries on through a link that
// drops and returns, and forgotten once Dish is back or the play has ended.
internal fun awaySinceAfter(
    before: Long?,
    away: AwayPlay,
    nowMs: Long,
): Long? = if (away.carriesOn) before ?: nowMs else null

// A notification a person swiped away stays away while it would only say the same thing again,
// and comes back when it has something new to say. [dismissed] is what it said when it went.
internal fun postsAfterDismissal(
    dismissed: StreamingBodyKind?,
    now: StreamingBodyKind,
): Boolean = dismissed != now

// Background play that idled out with no claimed pad left to hold takes its service, and so its
// notification, with it: a line is left behind to say why input stopped. With a claimed pad the
// service stays and its own notification says so.
internal fun leavesAStoppedNotice(snapshot: StreamingSnapshot): Boolean =
    snapshot.away == AwayPlay.IDLE_STOPPED && snapshot.directClaims == 0

// The glyph each button wears where Android shows one. Stop is never an X: the tile's menu already
// has Android's own close beside it.
@DrawableRes
internal fun noticeActionGlyphFor(action: NoticeAction): Int =
    when (action) {
        NoticeAction.MUTE_MIC -> R.drawable.ic_mic_off
        NoticeAction.UNMUTE_MIC -> R.drawable.ic_mic
        NoticeAction.FLOAT -> R.drawable.ic_float_tile
        NoticeAction.STOP -> R.drawable.ic_stop
    }
