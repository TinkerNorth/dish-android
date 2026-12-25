// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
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

internal fun partitionedPcCardsForPlatform(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String? = null,
    includeLiveTelemetry: Boolean = true,
    isTelevision: Boolean = false,
): PartitionedPcCards {
    val pairedOrKnown = mutableListOf<DishPcCardUi>()
    val discoveredOrUnpaired = mutableListOf<DishPcCardUi>()
    for (row in state.satelliteRows) {
        when (row) {
            is SatelliteRow.Known -> {
                val card =
                    satelliteKnownCardUiForPlatform(
                        context = context,
                        row = row,
                        selected = row.summary.id == selectedId,
                        includeLiveTelemetry = includeLiveTelemetry,
                        isTelevision = isTelevision,
                    )
                if (row.summary.live == LinkState.Found) discoveredOrUnpaired.add(card) else pairedOrKnown.add(card)
            }
            is SatelliteRow.Discovered ->
                discoveredOrUnpaired.add(satelliteDiscoveredCardUi(context, row.server, satelliteConnectionIdFor(row.server) == selectedId))
            is SatelliteRow.Empty -> Unit
        }
    }
    if (!isTelevision) {
        for (row in state.moonlightRows) {
            when (row) {
                is MoonlightRow.Known -> {
                    val card = moonlightKnownCardUi(context, row, row.summary.id == selectedId, includeLiveTelemetry)
                    if (row.trust.holdsPairing()) pairedOrKnown.add(card) else discoveredOrUnpaired.add(card)
                }
                is MoonlightRow.Discovered ->
                    discoveredOrUnpaired.add(moonlightDiscoveredCardUi(context, row.host, row.host.id == selectedId))
                is MoonlightRow.Empty -> Unit
            }
        }
        for (bt in state.bluetoothSummaries) {
            val ui = BtRowUi(summary = bt, connectingLabel = null, secondaryIsForget = bt.id in state.rememberedBtIds)
            val card = bluetoothCardUi(context, ui, bt.id == selectedId)
            val pairedOrRemembered = bt.id in state.rememberedBtIds || bt.live != LinkState.Found
            if (pairedOrRemembered) pairedOrKnown.add(card) else discoveredOrUnpaired.add(card)
        }
    }
    return PartitionedPcCards(paired = pairedOrKnown, found = discoveredOrUnpaired)
}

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

internal fun pcDetailUiForPlatform(
    context: Context,
    state: ConnectionsUiState,
    connectionId: String,
    fingerprint: String? = null,
    canPinShortcut: Boolean = false,
    isTelevision: Boolean = false,
): PcDetailUi? {
    val satKnown = state.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
    val satDisc =
        state.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
            satelliteConnectionIdFor(it.server) == connectionId
        }
    val moonKnown = state.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
    val moonDisc = state.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
    val btSummary = state.bluetoothSummaries.firstOrNull { it.id == connectionId }
    return when {
        satKnown != null ->
            if (isTelevision) {
                satelliteDetailUiForPlatform(context, satKnown, state.padNames, fingerprint, canPinShortcut, isTelevision = true)
            } else {
                satelliteDetailUi(context, satKnown, state.padNames, fingerprint, canPinShortcut)
            }
        satDisc != null -> discoveredPcDetailUi(satelliteDiscoveredCardUi(context, satDisc.server))
        !isTelevision && moonKnown != null -> moonlightDetailUi(context, moonKnown, state.padNames, canPinShortcut)
        !isTelevision && moonDisc != null -> discoveredPcDetailUi(moonlightDiscoveredCardUi(context, moonDisc.host))
        !isTelevision && btSummary != null -> {
            val btUi = BtRowUi(btSummary, connectingLabel = null, secondaryIsForget = btSummary.id in state.rememberedBtIds)
            bluetoothDetailUi(context, btUi, state.padNames, canPinShortcut)
        }
        else -> null
    }
}

private fun discoveredPcDetailUi(card: DishPcCardUi): PcDetailUi =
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

private fun satelliteDetailUi(
    context: Context,
    row: SatelliteRow.Known,
    padNames: Map<String, String>,
    fingerprint: String?,
    canPinShortcut: Boolean,
): PcDetailUi = satelliteDetailUiForPlatform(context, row, padNames, fingerprint, canPinShortcut, isTelevision = false)

private fun satelliteDetailUiForPlatform(
    context: Context,
    row: SatelliteRow.Known,
    padNames: Map<String, String>,
    fingerprint: String?,
    canPinShortcut: Boolean,
    isTelevision: Boolean,
): PcDetailUi {
    val card = satelliteKnownCardUiForPlatform(context, row, isTelevision = isTelevision)
    val display = mapSatelliteKnownCard(row)
    val online = row.summary.live == LinkState.Connected
    val liveTelemetry = online || row.summary.live == LinkState.Unstable
    val known = row.summary.live != LinkState.Found
    val registered = row.summary.registeredSlotIds
    val hasFreeSlot = row.maxSlots <= 0 || registered.size + row.otherSlots < row.maxSlots
    val controllers =
        if (isTelevision) {
            emptyList()
        } else {
            boundControllerItems(context, row.summary.boundSlotIds, row.boundPadNames, padNames, row.maxSlots)
        }
    val mouseAction = if (isTelevision) null else display.action?.takeIf { it.kind == PcActionKind.OPEN_MOUSE }
    val canMouse =
        !isTelevision &&
            online &&
            row.mouseControlSupported &&
            (row.sessionScopedPointer || row.summary.boundSlotIds.isNotEmpty())
    val disabledReason = mouseAction?.takeIf { !it.enabled }?.disabledReasonRes?.let(context::getString)
    return PcDetailUi(
        id = row.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = if (isTelevision) "" else card.pointerFact.value,
        ownSlots = if (isTelevision) 0 else registered.size,
        otherSlots = if (isTelevision) 0 else row.otherSlots,
        maxSlots = if (isTelevision) 0 else row.maxSlots,
        showSlotMeter = !isTelevision && online && row.maxSlots > 0,
        boundControllerNames = if (isTelevision) emptyList() else row.boundPadNames,
        boundControllers =
            if (isTelevision || registered.size == controllers.size) {
                controllers
            } else {
                controllers.map { item ->
                    if (item.slotId in registered) item else item.copy(detail = context.getString(R.string.dish_waiting))
                }
            },
        tofuFingerprint = fingerprint,
        identityChanged = row.identityChanged,
        canOpenMouse = canMouse,
        openMouseDisabledReason = disabledReason,
        primaryAction = card.primaryAction,
        canDisconnect = online || row.summary.live == LinkState.Unstable || row.summary.live == LinkState.Connecting,
        canForget = true,
        canPinShortcut = !isTelevision && canPinShortcut,
        canBindController = !isTelevision && known && hasFreeSlot,
        canEditAddress = known,
        showLiveTelemetry = liveTelemetry,
    )
}

private fun moonlightDetailUi(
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
    )
}

private fun bluetoothDetailUi(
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

private fun boundControllerItems(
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
