// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcCardModelTest {
    private fun summary(
        kind: ConnectionKind = ConnectionKind.SATELLITE,
        label: String = "Living Room PC",
        detail: String = "192.168.1.40:5555",
        live: LinkState = LinkState.Connected,
        boundSlotIds: List<String> = emptyList(),
    ) = ConnectionSummary(
        id = "host-1",
        kind = kind,
        label = label,
        detail = detail,
        live = live,
        boundSlotIds = boundSlotIds,
    )

    @Test
    fun `streaming satellite displays green dot rtt update ready and active pointer`() {
        val model =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected, boundSlotIds = listOf("pad-1")),
                    compat = DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE,
                    mouseControlSupported = true,
                    boundPadNames = listOf("DualSense"),
                    maxSlots = 4,
                    pointerActiveOnPhone = false,
                    pointerPadNames = listOf("DualSense"),
                    rttMs = 3L,
                ),
            )

        assertEquals(R.drawable.ic_satellite, model.glyphRes)
        assertEquals(R.string.pc_kind_satellite, model.kindRes)
        assertEquals("192.168.1.40:5555", model.address)
        assertEquals(StatusMarkKind.DOT, model.status.mark)
        assertEquals(StatusTone.SUCCESS, model.status.tone)
        assertEquals(R.string.pc_status_streaming, model.status.stateRes)
        assertEquals(3L, model.status.latencyMs)
        assertTrue(model.status.showUpdateReady)
        assertFalse(model.status.banded)
        assertEquals(R.string.pc_session_n_of_m_one, model.session.text?.resId)
        assertEquals("DualSense", model.session.text?.stringArg)
        assertEquals("DualSense", model.pointer.rawText)
        assertEquals(R.string.card_action_open_mouse, model.action?.labelRes)
        assertEquals(CardButtonEmphasis.TONAL, model.action?.emphasis)
        assertTrue(model.action?.enabled == true)
    }

    @Test
    fun `online satellite with multiple pads and pointer sources uses counted copy`() {
        val model =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected, boundSlotIds = listOf("pad-1", "pad-2")),
                    boundPadNames = listOf("DualSense", "Xbox"),
                    maxSlots = 4,
                    pointerActiveOnPhone = true,
                    pointerPadNames = listOf("DualSense"),
                ),
            )

        assertEquals(R.plurals.pc_session_n_of_m_yours, model.session.text?.resId)
        assertEquals(2, model.session.text?.intArg1)
        assertEquals(4, model.session.text?.intArg2)
        assertEquals(2, model.session.text?.intArg3)
        assertEquals(R.plurals.pc_pointer_sources, model.pointer.text?.resId)
        assertEquals(2, model.pointer.text?.intArg1)
    }

    @Test
    fun `satellite with mouse control off warns pointer and disables Open mouse with reason`() {
        val model =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    mouseControlSupported = false,
                ),
            )

        assertEquals(R.string.pc_pointer_mouse_off, model.pointer.text?.resId)
        assertEquals(StatusTone.WARNING, model.pointer.tone)
        assertEquals(R.string.card_action_open_mouse, model.action?.labelRes)
        assertFalse(model.action?.enabled ?: true)
        assertEquals(R.string.pc_pointer_mouse_off, model.action?.disabledReasonRes)
    }

    @Test
    fun `offline satellite shows offline glyph muted status and disabled Open mouse`() {
        val model =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Saved),
                ),
            )

        assertEquals(R.drawable.ic_satellite_off, model.glyphRes)
        assertEquals(StatusMarkKind.DASH, model.status.mark)
        assertEquals(StatusTone.MUTED, model.status.tone)
        assertEquals(R.string.pc_status_offline, model.status.stateRes)
        assertEquals(R.string.pc_session_offline_detail, model.session.text?.resId)
        assertEquals(R.string.card_value_not_available, model.pointer.text?.resId)
        assertFalse(model.action?.enabled ?: true)
        assertEquals(R.string.pc_status_offline, model.action?.disabledReasonRes)
    }

    @Test
    fun `incompatible satellite protocol shows banded update needed and update button`() {
        val satOld =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    compat = DishProtocolCompat.SATELLITE_UPDATE_REQUIRED,
                ),
            )
        assertTrue(satOld.status.banded)
        assertEquals(R.string.pc_status_update_needed, satOld.status.stateRes)
        assertEquals(R.string.pc_session_update_satellite, satOld.session.text?.resId)
        assertEquals(PcActionKind.HOW_TO_UPDATE, satOld.action?.kind)

        val appOld =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    compat = DishProtocolCompat.APP_UPDATE_REQUIRED,
                ),
            )
        assertEquals(R.string.pc_session_update_dish, appOld.session.text?.resId)
        assertEquals(PcActionKind.UPDATE_DISH, appOld.action?.kind)
    }

    @Test
    fun `discovered satellite and moonlight hosts offer filled Pair action`() {
        val sat = mapSatelliteDiscoveredCard(DiscoveredServer(name = "Desk", ip = "10.0.0.5", udpPort = 5555))
        assertEquals(R.string.pc_status_found, sat.status.stateRes)
        assertEquals("10.0.0.5:5555", sat.address)
        assertEquals(CardButtonEmphasis.FILLED, sat.action?.emphasis)
        assertEquals(PcActionKind.PAIR, sat.action?.kind)

        val ml = mapMoonlightDiscoveredCard(MoonlightHost(name = "Studio", address = "10.0.0.9"))
        assertEquals(R.string.pc_kind_moonlight, ml.kindRes)
        assertEquals("10.0.0.9", ml.address)
        assertEquals(CardButtonEmphasis.FILLED, ml.action?.emphasis)
        assertEquals(PcActionKind.PAIR, ml.action?.kind)
    }

    @Test
    fun `moonlight trust lost escalates with banded warning and filled Pair again`() {
        val model =
            mapMoonlightKnownCard(
                MoonlightRow.Known(
                    summary = summary(kind = ConnectionKind.MOONLIGHT, live = LinkState.Saved),
                    trust = MoonlightTrustState.TRUST_LOST,
                    controllerCount = 0,
                ),
            )

        assertTrue(model.status.banded)
        assertEquals(StatusMarkKind.TRIANGLE, model.status.mark)
        assertEquals(R.string.pc_status_needs_pairing, model.status.stateRes)
        assertEquals(R.string.pc_session_needs_pairing, model.session.text?.resId)
        assertEquals(CardButtonEmphasis.FILLED, model.action?.emphasis)
        assertEquals(PcActionKind.PAIR_AGAIN, model.action?.kind)
    }

    @Test
    fun `online bluetooth host omits address reports Not available pointer and leaves action empty`() {
        val model =
            mapBluetoothHostCard(
                BtRowUi(
                    summary = summary(kind = ConnectionKind.BLUETOOTH, live = LinkState.Connected, boundSlotIds = listOf("pad-1")),
                    connectingLabel = null,
                    secondaryIsForget = true,
                ),
            )

        assertEquals(R.drawable.ic_bluetooth, model.glyphRes)
        assertEquals(R.string.pc_kind_bluetooth, model.kindRes)
        assertNull(model.address)
        assertEquals(StatusMarkKind.DOT, model.status.mark)
        assertEquals(R.string.pc_status_streaming, model.status.stateRes)
        assertEquals(R.plurals.pc_session_bt_one, model.session.text?.resId)
        assertEquals(R.string.card_value_not_available, model.pointer.text?.resId)
        assertNull(model.action)
    }

    @Test
    fun `offline bluetooth host offers filled Connect button`() {
        val model =
            mapBluetoothHostCard(
                BtRowUi(
                    summary = summary(kind = ConnectionKind.BLUETOOTH, live = LinkState.Saved),
                    connectingLabel = null,
                    secondaryIsForget = true,
                ),
            )

        assertEquals(R.drawable.ic_bluetooth_off, model.glyphRes)
        assertEquals(CardButtonEmphasis.FILLED, model.action?.emphasis)
        assertEquals(PcActionKind.CONNECT, model.action?.kind)
    }
}
