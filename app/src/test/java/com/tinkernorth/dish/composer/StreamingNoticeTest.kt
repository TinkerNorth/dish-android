// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.TileSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingNoticeTest {
    private val floats = TileSupport(canFloat = true, floatsOnLeave = true)
    private val cannotFloat = TileSupport(canFloat = false, floatsOnLeave = false)

    private fun snapshot(
        streamingSlots: Int = 1,
        waitingSlots: Int = 0,
        directClaims: Int = 0,
        mic: MicIndicatorState = MicIndicatorState.HIDDEN,
        away: AwayPlay = AwayPlay.NONE,
    ) = StreamingSnapshot(
        streamingSlots = streamingSlots,
        connections = emptyList(),
        directClaims = directClaims,
        micArmed = mic != MicIndicatorState.HIDDEN,
        micState = mic,
        away = away,
        waitingSlots = waitingSlots,
    )

    private fun notice(
        snapshot: StreamingSnapshot,
        tile: TileSupport = floats,
        awaySinceMs: Long? = null,
    ) = streamingNoticeFor(snapshot, tile, awaySinceMs)

    @Test
    fun `the title says what the body says, state by state`() {
        assertEquals(R.string.streaming_notification_title, streamingTitleRes(StreamingBodyKind.STREAMING))
        assertEquals(R.string.streaming_notification_title, streamingTitleRes(StreamingBodyKind.BACKGROUND))
        assertEquals(R.string.streaming_notification_title_reconnecting, streamingTitleRes(StreamingBodyKind.RECONNECTING))
        assertEquals(R.string.streaming_notification_title_stopped, streamingTitleRes(StreamingBodyKind.IDLE_STOPPED))
        assertEquals(R.string.streaming_notification_title_paused, streamingTitleRes(StreamingBodyKind.USB_HOLD))
    }

    @Test
    fun `on screen the notification offers a stop and nothing about a tile`() {
        assertEquals(listOf(NoticeAction.STOP), notice(snapshot()).actions)
    }

    @Test
    fun `a live microphone is offered a mute before the stop, and a muted one an unmute`() {
        assertEquals(listOf(NoticeAction.MUTE_MIC, NoticeAction.STOP), notice(snapshot(mic = MicIndicatorState.LIVE)).actions)
        assertEquals(listOf(NoticeAction.UNMUTE_MIC, NoticeAction.STOP), notice(snapshot(mic = MicIndicatorState.MUTED)).actions)
    }

    @Test
    fun `while background play carries on the tile is offered before the stop`() {
        assertEquals(listOf(NoticeAction.FLOAT, NoticeAction.STOP), notice(snapshot(away = AwayPlay.STREAMING)).actions)
        assertEquals(
            listOf(NoticeAction.FLOAT, NoticeAction.STOP),
            notice(snapshot(streamingSlots = 0, waitingSlots = 1, away = AwayPlay.RECONNECTING)).actions,
        )
    }

    @Test
    fun `a phone that cannot float is offered no tile`() {
        assertEquals(listOf(NoticeAction.STOP), notice(snapshot(away = AwayPlay.STREAMING), tile = cannotFloat).actions)
    }

    @Test
    fun `no state offers more buttons than Android shows`() {
        val busiest = snapshot(mic = MicIndicatorState.LIVE, away = AwayPlay.STREAMING)

        assertEquals(MOST_BUTTONS_ANDROID_SHOWS, notice(busiest).actions.size)
    }

    @Test
    fun `every state ends with the stop, so it is always in the same place`() {
        val states =
            listOf(
                snapshot(),
                snapshot(mic = MicIndicatorState.LIVE),
                snapshot(away = AwayPlay.STREAMING),
                snapshot(streamingSlots = 0, directClaims = 1),
                snapshot(streamingSlots = 0, directClaims = 1, away = AwayPlay.IDLE_STOPPED),
            )

        for (state in states) assertEquals(NoticeAction.STOP, notice(state).actions.last())
    }

    @Test
    fun `while background play carries on the notification counts the time since Dish left`() {
        assertEquals(LEFT_AT, notice(snapshot(away = AwayPlay.STREAMING), awaySinceMs = LEFT_AT).awaySinceMs)
        assertEquals(
            LEFT_AT,
            notice(snapshot(streamingSlots = 0, waitingSlots = 1, away = AwayPlay.RECONNECTING), awaySinceMs = LEFT_AT).awaySinceMs,
        )
    }

    @Test
    fun `with Dish visible, or with nothing carrying on, there is no time away to count`() {
        assertNull(notice(snapshot(), awaySinceMs = LEFT_AT).awaySinceMs)
        assertNull(notice(snapshot(streamingSlots = 0, directClaims = 1, away = AwayPlay.IDLE_STOPPED), awaySinceMs = LEFT_AT).awaySinceMs)
    }

    @Test
    fun `the time away starts when background play does and holds while it carries on`() {
        val started = awaySinceAfter(before = null, away = AwayPlay.STREAMING, nowMs = LEFT_AT)
        val later = awaySinceAfter(before = started, away = AwayPlay.RECONNECTING, nowMs = LEFT_AT + A_WHILE)
        val streamingAgain = awaySinceAfter(before = later, away = AwayPlay.STREAMING, nowMs = LEFT_AT + 2 * A_WHILE)

        assertEquals(LEFT_AT, started)
        assertEquals(LEFT_AT, later)
        assertEquals(LEFT_AT, streamingAgain)
    }

    @Test
    fun `the time away is forgotten once Dish is back or background play has ended`() {
        assertNull(awaySinceAfter(before = LEFT_AT, away = AwayPlay.NONE, nowMs = LEFT_AT + A_WHILE))
        assertNull(awaySinceAfter(before = LEFT_AT, away = AwayPlay.IDLE_STOPPED, nowMs = LEFT_AT + A_WHILE))
    }

    @Test
    fun `only background play that carries on asks to be a live notification`() {
        assertTrue(notice(snapshot(away = AwayPlay.STREAMING)).isLive)
        assertTrue(notice(snapshot(streamingSlots = 0, waitingSlots = 1, away = AwayPlay.RECONNECTING)).isLive)
        assertFalse(notice(snapshot()).isLive)
        assertFalse(notice(snapshot(streamingSlots = 0, directClaims = 1)).isLive)
        assertFalse(notice(snapshot(streamingSlots = 0, directClaims = 1, away = AwayPlay.IDLE_STOPPED)).isLive)
    }

    @Test
    fun `the chip shows the running time while it streams and says it is waiting while the link is down`() {
        assertEquals(NoticeChip.TIME_AWAY, notice(snapshot(away = AwayPlay.STREAMING)).chip)
        assertEquals(NoticeChip.WAITING, notice(snapshot(streamingSlots = 0, waitingSlots = 1, away = AwayPlay.RECONNECTING)).chip)
    }

    @Test
    fun `a notification that is not live has no chip to fill`() {
        assertEquals(NoticeChip.NONE, notice(snapshot()).chip)
    }

    @Test
    fun `a notification a person swiped away stays away while it would say the same thing`() {
        assertFalse(postsAfterDismissal(dismissed = StreamingBodyKind.BACKGROUND, now = StreamingBodyKind.BACKGROUND))
    }

    @Test
    fun `it comes back when it has something new to say`() {
        assertTrue(postsAfterDismissal(dismissed = StreamingBodyKind.BACKGROUND, now = StreamingBodyKind.RECONNECTING))
        assertTrue(postsAfterDismissal(dismissed = StreamingBodyKind.RECONNECTING, now = StreamingBodyKind.BACKGROUND))
        assertTrue(postsAfterDismissal(dismissed = StreamingBodyKind.BACKGROUND, now = StreamingBodyKind.IDLE_STOPPED))
    }

    @Test
    fun `a notification nobody swiped away is always posted`() {
        for (kind in StreamingBodyKind.entries) assertTrue(kind.name, postsAfterDismissal(dismissed = null, now = kind))
    }

    @Test
    fun `background play that idled out with nothing left to hold leaves a notice behind`() {
        val idledOut = snapshot(streamingSlots = 0, away = AwayPlay.IDLE_STOPPED)

        assertEquals(RefreshAction.STOP, refreshActionFor(idledOut, micTypeHeld = false))
        assertTrue(leavesAStoppedNotice(idledOut))
    }

    @Test
    fun `a stop for any other reason leaves nothing behind`() {
        assertFalse(leavesAStoppedNotice(snapshot(streamingSlots = 0)))
    }

    @Test
    fun `an idle stop that still holds a claimed pad says so on the live notification instead`() {
        assertFalse(leavesAStoppedNotice(snapshot(streamingSlots = 0, directClaims = 1, away = AwayPlay.IDLE_STOPPED)))
    }

    @Test
    fun `the dismissal is a command of its own that neither stops nor promotes`() {
        assertEquals(StreamingCommand.NOTE_DISMISSAL, streamingCommandFor(StreamingService.ACTION_NOTICE_DISMISSED))
        assertEquals(listOf(ServiceStep.REMEMBER_DISMISSAL), serviceStepsFor(StreamingCommand.NOTE_DISMISSAL))
    }

    @Test
    fun `the Stop button wears the stop glyph the tile's Stop does, not a close`() {
        assertEquals(R.drawable.ic_stop, noticeActionGlyphFor(NoticeAction.STOP))
    }

    @Test
    fun `the Floating tile button wears the tile glyph`() {
        assertEquals(R.drawable.ic_float_tile, noticeActionGlyphFor(NoticeAction.FLOAT))
    }

    @Test
    fun `the microphone buttons show what a tap does to it`() {
        assertEquals(R.drawable.ic_mic_off, noticeActionGlyphFor(NoticeAction.MUTE_MIC))
        assertEquals(R.drawable.ic_mic, noticeActionGlyphFor(NoticeAction.UNMUTE_MIC))
    }

    private companion object {
        const val LEFT_AT = 1_700_000_000_000L
        const val A_WHILE = 60_000L
        const val MOST_BUTTONS_ANDROID_SHOWS = 3
    }
}
