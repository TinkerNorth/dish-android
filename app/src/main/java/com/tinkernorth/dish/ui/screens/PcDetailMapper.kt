// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.holdsPairing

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

@Immutable
internal data class PartitionedPcCards(
    val paired: List<DishPcCardUi>,
    val found: List<DishPcCardUi>,
)

internal fun partitionedPcCardsFrom(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String? = null,
    includeLiveTelemetry: Boolean = true,
): PartitionedPcCards = partitionedPcCardsForPlatform(context, state, selectedId, includeLiveTelemetry, isTelevision = false)

internal fun allPcCardsFrom(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String? = null,
    includeLiveTelemetry: Boolean = true,
): List<DishPcCardUi> {
    val partitioned = partitionedPcCardsFrom(context, state, selectedId, includeLiveTelemetry)
    return partitioned.paired + partitioned.found
}

internal fun pcDetailUiFor(
    context: Context,
    state: ConnectionsUiState,
    connectionId: String,
    fingerprint: String? = null,
    canPinShortcut: Boolean = false,
): PcDetailUi? = pcDetailUiForPlatform(context, state, connectionId, fingerprint, canPinShortcut, isTelevision = false)

internal fun discoveredPcDetailUi(card: DishPcCardUi): PcDetailUi =
    PcDetailUi(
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

internal fun satelliteDetailUi(
    context: Context,
    row: SatelliteRow.Known,
    padNames: Map<String, String>,
    fingerprint: String?,
    canPinShortcut: Boolean,
): PcDetailUi = satelliteDetailUiForPhone(context, row, padNames, fingerprint, canPinShortcut)

internal fun moonlightDetailUi(
    context: Context,
    row: MoonlightRow.Known,
    padNames: Map<String, String>,
    canPinShortcut: Boolean,
): PcDetailUi {
    val card = moonlightKnownCardUi(context, row)
    val online = row.summary.live == LinkState.Connected
    val liveTelemetry = online || row.summary.live == LinkState.Unstable
    val usedSlots = maxOf(row.controllerCount, row.summary.boundSlotIds.size)
    val hasFreeSlot = row.maxSlots <= 0 || usedSlots < row.maxSlots
    return PcDetailUi(
        id = row.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = card.pointerFact.value,
        ownSlots = usedSlots,
        otherSlots = 0,
        maxSlots = row.maxSlots,
        showSlotMeter = online && row.maxSlots > 0,
        boundControllerNames = row.boundPadNames,
        boundControllers = boundControllerItems(context, row.summary.boundSlotIds, row.boundPadNames, padNames, row.maxSlots),
        primaryAction = card.primaryAction,
        canDisconnect = online,
        canForget = true,
        canPinShortcut = canPinShortcut,
        canBindController = row.trust.holdsPairing() && hasFreeSlot,
        canEditAddress = true,
        showLiveTelemetry = liveTelemetry,
        canOpenLibrary = row.trust.holdsPairing(),
        canConfigureStreamQuality = row.trust.holdsPairing(),
    )
}

internal fun bluetoothDetailUi(
    context: Context,
    ui: BtRowUi,
    padNames: Map<String, String>,
    canPinShortcut: Boolean,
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
        boundControllers =
            boundControllerItems(
                context = context,
                boundSlotIds = ui.summary.boundSlotIds,
                fallbackNames = listOfNotNull(ui.boundPadName),
                padNames = padNames,
                maxSlots = 0,
            ),
        primaryAction = card.primaryAction,
        canDisconnect = ui.summary.live == LinkState.Connected || ui.summary.live == LinkState.Connecting,
        disconnectLabelRes =
            if (ui.summary.live == LinkState.Connecting) {
                R.string.dish_cancel
            } else {
                R.string.dish_disconnect
            },
        canForget = ui.secondaryIsForget,
        canPinShortcut = ui.secondaryIsForget && canPinShortcut,
        canBindController = (ui.secondaryIsForget || ui.summary.live == LinkState.Connected) && ui.summary.boundSlotIds.isEmpty(),
        canEditAddress = false,
        showLiveTelemetry = false,
    )
}

internal fun boundControllerItems(
    context: Context,
    boundSlotIds: List<String>,
    fallbackNames: List<String>,
    padNames: Map<String, String>,
    maxSlots: Int,
): List<PcBoundControllerUi> =
    boundSlotIds.mapIndexed { index, slotId ->
        val name =
            padNames[slotId]
                ?: fallbackNames.getOrNull(index)
                ?: context.getString(R.string.dish_controller)
        val detail =
            if (maxSlots > 0) {
                context.getString(R.string.dish_slot_n_of_n, index + 1, maxSlots)
            } else {
                ""
            }
        PcBoundControllerUi(slotId = slotId, name = name, detail = detail)
    }

internal fun showNoControllersEmptyFor(state: MainUiState): Boolean =
    state.physicalSlots.isEmpty() && state.virtualSlot.boundConnectionId == null
