// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.system

import android.service.quicksettings.Tile
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.MicTileModel
import com.tinkernorth.dish.composer.MicTilePhase
import com.tinkernorth.dish.composer.StreamTileModel
import com.tinkernorth.dish.composer.StreamTilePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QsTileStateMapperTest {
    @Test
    fun `mapStreamTileVisual maps streaming, ready, and idle states accurately`() {
        val streaming = mapStreamTileVisual(StreamTileModel(StreamTilePhase.STREAMING, hostName = "Desk", padCount = 2))
        assertEquals(Tile.STATE_ACTIVE, streaming.tileState)
        assertEquals(QsTileSubtitle.StreamingPlurals("Desk", 2), streaming.subtitle)

        val ready = mapStreamTileVisual(StreamTileModel(StreamTilePhase.READY, hostName = "Desk", padCount = 0))
        assertEquals(Tile.STATE_INACTIVE, ready.tileState)
        assertEquals(QsTileSubtitle.Literal("Desk"), ready.subtitle)

        val idle = mapStreamTileVisual(StreamTileModel(StreamTilePhase.IDLE, hostName = null, padCount = 0))
        assertEquals(Tile.STATE_INACTIVE, idle.tileState)
        assertEquals(QsTileSubtitle.Resource(R.string.qs_tile_idle_subtitle), idle.subtitle)
    }

    @Test
    fun `resolveMicTileClick requires unlock to unmute on lockscreen but allows instant mute`() {
        val liveClick = resolveMicTileClick(MicTileModel(MicTilePhase.LIVE), isLocked = true)
        assertTrue(liveClick is QsMicTileClickAction.ToggleMic)
        assertFalse((liveClick as QsMicTileClickAction.ToggleMic).requiresUnlock)
        assertEquals(MicTilePhase.MUTED, liveClick.optimistic.phase)

        val mutedLockedClick = resolveMicTileClick(MicTileModel(MicTilePhase.MUTED), isLocked = true)
        assertTrue(mutedLockedClick is QsMicTileClickAction.ToggleMic)
        assertTrue((mutedLockedClick as QsMicTileClickAction.ToggleMic).requiresUnlock)
        assertEquals(MicTilePhase.LIVE, mutedLockedClick.optimistic.phase)

        val unavailableClick = resolveMicTileClick(MicTileModel(MicTilePhase.UNAVAILABLE), isLocked = false)
        assertEquals(QsMicTileClickAction.OpenDeepLink("dish://controllers"), unavailableClick)
    }
}
