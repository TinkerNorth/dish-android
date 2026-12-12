// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.CardTextSpec

internal fun satelliteStatusDisplay(
    row: SatelliteRow.Known,
    streaming: Boolean,
): PcStatusDisplay {
    val compat = row.compat
    if (compat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED || compat == DishProtocolCompat.APP_UPDATE_REQUIRED) {
        return PcStatusDisplay(
            mark = StatusMarkKind.TRIANGLE,
            tone = StatusTone.WARNING,
            stateRes = R.string.pc_status_update_needed,
            banded = true,
        )
    }
    val updateReady = compat == DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE && row.summary.live == LinkState.Connected
    return when (row.summary.live) {
        LinkState.Connected ->
            PcStatusDisplay(
                mark = if (streaming) StatusMarkKind.DOT else StatusMarkKind.RING,
                tone = if (streaming) StatusTone.SUCCESS else StatusTone.PRIMARY,
                stateRes = if (streaming) R.string.pc_status_streaming else R.string.pc_status_online,
                latencyMs = if (streaming) row.rttMs else null,
                showUpdateReady = updateReady,
            )

        LinkState.Connecting ->
            PcStatusDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_connecting,
            )

        LinkState.Unstable ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_stopped_responding,
                banded = true,
            )

        LinkState.Stale ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_needs_pairing,
                banded = true,
            )

        LinkState.Ready ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_ready,
            )

        LinkState.Found ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_found,
            )

        LinkState.Saved ->
            if (row.summary.closedByThePerson) {
                PcStatusDisplay(
                    mark = StatusMarkKind.RING,
                    tone = StatusTone.PRIMARY,
                    stateRes = R.string.pc_status_ready,
                )
            } else {
                PcStatusDisplay(
                    mark = StatusMarkKind.DASH,
                    tone = StatusTone.MUTED,
                    stateRes = R.string.pc_status_offline,
                )
            }
    }
}

internal fun satellitePointerDisplay(
    row: SatelliteRow.Known,
    online: Boolean,
): PcFactValue {
    if (!online) return PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED)
    if (!row.mouseControlSupported) {
        return PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_mouse_off), tone = StatusTone.WARNING)
    }
    val sources = row.pointerPadNames.size + (if (row.pointerActiveOnPhone) 1 else 0)
    return when {
        sources >= 2 -> PcFactValue(text = CardTextSpec.Plural(R.plurals.pc_pointer_sources, quantity = sources))
        row.pointerActiveOnPhone -> PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_this_phone))
        row.pointerPadNames.size == 1 -> PcFactValue(text = null, rawText = row.pointerPadNames.first())
        else -> PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_free))
    }
}

internal fun satelliteActionDisplay(
    row: SatelliteRow.Known,
    online: Boolean,
): PcActionDisplay =
    when {
        row.compat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED ->
            PcActionDisplay(R.string.pc_action_how_to_update, CardButtonEmphasis.TONAL, kind = PcActionKind.HOW_TO_UPDATE)

        row.compat == DishProtocolCompat.APP_UPDATE_REQUIRED ->
            PcActionDisplay(R.string.pc_action_update_dish, CardButtonEmphasis.TONAL, kind = PcActionKind.UPDATE_DISH)

        row.summary.live == LinkState.Stale ->
            PcActionDisplay(R.string.pc_action_pair_again, CardButtonEmphasis.FILLED, kind = PcActionKind.PAIR_AGAIN)

        row.summary.live == LinkState.Unstable ->
            PcActionDisplay(R.string.pc_action_reconnect, CardButtonEmphasis.FILLED, kind = PcActionKind.RECONNECT)

        row.summary.live == LinkState.Connecting ->
            PcActionDisplay(R.string.pc_action_cancel, CardButtonEmphasis.TONAL, kind = PcActionKind.CANCEL)

        row.summary.live == LinkState.Ready || (row.summary.live == LinkState.Saved && row.summary.closedByThePerson) ->
            PcActionDisplay(R.string.pc_action_connect, CardButtonEmphasis.FILLED, kind = PcActionKind.CONNECT)

        row.summary.live == LinkState.Found ->
            PcActionDisplay(R.string.pc_action_pair, CardButtonEmphasis.FILLED, kind = PcActionKind.PAIR)

        online && !row.mouseControlSupported ->
            PcActionDisplay(
                labelRes = R.string.card_action_open_mouse,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_mouse,
                kind = PcActionKind.OPEN_MOUSE,
                enabled = false,
                disabledReasonRes = R.string.pc_pointer_mouse_off,
            )

        online ->
            PcActionDisplay(
                labelRes = R.string.card_action_open_mouse,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_mouse,
                kind = PcActionKind.OPEN_MOUSE,
                enabled = true,
            )

        else ->
            PcActionDisplay(
                labelRes = R.string.card_action_open_mouse,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_mouse,
                kind = PcActionKind.OPEN_MOUSE,
                enabled = false,
                disabledReasonRes = R.string.pc_status_offline,
            )
    }

