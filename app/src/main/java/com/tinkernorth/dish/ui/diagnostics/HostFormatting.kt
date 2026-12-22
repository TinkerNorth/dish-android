// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.HostBackendState
import com.tinkernorth.dish.core.model.satelliteBackendState
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.dishProtocolCompatFor
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.ui.common.statusChipTextRes

internal fun Context.hostSections(
    host: HostDiag,
    nowMs: Long,
): HostSections =
    HostSections(
        link = hostLinkLines(host, nowMs),
        host =
            when (host.kind) {
                ConnectionKind.SATELLITE -> satelliteHostLines(host)
                ConnectionKind.MOONLIGHT -> moonlightHostLines(host)
                ConnectionKind.BLUETOOTH -> bluetoothHostLines(host)
            },
        network = hostNetworkLines(host),
    )

internal fun Context.hostLinkLines(
    host: HostDiag,
    nowMs: Long,
): List<String> {
    val lines = mutableListOf<String>()
    lines += diagKv(R.string.diagnostics_transport, kindLabel(host.kind))
    lines += diagKv(R.string.diagnostics_link, getString(statusChipTextRes(host.live)))
    if (host.detail.isNotBlank()) lines += host.detail
    host.sameSubnet?.let { lines += diagKv(R.string.diagnostics_same_network, diagYesNo(it)) }
    host.history?.let { history ->
        history.upSinceMs?.let { lines += diagKv(R.string.diagnostics_uptime, durationLabel(nowMs - it)) }
        lines += diagKv(R.string.diagnostics_connects, history.connects.toString())
        lines += diagKv(R.string.diagnostics_drops, history.drops.toString())
        history.lastDropAtMs?.let { lines += diagKv(R.string.diagnostics_last_drop, agoLabel(nowMs, it)) }
    }
    return lines
}

internal fun Context.satelliteHostLines(host: HostDiag): List<String> {
    val lines = mutableListOf<String>()
    val telemetry = host.telemetry
    if (telemetry == null) {
        lines += diagKv(R.string.diagnostics_host, getString(R.string.diagnostics_offline))
    } else {
        val backendState =
            satelliteBackendState(
                capabilitiesBackendUnavailable = host.features?.backendUnavailable == true,
                ackBackendAvailable = if (telemetry.epoch >= 0) telemetry.vigemAvailable else null,
                ackActiveControllers = telemetry.activeControllers,
            )
        lines += diagKv(R.string.diagnostics_vigem, getString(backendStateLabelRes(backendState)))
        val count = telemetry.activeControllers
        val max = host.satellite?.facts?.maxControllers
        val active =
            when {
                count < 0 -> getString(R.string.diagnostics_unknown)
                max == null -> count.toString()
                else -> getString(R.string.diagnostics_active_of_max, count, max)
            }
        val epoch = if (telemetry.epoch < 0) getString(R.string.diagnostics_unknown) else telemetry.epoch.toString()
        lines += diagKv(R.string.diagnostics_active_controllers, active)
        lines += diagKv(R.string.diagnostics_server_epoch, epoch)
    }
    host.serverVersion?.let { lines += diagKv(R.string.diagnostics_host_version, it) }
    host.features?.let { features ->
        if (features.protocolVersion > 0) lines += diagKv(R.string.diagnostics_host_protocol, protocolValue(features.protocolVersion))
        lines += diagKv(R.string.diagnostics_host_features, hostFeatureList(features))
    }
    val closeReason = host.satellite?.closeReason ?: -1
    if (closeReason >= 0) lines += diagKv(R.string.diagnostics_close_reason, closeReasonLabel(closeReason))
    return lines
}

private fun backendStateLabelRes(state: HostBackendState): Int =
    when (state) {
        HostBackendState.AVAILABLE -> R.string.diagnostics_available
        HostBackendState.IDLE -> R.string.diagnostics_idle
        HostBackendState.UNAVAILABLE -> R.string.diagnostics_unavailable
        HostBackendState.UNKNOWN -> R.string.diagnostics_unknown
    }

