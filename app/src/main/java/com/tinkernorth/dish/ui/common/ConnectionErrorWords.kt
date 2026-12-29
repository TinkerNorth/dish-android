// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.moonlight.moonlightEndpoint
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.moonlight.MoonlightError
import com.tinkernorth.dish.ui.main.StringLookup

/** How a connection error reads: a title that takes the satellite's name as its one argument, and the body. */
internal data class ConnectionErrorWords(
    @StringRes val title: Int,
    val body: String,
)

internal fun connectionErrorWords(
    error: ConnectionError,
    strings: StringLookup,
): ConnectionErrorWords =
    when (error) {
        ConnectionError.ServerUnreachable ->
            ConnectionErrorWords(R.string.notif_server_unreachable_title, strings.format(R.string.conn_error_server_unreachable))
        ConnectionError.ServerBusy ->
            ConnectionErrorWords(R.string.conn_error_title_server_busy, strings.format(R.string.conn_error_server_busy))
        ConnectionError.RepairNeeded ->
            ConnectionErrorWords(R.string.conn_error_title_repair_needed, strings.format(R.string.conn_error_repair_needed))
        ConnectionError.IdentityChanged ->
            ConnectionErrorWords(R.string.conn_error_title_identity_changed, strings.format(R.string.conn_error_identity_changed))
        ConnectionError.WireFailed ->
            ConnectionErrorWords(R.string.conn_error_title_wire_failed, strings.format(R.string.conn_error_wire_failed))
        ConnectionError.Ipv6Unsupported ->
            ConnectionErrorWords(R.string.conn_error_title_ipv6_unsupported, strings.format(R.string.conn_error_ipv6_unsupported))
        ConnectionError.AddressAlreadyInUse ->
            ConnectionErrorWords(
                R.string.conn_error_title_address_already_in_use,
                strings.format(R.string.conn_error_address_already_in_use),
            )
        ConnectionError.SatelliteUpdateRequired ->
            ConnectionErrorWords(
                R.string.conn_error_title_satellite_update_required,
                strings.format(R.string.conn_error_satellite_update_required),
            )
        ConnectionError.AppUpdateRequired ->
            ConnectionErrorWords(R.string.conn_error_title_app_update_required, strings.format(R.string.conn_error_app_update_required))
        ConnectionError.ApprovalDeclined ->
            ConnectionErrorWords(R.string.conn_error_title_approval_declined, strings.format(R.string.conn_error_approval_declined))
        ConnectionError.ApprovalTimedOut ->
            ConnectionErrorWords(R.string.conn_error_title_approval_timed_out, strings.format(R.string.conn_error_approval_timed_out))
        ConnectionError.PairingWindowClosed ->
            ConnectionErrorWords(
                R.string.conn_error_title_pairing_window_closed,
                strings.format(R.string.conn_error_pairing_window_closed),
            )
        ConnectionError.PairingFailed,
        is ConnectionError.PairingRefused,
        is ConnectionError.PairingRateLimited,
        -> pairingErrorWords(error, strings)
        ConnectionError.SessionFailed ->
            ConnectionErrorWords(R.string.conn_error_title_session_failed, strings.format(R.string.conn_error_session_failed))
        is ConnectionError.SessionRefused ->
            ConnectionErrorWords(
                R.string.conn_error_title_session_failed,
                strings.format(R.string.conn_error_session_refused, error.reason),
            )
        is ConnectionError.ApplyFailed ->
            ConnectionErrorWords(
                R.string.conn_error_title_apply_failed,
                strings.format(R.string.conn_error_apply_failed, error.serverName, error.failures),
            )
    }

private fun pairingErrorWords(
    error: ConnectionError,
    strings: StringLookup,
): ConnectionErrorWords =
    when (error) {
        is ConnectionError.PairingRefused ->
            ConnectionErrorWords(
                R.string.conn_error_title_pairing_failed,
                strings.format(R.string.conn_error_pairing_refused, error.reason),
            )
        is ConnectionError.PairingRateLimited ->
            ConnectionErrorWords(
                R.string.conn_error_title_pairing_failed,
                error.retryAfterSec?.let { strings.format(R.string.conn_error_pairing_rate_limited_d, it.toString()) }
                    ?: strings.format(R.string.conn_error_pairing_rate_limited),
            )
        else -> ConnectionErrorWords(R.string.conn_error_title_pairing_failed, strings.format(R.string.conn_error_pairing_failed))
    }

internal fun moonlightErrorText(
    error: MoonlightError,
    strings: StringLookup,
): String =
    when (error) {
        is MoonlightError.NoHostAnswered ->
            strings.format(R.string.ml_error_no_host_answered, moonlightEndpoint(error.address, error.httpPort))
        is MoonlightError.AddressAlreadyInUse -> strings.format(R.string.conn_error_address_already_in_use)
        is MoonlightError.NoAppsAvailable -> strings.format(R.string.ml_error_no_apps, error.hostName)
        is MoonlightError.AppRemoved -> strings.format(R.string.ml_error_app_removed, error.appName, error.hostName)
    }

internal fun appCloseRequestedText(
    hostName: String,
    strings: StringLookup,
): String = strings.format(R.string.ml_notice_app_close_requested, hostName)
