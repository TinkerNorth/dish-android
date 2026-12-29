// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostLiveTelemetry
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.isSatelliteBackendUnavailable
import com.tinkernorth.dish.ui.main.resolveCardText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale

/**
 * Projects O(visible) per-host live status, session occupancy, and detail telemetry leaves
 * for [ConnectionsViewModel] without rebuilding [ConnectionsUiState].
 */
internal class ConnectionsTelemetryProjector(
    private val context: Context,
    private val hub: ConnectionCoordinator,
    private val hosts: ConnectionsHostSources,
    private val padNamesFlow: Flow<Map<String, String>>,
) {
    fun pcStatusTelemetryFor(connectionId: String): Flow<PcStatusTelemetry> =
        hosts.hostTelemetry
            .telemetryFor(connectionId)
            .map(::statusTelemetryOf)
            .distinctUntilChanged()

    fun pcSessionTelemetryFor(connectionId: String): Flow<PcSessionTelemetry> =
        combine(
            hosts.hostTelemetry.telemetryFor(connectionId),
            summaryFlowFor(connectionId),
            padNamesFlow,
            ::sessionTelemetryOf,
        ).distinctUntilChanged()

    fun pcDetailTelemetryFor(connectionId: String): Flow<PcLiveDetailTelemetry> =
        combine(
            hosts.hostTelemetry.telemetryFor(connectionId),
            summaryFlowFor(connectionId),
            hosts.hostFeatures.state
                .map { it[connectionId] }
                .distinctUntilChanged(),
            ::detailTelemetryOf,
        ).distinctUntilChanged()

    private fun summaryFlowFor(connectionId: String): Flow<ConnectionSummary?> =
        hub.connections
            .map { conns -> conns.firstOrNull { it.id == connectionId } }
            .distinctUntilChanged()

    private fun statusTelemetryOf(live: HostLiveTelemetry?): PcStatusTelemetry {
        val rtt = live?.rttMs
        return PcStatusTelemetry(
            rttMs = rtt,
            latencyText = rtt?.let { String.format(Locale.ROOT, "%d ms", it) },
        )
    }

    private fun sessionTelemetryOf(
        live: HostLiveTelemetry?,
        summary: ConnectionSummary?,
        padNames: Map<String, String>,
    ): PcSessionTelemetry {
        val kind = summary?.kind
        val online = summary?.live == LinkState.Connected
        val ownSlots = ownSlotsFor(kind, live, summary)
        val otherSlots = if (online && kind == ConnectionKind.SATELLITE) live?.otherSlots ?: 0 else 0
        val maxSlots = maxSlotsFor(kind, live)
        val showSlotMeter = online && maxSlots > 0 && kind != ConnectionKind.BLUETOOTH
        return PcSessionTelemetry(
            ownSlots = ownSlots,
            otherSlots = otherSlots,
            maxSlots = maxSlots,
            showSlotMeter = showSlotMeter,
            retryAtMs = live?.retryAtMs,
            occupancySummary = occupancySummaryFor(online, summary, padNames, ownSlots, maxSlots, otherSlots),
        )
    }

    private fun detailTelemetryOf(
        live: HostLiveTelemetry?,
        summary: ConnectionSummary?,
        features: HostFeatureSet?,
    ): PcLiveDetailTelemetry {
        val isLive = summary?.live == LinkState.Connected || summary?.live == LinkState.Unstable
        if (!isLive || summary.kind == ConnectionKind.BLUETOOTH) {
            return PcLiveDetailTelemetry(isLive = false)
        }
        val ownSlots = ownSlotsFor(summary.kind, live, summary)
        val otherSlots = if (summary.kind == ConnectionKind.SATELLITE) live?.otherSlots ?: 0 else 0
        val maxSlots = maxSlotsFor(summary.kind, live)
        val satConn = if (summary.kind == ConnectionKind.SATELLITE) hosts.satellite.get(summary.id) else null
        val protocolVersion =
            satConn
                ?.sessionFacts
                ?.value
                ?.protocolVersion
                ?.takeIf { it > 0 }
                ?: features?.protocolVersion?.takeIf { it > 0 }
        val backendAvailable =
            if (summary.kind == ConnectionKind.SATELLITE) {
                !isSatelliteBackendUnavailable(
                    capabilitiesBackendUnavailable = features?.backendUnavailable == true,
                    ackBackendAvailable = live?.ackBackendAvailable,
                    ackActiveControllers = live?.ackActiveControllers ?: 0,
                )
            } else {
                null
            }
        return PcLiveDetailTelemetry(
            isLive = true,
            rttMs = live?.rttMs,
            protocolVersion = protocolVersion,
            backendAvailable = backendAvailable,
            ownSlots = ownSlots,
            otherSlots = otherSlots,
            maxSlots = maxSlots,
        )
    }

    private fun ownSlotsFor(
        kind: ConnectionKind?,
        live: HostLiveTelemetry?,
        summary: ConnectionSummary?,
    ): Int =
        when (kind) {
            ConnectionKind.MOONLIGHT -> maxOf(live?.ownSlots ?: 0, summary?.boundSlotIds?.size ?: 0)
            ConnectionKind.SATELLITE, ConnectionKind.BLUETOOTH -> summary?.registeredSlotIds?.size ?: 0
            null -> live?.ownSlots ?: 0
        }

    private fun maxSlotsFor(
        kind: ConnectionKind?,
        live: HostLiveTelemetry?,
    ): Int =
        when (kind) {
            ConnectionKind.SATELLITE -> live?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_SLOTS
            ConnectionKind.MOONLIGHT -> live?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_MOONLIGHT_SLOTS
            ConnectionKind.BLUETOOTH -> 0
            null -> live?.maxSlots ?: 0
        }

    private fun occupancySummaryFor(
        online: Boolean,
        summary: ConnectionSummary?,
        padNames: Map<String, String>,
        ownSlots: Int,
        maxSlots: Int,
        otherSlots: Int,
    ): String? {
        if (!online || summary == null || summary.kind == ConnectionKind.BLUETOOTH) return null
        val boundPadNames = summary.registeredSlotIds.mapNotNull { padNames[it] }
        return onlineSessionValue(boundPadNames, ownSlots, maxSlots, otherSlots)
            .text
            ?.let { spec -> resolveCardText(context, spec) }
    }
}
