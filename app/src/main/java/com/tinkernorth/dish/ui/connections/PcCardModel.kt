// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.CardTextSpec

internal enum class PcActionKind {
    PAIR,
    CANCEL,
    CONNECT,
    RECONNECT,
    PAIR_AGAIN,
    HOW_TO_UPDATE,
    UPDATE_DISH,
    OPEN_MOUSE,
}

internal data class PcStatusDisplay(
    val mark: StatusMarkKind,
    val tone: StatusTone,
    @StringRes val stateRes: Int,
    val formatArg: String? = null,
    val latencyMs: Long? = null,
    val showUpdateReady: Boolean = false,
    val banded: Boolean = false,
)

internal data class PcFactValue(
    val text: CardTextSpec?,
    val rawText: String? = null,
    val tone: StatusTone? = null,
)

internal data class PcActionDisplay(
    @StringRes val labelRes: Int,
    val emphasis: CardButtonEmphasis,
    @DrawableRes val iconRes: Int? = null,
    val kind: PcActionKind,
    val enabled: Boolean = true,
    @StringRes val disabledReasonRes: Int? = null,
)

internal data class PcCardDisplay(
    @DrawableRes val glyphRes: Int,
    val name: String,
    @StringRes val kindRes: Int,
    val address: String?,
    val status: PcStatusDisplay,
    val session: PcFactValue,
    val pointer: PcFactValue,
    val action: PcActionDisplay?,
)

internal fun mapSatelliteKnownCard(row: SatelliteRow.Known): PcCardDisplay {
    val summary = row.summary
    val online = summary.live == LinkState.Connected
    val streaming = online && summary.registeredSlotIds.isNotEmpty()
    val userStopped = summary.live == LinkState.Saved && summary.closedByThePerson
    val offline = (summary.live == LinkState.Saved && !userStopped) || summary.live == LinkState.Stale
    val glyph = if (offline) R.drawable.ic_satellite_off else R.drawable.ic_satellite

    return PcCardDisplay(
        glyphRes = glyph,
        name = summary.label,
        kindRes = R.string.pc_kind_satellite,
        address = summary.detail.takeIf { it.isNotBlank() },
        status = satelliteStatusDisplay(row, streaming),
        session = satelliteSessionDisplay(row, online, userStopped),
        pointer = satellitePointerDisplay(row, online),
        action = satelliteActionDisplay(row, online),
    )
}

internal fun mapSatelliteDiscoveredCard(
    server: DiscoveredServer,
    awaitingApproval: Boolean = false,
): PcCardDisplay =
    PcCardDisplay(
        glyphRes = R.drawable.ic_satellite,
        name = server.name,
        kindRes = R.string.pc_kind_satellite,
        address = "${server.ip}:${server.udpPort}",
        status =
            if (awaitingApproval) {
                PcStatusDisplay(
                    mark = StatusMarkKind.SPINNER,
                    tone = StatusTone.PRIMARY,
                    stateRes = R.string.dish_pairing,
                )
            } else {
                PcStatusDisplay(
                    mark = StatusMarkKind.RING,
                    tone = StatusTone.PRIMARY,
                    stateRes = R.string.pc_status_found,
                )
            },
        session =
            if (awaitingApproval) {
                PcFactValue(text = CardTextSpec.Text(R.string.dish_confirm_code_on_the_pc), tone = StatusTone.PRIMARY)
            } else {
                PcFactValue(text = CardTextSpec.Text(R.string.pc_session_not_paired), tone = StatusTone.MUTED)
            },
        pointer = PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED),
        action =
            PcActionDisplay(
                labelRes = R.string.pc_action_pair,
                emphasis = CardButtonEmphasis.FILLED,
                kind = PcActionKind.PAIR,
            ),
    )

