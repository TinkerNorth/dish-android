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
        closedByThePerson: Boolean = false,
    ) = ConnectionSummary(
        id = "host-1",
        kind = kind,
        label = label,
        detail = detail,
        live = live,
        boundSlotIds = boundSlotIds,
        closedByThePerson = closedByThePerson,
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

    @Test
    fun `satellite stopped by the person shows Ready and filled Connect so it can be brought back`() {
        val model =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Saved, closedByThePerson = true),
                ),
            )

        assertEquals(R.drawable.ic_satellite, model.glyphRes)
        assertEquals(StatusMarkKind.RING, model.status.mark)
        assertEquals(StatusTone.PRIMARY, model.status.tone)
        assertEquals(R.string.pc_status_ready, model.status.stateRes)
        assertEquals(R.string.pc_session_paired_not_connected, model.session.text?.resId)
        assertEquals(CardButtonEmphasis.FILLED, model.action?.emphasis)
        assertEquals(PcActionKind.CONNECT, model.action?.kind)
        assertTrue(model.action?.enabled == true)
    }

    @Test
    fun `connecting satellite offers tonal Cancel and unstable satellite warns with filled Reconnect`() {
        val connecting =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connecting),
                ),
            )
        assertEquals(StatusMarkKind.SPINNER, connecting.status.mark)
        assertEquals(R.string.pc_status_connecting, connecting.status.stateRes)
        assertEquals(CardButtonEmphasis.TONAL, connecting.action?.emphasis)
        assertEquals(PcActionKind.CANCEL, connecting.action?.kind)

        val unstable =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Unstable),
                    mouseControlSupported = true,
                ),
            )
        assertEquals(StatusMarkKind.TRIANGLE, unstable.status.mark)
        assertEquals(StatusTone.WARNING, unstable.status.tone)
        assertTrue(unstable.status.banded)
        assertEquals(R.string.pc_status_stopped_responding, unstable.status.stateRes)
        assertEquals(CardButtonEmphasis.FILLED, unstable.action?.emphasis)
        assertEquals(PcActionKind.RECONNECT, unstable.action?.kind)
    }

    @Test
    fun `satellite host menu offers Connect when saved Disconnect when live and neither while connecting`() {
        val savedLabels =
            satelliteMenuActions(
                row = SatelliteRow.Known(summary = summary(live = LinkState.Saved)),
                onConnect = {},
                onDisconnect = {},
                onRepair = {},
                onInspect = {},
                onForget = {},
            ).map { it.first }
        assertTrue(R.string.pc_action_connect in savedLabels)
        assertFalse(R.string.pc_menu_disconnect in savedLabels)

        val liveLabels =
            satelliteMenuActions(
                row = SatelliteRow.Known(summary = summary(live = LinkState.Connected)),
                onConnect = {},
                onDisconnect = {},
                onRepair = {},
                onInspect = {},
                onForget = {},
            ).map { it.first }
        assertTrue(R.string.pc_menu_disconnect in liveLabels)
        assertFalse(R.string.pc_action_connect in liveLabels)

        val connectingLabels =
            satelliteMenuActions(
                row = SatelliteRow.Known(summary = summary(live = LinkState.Connecting)),
                onConnect = {},
                onDisconnect = {},
                onRepair = {},
                onInspect = {},
                onForget = {},
            ).map { it.first }
        assertFalse(R.string.pc_action_connect in connectingLabels)
        assertFalse(R.string.pc_menu_disconnect in connectingLabels)
    }

    @Test
    fun `moonlight and bluetooth menus expose session and pairing actions matching state`() {
        val mlIdle =
            moonlightMenuActions(
                row =
                    MoonlightRow.Known(
                        summary = summary(kind = ConnectionKind.MOONLIGHT, live = LinkState.Saved),
                        trust = MoonlightTrustState.PAIRED,
                        controllerCount = 0,
                    ),
                onQuitSession = {},
                onPairAgain = {},
                onInspect = {},
                onForget = {},
            ).map { it.first }
        assertFalse(R.string.pc_menu_quit_session in mlIdle)

        val mlActive =
            moonlightMenuActions(
                row =
                    MoonlightRow.Known(
                        summary = summary(kind = ConnectionKind.MOONLIGHT, live = LinkState.Connected),
                        trust = MoonlightTrustState.PAIRED,
                        controllerCount = 1,
                    ),
                onQuitSession = {},
                onPairAgain = {},
                onInspect = {},
                onForget = {},
            ).map { it.first }
        assertTrue(R.string.pc_menu_quit_session in mlActive)

        val btTransient =
            bluetoothMenuActions(
                live = LinkState.Connecting,
                remembered = false,
                onDisconnect = {},
                onRepair = {},
                onInspect = {},
                onForget = {},
                onCancel = {},
            ).map { it.first }
        assertEquals(listOf(R.string.pc_action_cancel), btTransient)

        val btConnected =
            bluetoothMenuActions(
                live = LinkState.Connected,
                remembered = true,
                onDisconnect = {},
                onRepair = {},
                onInspect = {},
                onForget = {},
                onCancel = {},
            ).map { it.first }
        assertEquals(
            listOf(
                R.string.pc_menu_disconnect,
                R.string.pc_menu_pair_again,
                R.string.pc_menu_inspect,
                R.string.pc_menu_forget,
            ),
            btConnected,
        )
    }
}
