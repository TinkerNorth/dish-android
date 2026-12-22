// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.BindingBlocker
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.HostDestinationMeta

internal fun hostDestinationMetaMap(connUi: ConnectionsUiState): Map<String, HostDestinationMeta> =
    buildMap {
        connUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().forEach { row ->
            put(
                row.summary.id,
                HostDestinationMeta(
                    rttMs = row.rttMs,
                    usedSlots = row.summary.registeredSlotIds.size + row.otherSlots,
                    maxSlots = row.maxSlots,
                ),
            )
        }
        connUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().forEach { row ->
            put(
                row.summary.id,
                HostDestinationMeta(
                    rttMs = row.rttMs,
                    usedSlots = maxOf(row.controllerCount, row.summary.boundSlotIds.size),
                    maxSlots = row.maxSlots,
                ),
            )
        }
        connUi.bluetoothSummaries.forEach { summary ->
            put(
                summary.id,
                HostDestinationMeta(
                    rttMs = null,
                    usedSlots = if (summary.boundSlotIds.isNotEmpty()) 1 else 0,
                    maxSlots = 1,
                ),
            )
        }
    }

internal fun mapDestinationHosts(
    context: Context,
    state: ConfigUiState,
    hostMetaById: Map<String, HostDestinationMeta>,
): List<BindingHostOptionUi> =
    state.hosts.map { host ->
        val summary = state.connections.firstOrNull { it.id == host.id }
        val meta = hostMetaById[host.id]
        BindingHostOptionUi(
            id = host.id,
            label = host.label,
            kindLabel = context.getString(kindLabelRes(host.kind)),
            statusTone = destinationStatusTone(summary),
            statusLabel = destinationStatusLabel(context, host.kind, summary, meta?.rttMs),
            slotSummary = destinationSlotSummary(context, host.kind, summary, meta),
        )
    }

internal fun mapTypeOptions(
    state: ConfigUiState,
    lastUsed: Int?,
): List<BindingTypeOptionUi> =
    state.typeOptions.map { option ->
        BindingTypeOptionUi(
            id = option.id,
            label = option.label,
            lastUsedHere = option.id == lastUsed,
        )
    }

internal fun mapBindingBlocker(
    context: Context,
    blocker: BindingBlocker?,
): UnifiedBlockerUi? =
    when (blocker) {
        null -> null
        BindingBlocker.InputLost ->
            UnifiedBlockerUi(
                title = context.getString(R.string.binding_edge_input_lost_title),
                detail = context.getString(R.string.binding_gone_message),
            )
        is BindingBlocker.HostLost ->
            UnifiedBlockerUi(
                title = context.getString(R.string.binding_edge_host_lost_title),
                detail = context.getString(R.string.binding_edge_host_lost_detail, blocker.hostLabel),
                actionLabel = if (blocker.reconnecting) null else context.getString(R.string.binding_edge_action_reconnect),
            )
        BindingBlocker.HostUnsteady ->
            UnifiedBlockerUi(
                title = context.getString(R.string.pc_status_stopped_responding),
                detail = context.getString(R.string.dish_stopped_responding),
                actionLabel = context.getString(R.string.action_close),
                isUnsteady = true,
            )
    }
