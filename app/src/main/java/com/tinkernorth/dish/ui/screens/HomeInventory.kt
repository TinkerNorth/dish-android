// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.isBindingStreaming
import com.tinkernorth.dish.ui.main.isPathUnreadable

internal fun availableControllerRows(rows: List<ControllerRow>): List<ControllerRow> =
    rows
        .filter { it.slot.inputType == SlotInputType.PHYSICAL && it.slot.boundConnectionId == null }
        .sortedBy { it.slot.isDisconnecting }

internal fun availableConnectionCards(
    context: Context,
    state: ConnectionsUiState,
    rowsById: Map<String, ControllerRow>,
    excludeIds: Set<String> = emptySet(),
): DishList<DishPcCardUi> {
    val summaries =
        state.satelliteRows.filterIsInstance<SatelliteRow.Known>().map { it.summary } +
            state.moonlightRows.filterIsInstance<MoonlightRow.Known>().map { it.summary } +
            state.bluetoothSummaries
    val byId = summaries.associateBy { it.id }
    val ranks = summaries.associate { it.id to connectionRank(it, rowsById) }
    val capacities = hostDestinationMetaMap(state)
    val paired = partitionedPcCardsFrom(context, state, includeLiveTelemetry = false).paired
    return paired
        .filter { card ->
            if (card.id in excludeIds) return@filter false
            val summary = byId.getValue(card.id)
            val capacity = capacities.getValue(card.id)
            val full = capacity.maxSlots > 0 && capacity.usedSlots >= capacity.maxSlots
            summary.live != LinkState.Connected || !full
        }.sortedByDescending { card -> ranks.getValue(card.id) }
        .toDishList()
}

private fun connectionRank(
    summary: ConnectionSummary,
    rowsById: Map<String, ControllerRow>,
): Int =
    when (summary.live) {
        LinkState.Connected ->
            summary.registeredSlotIds.count { id ->
                val row = rowsById[id] ?: return@count false
                row.slot.boundConnectionId == summary.id &&
                    !row.slot.isDisconnecting &&
                    !isPathUnreadable(row.pathCard) &&
                    isBindingStreaming(row.slot, summary, row.slotAssignment)
            }
        LinkState.Ready -> 0
        LinkState.Saved, LinkState.Unstable, LinkState.Found, LinkState.Stale, LinkState.Connecting -> -1
    }
