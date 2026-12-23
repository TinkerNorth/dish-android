// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.Build
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_CELLULAR
import com.tinkernorth.dish.ui.connections.BLOCKER_NETWORK_NONE
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishTone

@Immutable
data class ConnectionBlockerUi(
    val id: String,
    val title: String,
    val body: String,
    val actionLabel: String,
    val tone: DishTone = DishTone.WARNING,
)

@Immutable
data class ConnectionsScreenUi(
    val pairedCards: List<DishPcCardUi> = emptyList(),
    val foundCards: List<DishPcCardUi> = emptyList(),
    val blockers: List<ConnectionBlockerUi> = emptyList(),
    val scanning: Boolean = false,
    val selectedConnectionId: String? = null,
    val manualScanning: Boolean = false,
    val localNetworkNeedsPermission: Boolean = false,
    val localNetworkDenied: Boolean = false,
    val supportsBluetoothHost: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
) {
    val hasAnyCards: Boolean get() = pairedCards.isNotEmpty() || foundCards.isNotEmpty()
}

internal enum class ConnectionsBodySectionKind {
    EMPTY,
    PAIRED_HEADER,
    PAIRED_CARDS,
    FOUND_HEADER,
    FOUND_CARDS,
}

@Immutable
internal data class ConnectionsHeaderActionsUi(
    val showCustomConnection: Boolean = true,
    val showPairBluetooth: Boolean,
    val showScanAgain: Boolean = true,
    val scanEnabled: Boolean,
    val scanningInProgress: Boolean,
)

internal fun connectionsHeaderActionsFor(ui: ConnectionsScreenUi): ConnectionsHeaderActionsUi {
    val refreshing = connectionsPullRefreshIndicatorActive(ui)
    return ConnectionsHeaderActionsUi(
        showCustomConnection = true,
        showPairBluetooth = ui.supportsBluetoothHost,
        showScanAgain = true,
        scanEnabled = !refreshing,
        scanningInProgress = refreshing,
    )
}

internal fun connectionsCanPullToRefresh(ui: ConnectionsScreenUi): Boolean = !isDiscoveryBlocked(ui)

internal fun connectionsPullRefreshIndicatorActive(ui: ConnectionsScreenUi): Boolean = connectionsCanPullToRefresh(ui) && ui.manualScanning

internal fun connectionsScanActive(ui: ConnectionsScreenUi): Boolean = (ui.scanning || ui.manualScanning) && !isDiscoveryBlocked(ui)

internal fun connectionsBodySectionOrder(ui: ConnectionsScreenUi): List<ConnectionsBodySectionKind> {
    val discoveryBlocked = isDiscoveryBlocked(ui)
    val activeScan = connectionsScanActive(ui)
    if (!ui.hasAnyCards) {
        return if (ui.localNetworkNeedsPermission) emptyList() else listOf(ConnectionsBodySectionKind.EMPTY)
    }
    return buildPopulatedBodySections(ui = ui, discoveryBlocked = discoveryBlocked, activeScan = activeScan)
}

internal fun hasNetworkConnectivityBlocker(blockers: List<ConnectionBlockerUi>): Boolean =
    blockers.any { it.id == BLOCKER_NETWORK_NONE || it.id == BLOCKER_NETWORK_CELLULAR }

private fun isDiscoveryBlocked(ui: ConnectionsScreenUi): Boolean =
    ui.localNetworkNeedsPermission ||
        ui.localNetworkDenied ||
        hasNetworkConnectivityBlocker(ui.blockers)

private fun buildPopulatedBodySections(
    ui: ConnectionsScreenUi,
    discoveryBlocked: Boolean,
    activeScan: Boolean,
): List<ConnectionsBodySectionKind> =
    buildList {
        if (ui.pairedCards.isNotEmpty()) {
            add(ConnectionsBodySectionKind.PAIRED_HEADER)
            add(ConnectionsBodySectionKind.PAIRED_CARDS)
        }
        val showIdleFoundLine = ui.pairedCards.isNotEmpty() && ui.foundCards.isEmpty() && !activeScan && !discoveryBlocked
        if (ui.foundCards.isNotEmpty() || showIdleFoundLine) {
            add(ConnectionsBodySectionKind.FOUND_HEADER)
        }
        if (ui.foundCards.isNotEmpty()) add(ConnectionsBodySectionKind.FOUND_CARDS)
    }
