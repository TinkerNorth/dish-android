// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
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
) {
    val hasAnyCards: Boolean get() = pairedCards.isNotEmpty() || foundCards.isNotEmpty()
}

internal enum class ConnectionsBodySectionKind {
    EMPTY,
    PAIRED_CARDS,
    FOUND_HEADER,
    FOUND_CARDS,
}

internal fun connectionsHeaderShowsDiscoveryActions(ui: ConnectionsScreenUi): Boolean = ui.hasAnyCards

internal fun connectionsBodySectionOrder(ui: ConnectionsScreenUi): List<ConnectionsBodySectionKind> {
    val activeScan = (ui.scanning || ui.manualScanning) && !ui.localNetworkNeedsPermission
    if (!ui.hasAnyCards) {
        return if (ui.localNetworkNeedsPermission) emptyList() else listOf(ConnectionsBodySectionKind.EMPTY)
    }
    return buildList {
        if (ui.pairedCards.isNotEmpty()) add(ConnectionsBodySectionKind.PAIRED_CARDS)
        if (activeScan || ui.foundCards.isNotEmpty()) add(ConnectionsBodySectionKind.FOUND_HEADER)
        if (ui.foundCards.isNotEmpty()) add(ConnectionsBodySectionKind.FOUND_CARDS)
    }
}
