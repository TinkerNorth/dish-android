// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.DishDeepLink

internal fun MainShellController.openPcFromPairRelay(connectionsUi: ConnectionsUiState) {
    val relay = state.value.pendingPairRelay ?: return
    navViewModel.update { it.copy(pendingPairRelay = null) }
    val wantMoonlight = relay.protocol.equals("moonlight", ignoreCase = true)
    val matchId = findConnectionIdForPairRelay(relay, connectionsUi, wantMoonlight)
    if (matchId != null) {
        val discoveredSat =
            connectionsUi.satelliteRows
                .filterIsInstance<SatelliteRow.Discovered>()
                .firstOrNull { satelliteConnectionIdFor(it.server) == matchId }
        if (discoveredSat != null) {
            navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
            openPairing(discoveredSat.server)
        } else {
            handle(ShellIntent.SelectConnection(matchId))
        }
        return
    }
    val hostText = relay.host.orEmpty()
    if (hostText.isNotBlank()) {
        openAddAddressPrefilled(
            DishDeepLink.CustomConnection(
                kind = if (wantMoonlight) AddHostTargetKind.MOONLIGHT else AddHostTargetKind.SATELLITE,
                host = hostText,
            ),
        )
    } else {
        navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
    }
}

internal fun MainShellController.copyPairRelayCode() {
    val relay = state.value.pendingPairRelay ?: return
    val clipboard = deps.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Dish pairing code", relay.pin))
    hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.dish_tv_pair_code_copied))
}

private fun findConnectionIdForPairRelay(
    relay: DishDeepLink.PairRelay,
    connectionsUi: ConnectionsUiState,
    wantMoonlight: Boolean,
): String? {
    val hostPrefix =
        relay.host
            ?.substringBefore(':')
            ?.trim()
            .orEmpty()
    val name = relay.pcName?.trim().orEmpty()
    val satelliteMatch = if (!wantMoonlight) findSatellitePairRelayMatch(connectionsUi, hostPrefix, name) else null
    return satelliteMatch ?: findMoonlightPairRelayMatch(connectionsUi, hostPrefix, name)
}

private fun findSatellitePairRelayMatch(
    connectionsUi: ConnectionsUiState,
    hostPrefix: String,
    name: String,
): String? {
    val known =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { row ->
            matchesRelayHostOrName(row.summary.detail, row.summary.label, hostPrefix, name, prefixMatch = true)
        }
    if (known != null) return known.summary.id
    val disc =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull { row ->
            matchesRelayHostOrName(row.server.ip, row.server.name, hostPrefix, name, prefixMatch = false)
        }
    return disc?.let { satelliteConnectionIdFor(it.server) }
}

private fun findMoonlightPairRelayMatch(
    connectionsUi: ConnectionsUiState,
    hostPrefix: String,
    name: String,
): String? {
    val known =
        connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { row ->
            matchesRelayHostOrName(row.summary.detail, row.summary.label, hostPrefix, name, prefixMatch = true)
        }
    if (known != null) return known.summary.id
    val disc =
        connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { row ->
            matchesRelayHostOrName(row.host.address, row.host.name, hostPrefix, name, prefixMatch = false)
        }
    return disc?.host?.id
}

private fun matchesRelayHostOrName(
    addressField: String,
    labelField: String,
    hostPrefix: String,
    name: String,
    prefixMatch: Boolean,
): Boolean {
    val hostMatch =
        hostPrefix.isNotEmpty() &&
            if (prefixMatch) {
                addressField.startsWith(hostPrefix, ignoreCase = true)
            } else {
                addressField.equals(hostPrefix, ignoreCase = true)
            }
    return hostMatch || (name.isNotEmpty() && labelField.equals(name, ignoreCase = true))
}
