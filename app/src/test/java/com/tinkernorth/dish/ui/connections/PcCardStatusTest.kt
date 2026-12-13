// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcCardStatusTest {
    private fun summary(
        kind: ConnectionKind = ConnectionKind.SATELLITE,
        live: LinkState = LinkState.Connected,
        boundSlotIds: List<String> = emptyList(),
    ) = ConnectionSummary(
        id = "pc-1",
        kind = kind,
        label = "Studio PC",
        detail = "192.168.1.50:9443",
        live = live,
        boundSlotIds = boundSlotIds,
    )

    @Test
    fun `P5 v5 satellite enables Open mouse even with zero bound pads`() {
        val card =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected, boundSlotIds = emptyList()),
                    mouseControlSupported = true,
                    protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                    maxSlots = 16,
                ),
            )
        assertEquals(PcActionKind.OPEN_MOUSE, card.action?.kind)
        assertTrue(card.action?.enabled == true)
    }

    @Test
    fun `P27 v1-v4 satellite disables Open mouse when zero pads are bound`() {
        val card =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected, boundSlotIds = emptyList()),
                    mouseControlSupported = true,
                    protocolVersion = 4,
                    maxSlots = 16,
                ),
            )
        assertEquals(PcActionKind.OPEN_MOUSE, card.action?.kind)
        assertFalse(card.action?.enabled ?: true)
        assertEquals(R.string.notif_bind_first_title, card.action?.disabledReasonRes)
    }

    @Test
    fun `P17 disabledByHost and P25 notSupported show distinct pointer reasons`() {
        val disabled =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    mouseControlSupported = false,
                    mouseControlDenyReason = HostFeatureSet.MOUSE_DENY_DISABLED_BY_HOST,
                ),
            )
        assertEquals(R.string.dish_mouse_control_is_off, disabled.pointer.text?.resId)
        assertEquals(R.string.dish_mouse_control_is_off, disabled.action?.disabledReasonRes)

        val unsupported =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    mouseControlSupported = false,
                    mouseControlDenyReason = HostFeatureSet.MOUSE_DENY_NOT_SUPPORTED,
                ),
            )
        assertEquals(R.string.dish_mouse_control_not_supported, unsupported.pointer.text?.resId)
        assertEquals(R.string.dish_mouse_control_not_supported, unsupported.action?.disabledReasonRes)
    }

    @Test
    fun `P7 P18 P21 compute private elsewhere occupancy from totalActiveControllers minus activeBitmap`() {
        val occ = SatelliteLiveOccupancy(totalActiveControllers = 5, activeBitmap = 0b0011, vigemAvailable = true, pointerRefused = false)
        assertEquals(3, otherSlotsFor(occ, boundCount = 2))

        val mixed = onlineSessionValue(boundPadNames = listOf("Pad A", "Pad B"), ownCount = 2, maxSlots = 16, otherSlots = 3)
        assertEquals(R.plurals.dish_n_of_n_n_yours_n_elsewhere, mixed.text?.resId)
        assertEquals(5, mixed.text?.intArg1)
        assertEquals(16, mixed.text?.intArg2)
        assertEquals(2, mixed.text?.intArg3)
        assertEquals(3, mixed.text?.intArg4)

        val peersOnly = onlineSessionValue(boundPadNames = emptyList(), ownCount = 0, maxSlots = 4, otherSlots = 4)
        assertEquals(R.plurals.dish_n_of_n_n_elsewhere, peersOnly.text?.resId)
        assertEquals(StatusTone.WARNING, peersOnly.tone)
    }

    @Test
    fun `P14 persistent TOFU identity change escalates with banded error and Pair again`() {
        val card =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Saved),
                    identityChanged = true,
                ),
            )
        assertTrue(card.status.banded)
        assertEquals(StatusMarkKind.CROSS, card.status.mark)
        assertEquals(StatusTone.ERROR, card.status.tone)
        assertEquals(R.string.dish_security_identity_changed, card.status.stateRes)
        assertEquals(R.string.dish_its_key_no_longer_matches, card.session.text?.resId)
        assertEquals(PcActionKind.PAIR_AGAIN, card.action?.kind)
    }

    @Test
    fun `P16 replaced session P24 HTTP 503 P26 Path B P11 retry countdown and backendUnavailable map cleanly`() {
        val replaced =
            mapSatelliteKnownCard(
                SatelliteRow.Known(summary = summary(live = LinkState.Saved), closeReason = SatelliteConnection.CLOSE_REASON_REPLACED),
            )
        assertEquals(R.string.dish_session_ended, replaced.status.stateRes)
        assertEquals(R.string.dish_replaced_by_a_newer_session, replaced.session.text?.resId)

        val busy = mapSatelliteKnownCard(SatelliteRow.Known(summary = summary(live = LinkState.Saved), busy503 = true))
        assertEquals(R.string.dish_pc_is_busy, busy.status.stateRes)
        assertEquals(R.string.dish_try_again_in_a_moment, busy.session.text?.resId)

        val pathB = mapSatelliteKnownCard(SatelliteRow.Known(summary = summary(live = LinkState.Connecting), awaitingApproval = true))
        assertEquals(R.string.dish_pairing, pathB.status.stateRes)
        assertEquals(R.string.dish_confirm_code_on_the_pc, pathB.session.text?.resId)

        val retry = mapSatelliteKnownCard(SatelliteRow.Known(summary = summary(live = LinkState.Unstable), retryRemainingSec = 7))
        assertEquals(R.plurals.dish_retrying_in_n_s_slots_held, retry.session.text?.resId)
        assertEquals(7, retry.session.text?.intArg1)
        assertEquals(R.string.dish_reconnect_now, retry.action?.labelRes)

        val backendDown =
            mapSatelliteKnownCard(
                SatelliteRow.Known(
                    summary = summary(live = LinkState.Connected),
                    backendUnavailable = true,
                ),
            )
        assertEquals(R.string.pc_status_backend_unavailable, backendDown.status.stateRes)
        assertTrue(backendDown.status.banded)
    }

    @Test
    fun `P28 Moonlight takeover shows session ended and another device took over`() {
        val card =
            mapMoonlightKnownCard(
                MoonlightRow.Known(
                    summary = summary(kind = ConnectionKind.MOONLIGHT, live = LinkState.Saved),
                    trust = MoonlightTrustState.PAIRED,
                    controllerCount = 0,
                    takenOver = true,
                ),
            )
        assertEquals(R.string.dish_session_ended, card.status.stateRes)
        assertEquals(R.string.dish_another_device_took_over, card.session.text?.resId)
        assertEquals(PcActionKind.CONNECT, card.action?.kind)
    }

    @Test
    fun `retry countdown helper rounds upward to whole seconds and clears at zero`() {
        assertEquals(1, remainingRetrySeconds(retryAtMs = 1_100L, nowMs = 1_000L))
        assertEquals(5, remainingRetrySeconds(retryAtMs = 6_000L, nowMs = 1_000L))
        assertEquals(null, remainingRetrySeconds(retryAtMs = 1_000L, nowMs = 1_000L))
    }
}