internal fun mapMoonlightKnownCard(row: MoonlightRow.Known): PcCardDisplay {
    val summary = row.summary
    val online = summary.live == LinkState.Connected
    val streaming = online && (row.controllerCount > 0 || summary.boundSlotIds.isNotEmpty())
    val pointer =
        if (online) {
            PcFactValue(text = CardTextSpec.Text(R.string.pc_pointer_free))
        } else {
            PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED)
        }

    return PcCardDisplay(
        glyphRes = R.drawable.ic_pc_monitor,
        name = summary.label,
        kindRes = R.string.pc_kind_moonlight,
        address = summary.detail.takeIf { it.isNotBlank() },
        status = moonlightStatusDisplay(row, streaming),
        session = moonlightSessionDisplay(row, online),
        pointer = pointer,
        action = moonlightActionDisplay(row, online),
    )
}

internal fun mapMoonlightDiscoveredCard(host: MoonlightHost): PcCardDisplay =
    PcCardDisplay(
        glyphRes = R.drawable.ic_pc_monitor,
        name = host.name,
        kindRes = R.string.pc_kind_moonlight,
        address = host.address,
        status =
            PcStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                stateRes = R.string.pc_status_found,
            ),
        session = PcFactValue(text = CardTextSpec.Text(R.string.pc_session_not_paired), tone = StatusTone.MUTED),
        pointer = PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED),
        action =
            PcActionDisplay(
                labelRes = R.string.pc_action_pair,
                emphasis = CardButtonEmphasis.FILLED,
                kind = PcActionKind.PAIR,
            ),
    )

internal fun mapBluetoothHostCard(ui: BtRowUi): PcCardDisplay {
    val summary = ui.summary
    val online = summary.live == LinkState.Connected
    val offline = summary.live == LinkState.Saved || summary.live == LinkState.Stale
    val glyph = if (offline) R.drawable.ic_bluetooth_off else R.drawable.ic_bluetooth

    return PcCardDisplay(
        glyphRes = glyph,
        name = summary.label,
        kindRes = R.string.pc_kind_bluetooth,
        address = null,
        status = bluetoothStatusDisplay(summary),
        session = bluetoothSessionDisplay(ui, online),
        pointer = PcFactValue(text = CardTextSpec.Text(R.string.card_value_not_available), tone = StatusTone.MUTED),
        action = bluetoothActionDisplay(summary),
    )
}

private fun satelliteSessionDisplay(
    row: SatelliteRow.Known,
    online: Boolean,
    userStopped: Boolean,
): PcFactValue =
    when {
        row.identityChanged ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_its_key_no_longer_matches), tone = StatusTone.ERROR)

        row.compat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_update_satellite), tone = StatusTone.MUTED)

        row.compat == DishProtocolCompat.APP_UPDATE_REQUIRED ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_update_dish), tone = StatusTone.MUTED)

        row.awaitingApproval ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_confirm_code_on_the_pc), tone = StatusTone.PRIMARY)

        row.busy503 ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_try_again_in_a_moment), tone = StatusTone.WARNING)

        row.closeReason == SatelliteConnection.CLOSE_REASON_REPLACED ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_replaced_by_a_newer_session), tone = StatusTone.MUTED)

        row.retryRemainingSec != null ->
            PcFactValue(
                text = CardTextSpec.Plural(R.plurals.dish_retrying_in_n_s_slots_held, quantity = row.retryRemainingSec),
                tone = StatusTone.WARNING,
            )

        online ->
            onlineSessionValue(row.registeredPadNames, row.summary.registeredSlotIds.size, row.maxSlots, row.otherSlots)

        userStopped ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_paired_not_connected), tone = StatusTone.MUTED)

        !row.summary.holdsPairing && row.summary.live == LinkState.Saved ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_not_paired), tone = StatusTone.MUTED)

        else -> offlineSessionValue(row.summary.live)
    }