internal fun moonlightStatusDisplay(
    row: MoonlightRow.Known,
    streaming: Boolean,
): PcStatusDisplay =
    when {
        row.trust == MoonlightTrustState.TRUST_LOST ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_needs_pairing,
                banded = true,
            )

        row.summary.live == LinkState.Connected ->
            PcStatusDisplay(
                mark = if (streaming) StatusMarkKind.DOT else StatusMarkKind.RING,
                tone = if (streaming) StatusTone.SUCCESS else StatusTone.PRIMARY,
                stateRes = if (streaming) R.string.pc_status_streaming else R.string.pc_status_online,
                latencyMs = if (streaming) row.rttMs else null,
            )

        row.summary.live == LinkState.Connecting ->
            PcStatusDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_connecting,
            )

        row.summary.live == LinkState.Unstable ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_stopped_responding,
                banded = true,
            )

        row.trust == MoonlightTrustState.NOT_PAIRED ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_found,
            )

        row.summary.live == LinkState.Ready ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_ready,
            )

        else ->
            PcStatusDisplay(
                mark = StatusMarkKind.DASH,
                tone = StatusTone.MUTED,
                stateRes = R.string.pc_status_offline,
            )
    }

internal fun moonlightActionDisplay(
    row: MoonlightRow.Known,
    online: Boolean,
): PcActionDisplay =
    when {
        row.trust == MoonlightTrustState.TRUST_LOST ->
            PcActionDisplay(R.string.pc_action_pair_again, CardButtonEmphasis.FILLED, kind = PcActionKind.PAIR_AGAIN)

        row.trust == MoonlightTrustState.NOT_PAIRED ->
            PcActionDisplay(R.string.pc_action_pair, CardButtonEmphasis.FILLED, kind = PcActionKind.PAIR)

        row.summary.live == LinkState.Unstable ->
            PcActionDisplay(R.string.pc_action_reconnect, CardButtonEmphasis.FILLED, kind = PcActionKind.RECONNECT)

        row.summary.live == LinkState.Connecting ->
            PcActionDisplay(R.string.pc_action_cancel, CardButtonEmphasis.TONAL, kind = PcActionKind.CANCEL)

        online ->
            PcActionDisplay(
                labelRes = R.string.card_action_open_mouse,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_mouse,
                kind = PcActionKind.OPEN_MOUSE,
                enabled = true,
            )

        row.summary.live == LinkState.Ready ->
            PcActionDisplay(R.string.pc_action_connect, CardButtonEmphasis.FILLED, kind = PcActionKind.CONNECT)

        else ->
            PcActionDisplay(
                labelRes = R.string.card_action_open_mouse,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_mouse,
                kind = PcActionKind.OPEN_MOUSE,
                enabled = false,
                disabledReasonRes = R.string.pc_status_offline,
            )
    }

internal fun bluetoothStatusDisplay(summary: ConnectionSummary): PcStatusDisplay =
    when (summary.live) {
        LinkState.Connected ->
            PcStatusDisplay(
                mark = if (summary.boundSlotIds.isNotEmpty()) StatusMarkKind.DOT else StatusMarkKind.RING,
                tone = if (summary.boundSlotIds.isNotEmpty()) StatusTone.SUCCESS else StatusTone.PRIMARY,
                stateRes = if (summary.boundSlotIds.isNotEmpty()) R.string.pc_status_streaming else R.string.pc_status_online,
            )

        LinkState.Connecting ->
            PcStatusDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_connecting,
            )

        LinkState.Stale ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_needs_pairing,
                banded = true,
            )

        LinkState.Unstable ->
            PcStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                stateRes = R.string.pc_status_stopped_responding,
                banded = true,
            )

        LinkState.Ready ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_ready,
            )

        LinkState.Found ->
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_found,
            )

        LinkState.Saved ->
            PcStatusDisplay(
                mark = StatusMarkKind.DASH,
                tone = StatusTone.MUTED,
                stateRes = R.string.pc_status_offline,
            )
    }

internal fun bluetoothActionDisplay(summary: ConnectionSummary): PcActionDisplay? =
    when (summary.live) {
        LinkState.Connected -> null
        LinkState.Connecting -> PcActionDisplay(R.string.pc_action_cancel, CardButtonEmphasis.TONAL, kind = PcActionKind.CANCEL)
        LinkState.Stale -> PcActionDisplay(R.string.pc_action_pair_again, CardButtonEmphasis.FILLED, kind = PcActionKind.PAIR_AGAIN)
        LinkState.Unstable -> PcActionDisplay(R.string.pc_action_reconnect, CardButtonEmphasis.FILLED, kind = PcActionKind.RECONNECT)
        LinkState.Ready, LinkState.Saved, LinkState.Found ->
            PcActionDisplay(R.string.pc_action_connect, CardButtonEmphasis.FILLED, kind = PcActionKind.CONNECT)
    }
