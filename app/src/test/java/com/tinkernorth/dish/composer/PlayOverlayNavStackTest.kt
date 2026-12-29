// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayOverlayNavStackTest {
    @Test
    fun `Back on empty stack summons CommandOverlay focused on Leave stream`() {
        val r = reducePlayOverlay(PlayOverlayStackState(), PlayOverlayEvent.BackPressed)
        assertEquals(listOf(PlayOverlayFrame.CommandOverlay(PlayOverlayAction.LEAVE_STREAM)), r.state.frames)
        assertTrue(r.state.isCommandOverlayActive)
        assertFalse(r.state.hasParent)
        assertTrue(PlayOverlayEffect.ResetAutoHideTimer in r.effects)
        assertTrue(PlayOverlayEffect.RestoreCommandFocus(PlayOverlayAction.LEAVE_STREAM) in r.effects)
    }

    @Test
    fun `pushing child from CommandOverlay preserves parent, suspends auto-hide, and restores focus on Back`() {
        val open = reducePlayOverlay(PlayOverlayStackState(), PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay())).state
        val pushed = reducePlayOverlay(open, PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.AudioStream, PlayOverlayAction.SOUND))
        assertEquals(
            listOf(PlayOverlayFrame.CommandOverlay(PlayOverlayAction.SOUND), PlayOverlayFrame.AudioStream),
            pushed.state.frames,
        )
        assertTrue(pushed.state.hasParent)
        assertTrue(pushed.state.autoHideSuspended)
        assertTrue(PlayOverlayEffect.CancelAutoHideTimer in pushed.effects)

        // Auto-hide timeout MUST NOT close a child sheet.
        val afterTimeout = reducePlayOverlay(pushed.state, PlayOverlayEvent.AutoHideTimeout)
        assertEquals(pushed.state, afterTimeout.state)

        // Back pops strictly AudioStream and restores CommandOverlay focus on SOUND.
        val back1 = reducePlayOverlay(pushed.state, PlayOverlayEvent.BackPressed)
        assertEquals(listOf(PlayOverlayFrame.CommandOverlay(PlayOverlayAction.SOUND)), back1.state.frames)
        assertTrue(PlayOverlayEffect.RestoreCommandFocus(PlayOverlayAction.SOUND) in back1.effects)
        assertTrue(PlayOverlayEffect.ResetAutoHideTimer in back1.effects)

        // Second Back dismisses CommandOverlay to the live stream.
        val back2 = reducePlayOverlay(back1.state, PlayOverlayEvent.BackPressed)
        assertFalse(back2.state.isAnyOpen)
        assertNull(back2.state.top)
    }

    @Test
    fun `nested confirmation dialogs pop strictly LIFO`() {
        val s1 =
            reducePlayOverlay(
                PlayOverlayStackState(),
                PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.AudioStream, PlayOverlayAction.SOUND),
            ).state
        val confirm = PlayOverlayFrame.ConfirmReclaimSound("Living Room TV")
        val s2 = reducePlayOverlay(s1, PlayOverlayEvent.PushChild(confirm)).state
        assertEquals(3, s2.frames.size)
        assertEquals(confirm, s2.top)

        val popped1 = reducePlayOverlay(s2, PlayOverlayEvent.BackPressed).state
        assertEquals(PlayOverlayFrame.AudioStream, popped1.top)
        assertEquals(2, popped1.frames.size)

        val popped2 = reducePlayOverlay(popped1, PlayOverlayEvent.BackPressed)
        assertEquals(PlayOverlayFrame.CommandOverlay(PlayOverlayAction.SOUND), popped2.state.top)
        assertTrue(PlayOverlayEffect.RestoreCommandFocus(PlayOverlayAction.SOUND) in popped2.effects)
    }

    @Test
    fun `SwitchPeer replaces MoveScreen with VideoStream instead of dropping the request`() {
        val s1 =
            reducePlayOverlay(
                PlayOverlayStackState(),
                PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.MoveScreen, PlayOverlayAction.MOVE_SCREEN),
            ).state
        val switched =
            reducePlayOverlay(
                s1,
                PlayOverlayEvent.SwitchPeer(PlayOverlayFrame.VideoStream, PlayOverlayAction.QUALITY),
            )
        assertEquals(
            listOf(PlayOverlayFrame.CommandOverlay(PlayOverlayAction.QUALITY), PlayOverlayFrame.VideoStream),
            switched.state.frames,
        )
    }

    @Test
    fun `AutoHideTimeout dismisses root CommandOverlay when no child is pushed`() {
        val s1 = reducePlayOverlay(PlayOverlayStackState(), PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay())).state
        val timedOut = reducePlayOverlay(s1, PlayOverlayEvent.AutoHideTimeout)
        assertFalse(timedOut.state.isAnyOpen)
    }
}
