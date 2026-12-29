// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.main.CardTextSpec

internal fun satelliteStatusDisplay(
    row: SatelliteRow.Known,
    streaming: Boolean,
): PcStatusDisplay = satelliteSpecialStatus(row) ?: satelliteLinkStatus(row, streaming)

private fun satelliteSpecialStatus(row: SatelliteRow.Known): PcStatusDisplay? =
    when {
        row.identityChanged ->
            PcStatusDisplay(StatusMarkKind.CROSS, StatusTone.ERROR, R.string.dish_security_identity_changed, banded = true)
        row.compat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED || row.compat == DishProtocolCompat.APP_UPDATE_REQUIRED ->
            PcStatusDisplay(StatusMarkKind.TRIANGLE, StatusTone.WARNING, R.string.pc_status_update_needed, banded = true)
        row.awaitingApproval ->
            PcStatusDisplay(StatusMarkKind.SPINNER, StatusTone.PRIMARY, R.string.dish_pairing)
        row.busy503 ->
            PcStatusDisplay(StatusMarkKind.TRIANGLE, StatusTone.WARNING, R.string.dish_pc_is_busy, banded = true)
        row.closeReason == SatelliteConnection.CLOSE_REASON_REPLACED ->
            PcStatusDisplay(StatusMarkKind.DASH, StatusTone.MUTED, R.string.dish_session_ended)
        row.closeReason == SatelliteConnection.CLOSE_REASON_SHUTDOWN && row.summary.live != LinkState.Connected ->
            PcStatusDisplay(StatusMarkKind.TRIANGLE, StatusTone.WARNING, R.string.dish_satellite_stopped, banded = true)
        row.closeReason == SatelliteConnection.CLOSE_REASON_KICKED && row.summary.live != LinkState.Connected ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.dish_disconnected_on_pc,
                formatArg = row.summary.label,
                banded = true,
            )
        else -> null
    }

private fun satelliteLinkStatus(
    row: SatelliteRow.Known,
    streaming: Boolean,
): PcStatusDisplay =
    when (row.summary.live) {
        LinkState.Connected -> satelliteConnectedStatus(row, streaming)
        LinkState.Connecting -> PcStatusDisplay(StatusMarkKind.SPINNER, StatusTone.PRIMARY, R.string.pc_status_connecting)
        LinkState.Unstable ->
            PcStatusDisplay(StatusMarkKind.TRIANGLE, StatusTone.WARNING, R.string.pc_status_stopped_responding, banded = true)
        LinkState.Stale ->
            PcStatusDisplay(StatusMarkKind.TRIANGLE, StatusTone.WARNING, R.string.pc_status_needs_pairing, banded = true)
        LinkState.Ready -> PcStatusDisplay(StatusMarkKind.RING, StatusTone.PRIMARY, R.string.pc_status_ready)
        LinkState.Found -> PcStatusDisplay(StatusMarkKind.RING, StatusTone.PRIMARY, R.string.pc_status_found)
        LinkState.Saved -> satelliteSavedStatus(row.summary.closedByThePerson)
    }

private fun satelliteConnectedStatus(
    row: SatelliteRow.Known,
    streaming: Boolean,
): PcStatusDisplay =
    if (row.backendUnavailable) {
        PcStatusDisplay(
            mark = StatusMarkKind.TRIANGLE,
            tone = StatusTone.WARNING,
            stateRes = R.string.pc_status_backend_unavailable,
            banded = true,
        )
    } else {
        PcStatusDisplay(
            mark = if (streaming) StatusMarkKind.DOT else StatusMarkKind.RING,
            tone = if (streaming) StatusTone.SUCCESS else StatusTone.PRIMARY,
            stateRes = if (streaming) R.string.pc_status_streaming else R.string.pc_status_online,
            latencyMs = if (streaming) row.rttMs else null,
            showUpdateReady = row.compat == DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE,
        )
    }

private fun satelliteSavedStatus(closedByThePerson: Boolean): PcStatusDisplay =
    if (closedByThePerson) {
        PcStatusDisplay(StatusMarkKind.RING, StatusTone.PRIMARY, R.string.pc_status_ready)
    } else {
        PcStatusDisplay(StatusMarkKind.DASH, StatusTone.MUTED, R.string.pc_status_offline)
    }

internal fun satellitePointerDisplay(
    row: SatelliteRow.Known,
    online: Boolean,
): PcFactValue {
    if (!online) return PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED)
    if (!row.mouseControlSupported) {
        val denyRes = mouseControlDenyStringRes(row.mouseControlDenyReason)
        return PcFactValue(text = CardTextSpec.Text(denyRes), tone = StatusTone.WARNING)
    }
    val sources = row.pointerPadNames.size + (if (row.pointerActiveOnPhone) 1 else 0)
    return when {
        sources >= 2 -> PcFactValue(text = CardTextSpec.Plural(R.plurals.pc_pointer_sources, quantity = sources))
        row.pointerActiveOnPhone -> PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_this_phone))
        row.pointerPadNames.size == 1 -> PcFactValue(text = null, rawText = row.pointerPadNames.first())
        else -> PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_free))
    }
}

internal fun mouseControlDenyStringRes(reason: String?): Int =
    if (reason == HostFeatureSet.MOUSE_DENY_NOT_SUPPORTED) {
        R.string.dish_mouse_control_not_supported
    } else {
        R.string.dish_mouse_control_is_off
    }