private fun Context.protocolValue(version: Int): String {
    val base = getString(R.string.diagnostics_protocol_value, version)
    val compat =
        when (dishProtocolCompatFor(version)) {
            DishProtocolCompat.CURRENT -> getString(R.string.diagnostics_protocol_current)
            DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE -> getString(R.string.chip_satellite_update_available)
            DishProtocolCompat.SATELLITE_UPDATE_REQUIRED -> getString(R.string.chip_satellite_update_required)
            DishProtocolCompat.APP_UPDATE_REQUIRED -> getString(R.string.chip_app_update_required)
            DishProtocolCompat.UNKNOWN -> null
        }
    return compat?.let { getString(R.string.diagnostics_joined, base, it) } ?: base
}

private fun Context.closeReasonLabel(reason: Int): String =
    when (reason) {
        SatelliteConnection.CLOSE_REASON_SHUTDOWN -> getString(R.string.diagnostics_close_shutdown)
        SatelliteConnection.CLOSE_REASON_KICKED -> getString(R.string.diagnostics_close_kicked)
        SatelliteConnection.CLOSE_REASON_REPLACED -> getString(R.string.diagnostics_close_replaced)
        else -> reason.toString()
    }

internal fun Context.moonlightHostLines(host: HostDiag): List<String> {
    val lines = mutableListOf<String>()
    val ml = host.moonlight
    lines += diagKv(R.string.diagnostics_session_state, moonlightStateLabel(ml?.state ?: MoonlightSessionState.Idle))
    ml?.facts?.let { facts ->
        if (facts.hostname.isNotBlank()) lines += diagKv(R.string.diagnostics_host_name, facts.hostname)
        facts.appVersion?.takeIf { it.isNotBlank() }?.let { lines += diagKv(R.string.diagnostics_host_app, it) }
        facts.gfeVersion?.takeIf { it.isNotBlank() }?.let { lines += diagKv(R.string.diagnostics_gfe_version, it) }
        val running = if (facts.currentGame != 0) facts.currentGame.toString() else getString(R.string.diagnostics_none)
        lines += diagKv(R.string.diagnostics_running_app, running)
    }
    ml?.pads?.values?.sortedBy { it.number }?.forEach { pad ->
        val sent = ml.reportsByNumber[pad.number] ?: 0L
        lines += diagKv(R.string.diagnostics_reports_sent, getString(R.string.diagnostics_pad_reports, pad.number, sent))
    }
    return lines
}

private fun Context.moonlightStateLabel(state: MoonlightSessionState): String =
    getString(
        when (state) {
            MoonlightSessionState.Idle -> R.string.diagnostics_ml_idle
            MoonlightSessionState.Launching -> R.string.diagnostics_ml_launching
            MoonlightSessionState.Live -> R.string.diagnostics_ml_live
            MoonlightSessionState.Dropped -> R.string.diagnostics_ml_dropped
            MoonlightSessionState.Ended -> R.string.diagnostics_ml_ended
        },
    )

internal fun Context.bluetoothHostLines(host: HostDiag): List<String> {
    val lines = mutableListOf<String>()
    val state = host.bluetooth?.state
    (state?.profileName ?: host.btProfile)?.let { lines += diagKv(R.string.diagnostics_host_profile, it) }
    lines += diagKv(R.string.diagnostics_host_connected_as, state?.connectedName ?: getString(R.string.diagnostics_none))
    lines += diagKv(R.string.diagnostics_reports_sent, (host.bluetooth?.reportsSent ?: 0L).toString())
    return lines
}

// The host card on the diagnostics overview: transport, link, the satellite's own facts, and
// one entry per bound slot.
internal fun Context.hostCardLines(host: HostDiag): List<String> {
    val lines = mutableListOf<String>()
    lines += diagKv(R.string.diagnostics_transport, kindLabel(host.kind))
    lines += diagKv(R.string.diagnostics_link, getString(statusChipTextRes(host.live)))
    if (host.kind == ConnectionKind.SATELLITE) lines += satelliteHostLines(host)
    host.slots.forEach { lines += hostSlotLines(host.kind, it, host.btProfile) }
    return lines
}
