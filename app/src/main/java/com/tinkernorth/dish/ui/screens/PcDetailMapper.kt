// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState

internal fun controllerRowsFrom(state: MainUiState): List<ControllerRow> =
    state.slots.map { slot ->
        val compat = slot.boundConnectionId?.let { state.hostCompat[it] } ?: DishProtocolCompat.UNKNOWN
        ControllerRow(
            slot = slot,
            connections = state.connections,
            motionCap = state.motionCapabilities[slot.id] ?: SlotCapabilities.NONE,
            pointer = state.pointerBySlot[slot.id],
            pathCard = state.pathCards[slot.id],
            inputRates = state.inputRates[slot.id],
            screenPeakHz = state.screenPeakHz,
            hostCompat = compat,
            slotAssignment = state.slotAssignments[slot.id],
        )
    }

internal fun allPcCardsFrom(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String? = null,
): List<DishPcCardUi> =
    buildList {
        for (row in state.satelliteRows) {
            when (row) {
                is SatelliteRow.Known -> add(satelliteKnownCardUi(context, row, row.summary.id == selectedId))
                is SatelliteRow.Discovered ->
                    add(satelliteDiscoveredCardUi(context, row.server, satelliteConnectionIdFor(row.server) == selectedId))
                is SatelliteRow.Empty -> Unit
            }
        }
        for (row in state.moonlightRows) {
            when (row) {
                is MoonlightRow.Known -> add(moonlightKnownCardUi(context, row, row.summary.id == selectedId))
                is MoonlightRow.Discovered -> add(moonlightDiscoveredCardUi(context, row.host, row.host.id == selectedId))
                is MoonlightRow.Empty -> Unit
            }
        }
        for (bt in state.bluetoothSummaries) {
            val ui = BtRowUi(summary = bt, connectingLabel = null, secondaryIsForget = bt.id in state.rememberedBtIds)
            add(bluetoothCardUi(context, ui, bt.id == selectedId))
        }
    }

internal fun pcDetailUiFor(
    context: Context,
    state: ConnectionsUiState,
    connectionId: String,
    fingerprint: String? = null,
): PcDetailUi? {
    val satKnown = state.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val satDisc =
        state.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
            satelliteConnectionIdFor(it.server) == connectionId
        }
    val moonKnown = state.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val btSummary = state.bluetoothSummaries.firstOrNull { it.id == connectionId }
    return when {
        satKnown != null -> satelliteDetailUi(context, satKnown, fingerprint)
        satDisc != null -> discoveredSatelliteDetailUi(context, satDisc)
        moonKnown != null -> moonlightDetailUi(context, moonKnown)
        btSummary != null -> {
            val btUi = BtRowUi(btSummary, connectingLabel = null, secondaryIsForget = btSummary.id in state.rememberedBtIds)
            bluetoothDetailUi(context, btUi)
        }
        else -> null
    }
}

private fun satelliteDetailUi(
    context: Context,
    row: SatelliteRow.Known,
    fingerprint: String?,
): PcDetailUi {
    val card = satelliteKnownCardUi(context, row)
    val display = mapSatelliteKnownCard(row)
    val online = row.summary.live == LinkState.Connected
    val mouseAction = display.action?.takeIf { it.kind == PcActionKind.OPEN_MOUSE }
    val canMouse = online && row.mouseControlSupported && (row.sessionScopedPointer || row.summary.boundSlotIds.isNotEmpty())
    val disabledReason = mouseAction?.takeIf { !it.enabled }?.disabledReasonRes?.let(context::getString)
    return PcDetailUi(
        id = row.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = card.pointerFact.value,
        ownSlots = row.summary.boundSlotIds.size,
        otherSlots = row.otherSlots,
        maxSlots = row.maxSlots,
        showSlotMeter = online && row.maxSlots > 0,
        boundControllerNames = row.boundPadNames,
        tofuFingerprint = fingerprint,
        identityChanged = row.identityChanged,
        canOpenMouse = canMouse,
        openMouseDisabledReason = disabledReason,
        primaryAction = card.primaryAction,
        canDisconnect = online || row.summary.live == LinkState.Unstable || row.summary.live == LinkState.Connecting,
        canForget = true,
    )
}

private fun discoveredSatelliteDetailUi(
    context: Context,
    row: SatelliteRow.Discovered,
): PcDetailUi {
    val card = satelliteDiscoveredCardUi(context, row.server)
    return PcDetailUi(
        id = card.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = card.pointerFact.value,
        ownSlots = 0,
        otherSlots = 0,
        maxSlots = 0,
        showSlotMeter = false,
        boundControllerNames = emptyList(),
        primaryAction = card.primaryAction,
        canDisconnect = false,
        canForget = false,
    )
}

private fun moonlightDetailUi(
    context: Context,
    row: MoonlightRow.Known,
): PcDetailUi {
    val card = moonlightKnownCardUi(context, row)
    val online = row.summary.live == LinkState.Connected
    return PcDetailUi(
        id = row.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = card.pointerFact.value,
        ownSlots = maxOf(row.controllerCount, row.summary.boundSlotIds.size),
        otherSlots = 0,
        maxSlots = row.maxSlots,
        showSlotMeter = online && row.maxSlots > 0,
        boundControllerNames = row.boundPadNames,
        primaryAction = card.primaryAction,
        canDisconnect = online,
        canForget = true,
    )
}

private fun bluetoothDetailUi(
    context: Context,
    ui: BtRowUi,
): PcDetailUi {
    val card = bluetoothCardUi(context, ui)
    return PcDetailUi(
        id = ui.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = card.pointerFact.value,
        ownSlots = ui.summary.boundSlotIds.size,
        otherSlots = 0,
        maxSlots = 1,
        showSlotMeter = false,
        boundControllerNames = listOfNotNull(ui.boundPadName),
        primaryAction = card.primaryAction,
        canDisconnect = ui.summary.live == LinkState.Connected,
        canForget = ui.secondaryIsForget,
    )
}

internal fun showNoControllersEmptyFor(state: MainUiState): Boolean =
    state.physicalSlots.isEmpty() && state.virtualSlot.boundConnectionId == null