private fun moonlightSessionDisplay(
    row: MoonlightRow.Known,
    online: Boolean,
): PcFactValue =
    when {
        row.trust == MoonlightTrustState.TRUST_LOST ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_needs_pairing), tone = StatusTone.MUTED)

        row.trust == MoonlightTrustState.NOT_PAIRED ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_not_paired), tone = StatusTone.MUTED)

        row.takenOver && !online ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_another_device_took_over), tone = StatusTone.WARNING)

        online ->
            onlineSessionValue(row.boundPadNames, maxOf(row.controllerCount, row.summary.boundSlotIds.size), row.maxSlots)

        else -> offlineSessionValue(row.summary.live)
    }

private fun bluetoothSessionDisplay(
    ui: BtRowUi,
    online: Boolean,
): PcFactValue =
    when {
        online && ui.summary.boundSlotIds.isNotEmpty() ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_one_pad_as_a_gamepad))

        online ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_bt_ready))

        ui.summary.live == LinkState.Saved ->
            PcFactValue(text = CardTextSpec.Text(R.string.dish_not_connected), tone = StatusTone.MUTED)

        else -> offlineSessionValue(ui.summary.live)
    }

internal fun onlineSessionValue(
    boundPadNames: List<String>,
    ownCount: Int,
    maxSlots: Int,
    otherSlots: Int = 0,
): PcFactValue {
    val total = ownCount + otherSlots
    return when {
        total <= 0 -> PcFactValue(text = CardTextSpec.Plural(R.plurals.dish_n_slots_free, quantity = maxSlots))
        ownCount <= 0 && otherSlots > 0 ->
            PcFactValue(
                text =
                    CardTextSpec.Plural(
                        resId = R.plurals.dish_n_of_n_n_elsewhere,
                        quantity = otherSlots,
                        intArg1 = total,
                        intArg2 = maxSlots,
                        intArg3 = otherSlots,
                    ),
                tone = if (total >= maxSlots) StatusTone.WARNING else null,
            )
        ownCount > 0 && otherSlots > 0 ->
            PcFactValue(
                text =
                    CardTextSpec.Plural(
                        resId = R.plurals.dish_n_of_n_n_yours_n_elsewhere,
                        quantity = total,
                        intArg1 = total,
                        intArg2 = maxSlots,
                        intArg3 = ownCount,
                        intArg4 = otherSlots,
                    ),
                tone = if (total >= maxSlots) StatusTone.WARNING else null,
            )
        ownCount == 1 && boundPadNames.isNotEmpty() ->
            PcFactValue(
                text =
                    CardTextSpec.Text(
                        resId = R.string.pc_session_n_of_m_one,
                        intArg1 = 1,
                        intArg2 = maxSlots,
                        stringArg = boundPadNames.first(),
                    ),
            )
        else ->
            PcFactValue(
                text =
                    CardTextSpec.Plural(
                        resId = R.plurals.dish_n_of_n_n_yours,
                        quantity = ownCount,
                        intArg1 = ownCount,
                        intArg2 = maxSlots,
                        intArg3 = ownCount,
                    ),
            )
    }
}

private fun offlineSessionValue(live: LinkState): PcFactValue =
    when (live) {
        LinkState.Found -> PcFactValue(text = CardTextSpec.Text(R.string.pc_session_not_paired), tone = StatusTone.MUTED)
        LinkState.Ready -> PcFactValue(text = CardTextSpec.Text(R.string.pc_session_paired_not_connected), tone = StatusTone.MUTED)
        LinkState.Connecting -> PcFactValue(text = CardTextSpec.Text(R.string.pc_session_reaching), tone = StatusTone.MUTED)
        LinkState.Unstable -> PcFactValue(text = CardTextSpec.Text(R.string.pc_session_retrying), tone = StatusTone.MUTED)
        LinkState.Stale -> PcFactValue(text = CardTextSpec.Text(R.string.pc_session_needs_pairing), tone = StatusTone.MUTED)
        LinkState.Saved, LinkState.Connected ->
            PcFactValue(text = CardTextSpec.Text(R.string.pc_session_offline_detail), tone = StatusTone.MUTED)
    }
