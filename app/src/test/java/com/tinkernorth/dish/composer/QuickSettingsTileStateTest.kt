// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.ui.system.optimisticMicModelAfterToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickSettingsTileStateTest {
    @Test
    fun `streamTileModelFor maps streaming, ready, and idle sessions accurately`() {
        val desk = ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk PC", "", LinkState.Connected, listOf("1", "2"))

        val streaming =
            streamTileModelFor(
                playState = PlayState(playing = setOf("1", "2")),
                bindings = mapOf("1" to "sat-1", "2" to "sat-1"),
                connections = listOf(desk),
            )
        assertEquals(StreamTilePhase.STREAMING, streaming.phase)
        assertEquals("Desk PC", streaming.hostName)
        assertEquals(2, streaming.padCount)

        val ready =
            streamTileModelFor(
                playState = PlayState(playing = emptySet()),
                bindings = emptyMap(),
                connections = listOf(desk),
            )
        assertEquals(StreamTilePhase.READY, ready.phase)
        assertEquals("Desk PC", ready.hostName)
        assertEquals(0, ready.padCount)

        val idle =
            streamTileModelFor(
                playState = PlayState(playing = emptySet()),
                bindings = emptyMap(),
                connections = emptyList(),
            )
        assertEquals(StreamTilePhase.IDLE, idle.phase)
        assertNull(idle.hostName)
    }

    @Test
    fun `micTileModelFor maps live, muted, and hidden indicator states`() {
        assertEquals(MicTileModel(MicTilePhase.LIVE), micTileModelFor(MicIndicatorState.LIVE))
        assertEquals(MicTileModel(MicTilePhase.MUTED), micTileModelFor(MicIndicatorState.MUTED))
        assertEquals(MicTileModel(MicTilePhase.UNAVAILABLE), micTileModelFor(MicIndicatorState.HIDDEN))
    }

    @Test
    fun `optimisticMicModelAfterToggle flips LIVE and MUTED and leaves UNAVAILABLE unchanged`() {
        assertEquals(MicTileModel(MicTilePhase.MUTED), optimisticMicModelAfterToggle(MicTileModel(MicTilePhase.LIVE)))
        assertEquals(MicTileModel(MicTilePhase.LIVE), optimisticMicModelAfterToggle(MicTileModel(MicTilePhase.MUTED)))
        assertEquals(MicTileModel(MicTilePhase.UNAVAILABLE), optimisticMicModelAfterToggle(MicTileModel(MicTilePhase.UNAVAILABLE)))
    }
}
