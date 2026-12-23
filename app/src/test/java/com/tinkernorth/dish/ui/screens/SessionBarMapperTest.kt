// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.source.audio.MicIndicatorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBarMapperTest {
    private val strings =
        SessionBarStrings(
            streamingToSingle = { pc, pads -> "Streaming to $pc ($pads)" },
            streamingToMultiple = { pcs, pads -> "$pcs PCs ($pads pads)" },
            connectedMouseReady = { pc -> "Mouse ready on $pc" },
            padsCount = { count -> "$count pads" },
            mouseReadyDetail = "Open mouse",
        )

    @Test
    fun `S0 hides session bar when idle with no live v5 mouse-ready connection`() {
        val ui =
            mapSessionBar(
                connections = emptyList(),
                features = emptyMap(),
                micState = MicIndicatorState.HIDDEN,
                playState = PlayState.Idle,
                strings = strings,
            )
        assertFalse(ui.visible)
    }

    @Test
    fun `v5 live satellite with zero bound pads surfaces session bar with Open mouse`() {
        val pc =
            ConnectionSummary(
                id = "sat-1",
                kind = ConnectionKind.SATELLITE,
                label = "Desk",
                detail = "",
                live = LinkState.Connected,
                boundSlotIds = emptyList(),
            )
        val features =
            mapOf(
                "sat-1" to
                    HostFeatureSet.SATELLITE_DEFAULT.copy(
                        protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                        mouseControl = true,
                    ),
            )
        val ui =
            mapSessionBar(
                connections = listOf(pc),
                features = features,
                micState = MicIndicatorState.HIDDEN,
                playState = PlayState.Idle,
                strings = strings,
            )
        assertTrue(ui.visible)
        assertTrue(ui.canOpenMouse)
        assertEquals("Mouse ready on Desk", ui.summaryText)
    }

    @Test
    fun `multi-PC streaming populates entries mic live and dim affordance`() {
        val pcA =
            ConnectionSummary(
                id = "sat-1",
                kind = ConnectionKind.SATELLITE,
                label = "Desk",
                detail = "",
                live = LinkState.Connected,
                boundSlotIds = listOf("1"),
            )
        val pcB =
            ConnectionSummary(
                id = "ml-1",
                kind = ConnectionKind.MOONLIGHT,
                label = "TV",
                detail = "",
                live = LinkState.Connected,
                boundSlotIds = listOf("2", "3"),
            )
        val ui =
            mapSessionBar(
                connections = listOf(pcA, pcB),
                features = mapOf("sat-1" to HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 5, mouseControl = true)),
                micState = MicIndicatorState.LIVE,
                playState = PlayState(playing = setOf("1")),
                strings = strings,
            )
        assertTrue(ui.visible)
        assertTrue(ui.micLive)
        assertFalse(ui.micMuted)
        assertTrue(ui.canDim)
        assertFalse(ui.canOpenMouse)
        assertTrue(ui.entries.first().canOpenMouse)
        assertFalse(ui.entries.last().canOpenMouse)
        assertEquals(2, ui.entries.size)
        assertEquals("2 PCs (3 pads)", ui.summaryText)
    }

    @Test
    fun `saved ready or unregistered PCs cannot start a session`() {
        val pc =
            ConnectionSummary(
                "id",
                ConnectionKind.SATELLITE,
                "Desk",
                "",
                LinkState.Connected,
                listOf("1"),
                unregisteredSlotIds = setOf("1"),
            )
        val connections = listOf(pc, pc.copy(id = "saved", live = LinkState.Saved), pc.copy(id = "ready", live = LinkState.Ready))
        val bar = mapSessionBar(connections, emptyMap(), MicIndicatorState.HIDDEN, PlayState.Idle, strings)
        assertFalse(bar.visible)
    }

    @Test
    fun `an interrupted session never offers the mouse and retains a muted mic and its background actions`() {
        val pc = ConnectionSummary("id", ConnectionKind.SATELLITE, "Desk", "", LinkState.Unstable, listOf("1"))
        val play = PlayState(playing = setOf("-1"))
        val bar = mapSessionBar(listOf(pc), emptyMap(), MicIndicatorState.MUTED, play, strings, canFloatTile = true)
        assertTrue(bar.visible)
        assertFalse(bar.canOpenMouse)
        assertTrue(bar.micMuted)
        assertTrue(bar.canDim)
        assertTrue(bar.canFloatTile)
        assertTrue(bar.canKeepInBackground)
    }
}
