// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.main.holdsPairing

internal fun partitionedPcCardsForPlatform(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String? = null,
    includeLiveTelemetry: Boolean = true,
    isTelevision: Boolean = false,
): PartitionedPcCards {
    val paired = mutableListOf<DishPcCardUi>()
    val found = mutableListOf<DishPcCardUi>()
    collectSatellitePcCards(context, state.satelliteRows, selectedId, includeLiveTelemetry, isTelevision, paired, found)
    collectMoonlightPcCards(context, state.moonlightRows, selectedId, includeLiveTelemetry, paired, found)
    if (!isTelevision) {
        collectBluetoothPcCards(context, state, selectedId, paired, found)
    }
    return PartitionedPcCards(paired = paired, found = found)
}

private fun collectSatellitePcCards(
    context: Context,
    rows: List<SatelliteRow>,
    selectedId: String?,
    includeLiveTelemetry: Boolean,
    isTelevision: Boolean,
    paired: MutableList<DishPcCardUi>,
    found: MutableList<DishPcCardUi>,
) {
    for (row in rows) {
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
                if (row.summary.live == LinkState.Found) found.add(card) else paired.add(card)
            }
            is SatelliteRow.Discovered ->
                found.add(
                    satelliteDiscoveredCardUi(
                        context = context,
                        server = row.server,
                        selected = satelliteConnectionIdFor(row.server) == selectedId,
                        awaitingApproval = row.awaitingApproval,
                    ),
                )
            is SatelliteRow.Empty -> Unit
        }
    }
}

private fun collectMoonlightPcCards(
    context: Context,
    rows: List<MoonlightRow>,
    selectedId: String?,
    includeLiveTelemetry: Boolean,
    paired: MutableList<DishPcCardUi>,
    found: MutableList<DishPcCardUi>,
) {
    for (row in rows) {
        when (row) {
            is MoonlightRow.Known -> {
                val card = moonlightKnownCardUi(context, row, row.summary.id == selectedId, includeLiveTelemetry)
                if (row.trust.holdsPairing()) paired.add(card) else found.add(card)
            }
            is MoonlightRow.Discovered ->
                found.add(moonlightDiscoveredCardUi(context, row.host, row.host.id == selectedId))
            is MoonlightRow.Empty -> Unit
        }
    }
}

private fun collectBluetoothPcCards(
    context: Context,
    state: ConnectionsUiState,
    selectedId: String?,
    paired: MutableList<DishPcCardUi>,
    found: MutableList<DishPcCardUi>,
) {
    for (bt in state.bluetoothSummaries) {
        val ui = BtRowUi(summary = bt, connectingLabel = null, secondaryIsForget = bt.id in state.rememberedBtIds)
        val card = bluetoothCardUi(context, ui, bt.id == selectedId)
        val pairedOrRemembered = bt.id in state.rememberedBtIds || bt.live != LinkState.Found
        if (pairedOrRemembered) paired.add(card) else found.add(card)
    }
}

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
    val policy = if (isTelevision) DishPlatformPolicy.Television else DishPlatformPolicy.Phone
    return when {
        satKnown != null ->
            satelliteDetailUiForPlatform(
                context = context,
                row = satKnown,
                padNames = state.padNames,
                fingerprint = fingerprint,
                canPinShortcut = policy.showsPinShortcut && canPinShortcut,
                policy = policy,
            )
        satDisc != null ->
            discoveredPcDetailUi(
                satelliteDiscoveredCardUi(
                    context = context,
                    server = satDisc.server,
                    awaitingApproval = satDisc.awaitingApproval,
                ),
            )
        moonKnown != null ->
            moonlightDetailUi(
                context = context,
                row = moonKnown,
                padNames = state.padNames,
                canPinShortcut = policy.showsPinShortcut && canPinShortcut,
            )
        moonDisc != null -> discoveredPcDetailUi(moonlightDiscoveredCardUi(context, moonDisc.host))
        policy.supportsBluetoothHosts && btSummary != null -> {
            val btUi = BtRowUi(btSummary, connectingLabel = null, secondaryIsForget = btSummary.id in state.rememberedBtIds)
            bluetoothDetailUi(context, btUi, state.padNames, canPinShortcut)
        }
        else -> null
    }
}

internal fun satelliteDetailUiForTv(
    context: Context,
    row: SatelliteRow.Known,
    fingerprint: String?,
    padNames: Map<String, String> = emptyMap(),
): PcDetailUi =
    satelliteDetailUiForPlatform(
        context = context,
        row = row,
        padNames = padNames,
        fingerprint = fingerprint,
        canPinShortcut = false,
        policy = DishPlatformPolicy.Television,
    )

internal fun satelliteDetailUiForPhone(
    context: Context,
    row: SatelliteRow.Known,
    padNames: Map<String, String>,
    fingerprint: String?,
    canPinShortcut: Boolean,
): PcDetailUi =
    satelliteDetailUiForPlatform(
        context = context,
        row = row,
        padNames = padNames,
        fingerprint = fingerprint,
        canPinShortcut = canPinShortcut,
        policy = DishPlatformPolicy.Phone,
    )

internal fun satelliteDetailUiForPlatform(
    context: Context,
    row: SatelliteRow.Known,
    padNames: Map<String, String>,
    fingerprint: String?,
    canPinShortcut: Boolean,
    policy: DishPlatformPolicy,
): PcDetailUi {
    val card = satelliteKnownCardUiForPlatform(context, row, isTelevision = policy.isTelevision)
    val display = mapSatelliteKnownCard(row)
    val online = row.summary.live == LinkState.Connected
    val liveTelemetry = online || row.summary.live == LinkState.Unstable
    val known = row.summary.live != LinkState.Found
    val registered = row.summary.registeredSlotIds
    val hasFreeSlot = row.maxSlots <= 0 || registered.size + row.otherSlots < row.maxSlots
    val controllers = boundControllerItems(context, row.summary.boundSlotIds, row.boundPadNames, padNames, row.maxSlots)
    val mouseAction = display.action?.takeIf { it.kind == PcActionKind.OPEN_MOUSE }
    val canMouse =
        !policy.isTelevision &&
            online &&
            row.mouseControlSupported &&
            (row.sessionScopedPointer || row.summary.boundSlotIds.isNotEmpty())
    val disabledReason =
        if (policy.isTelevision) null else mouseAction?.takeIf { !it.enabled }?.disabledReasonRes?.let(context::getString)
    val annotatedControllers = annotateWaitingControllers(context, controllers, registered)
    val canDisconnect = online || row.summary.live == LinkState.Unstable || row.summary.live == LinkState.Connecting
    return PcDetailUi(
        id = row.summary.id,
        name = card.name,
        kindLabel = card.kindLabel,
        address = card.address,
        status = card.status,
        sessionSummary = card.sessionFact.value,
        pointerSummary = if (policy.isTelevision) "" else card.pointerFact.value,
        ownSlots = registered.size,
        otherSlots = row.otherSlots,
        maxSlots = row.maxSlots,
        showSlotMeter = online && row.maxSlots > 0,
        boundControllerNames = row.boundPadNames,
        boundControllers = annotatedControllers,
        tofuFingerprint = fingerprint,
        identityChanged = row.identityChanged,
        canOpenMouse = canMouse,
        openMouseDisabledReason = disabledReason,
        primaryAction = card.primaryAction,
        canDisconnect = canDisconnect,
        canForget = true,
        canPinShortcut = policy.showsPinShortcut && canPinShortcut,
        canBindController = known && hasFreeSlot,
        canEditAddress = known,
        showLiveTelemetry = liveTelemetry,
    )
}

private fun annotateWaitingControllers(
    context: Context,
    controllers: List<PcBoundControllerUi>,
    registered: List<String>,
): List<PcBoundControllerUi> =
    if (registered.size == controllers.size) {
        controllers
    } else {
        controllers.map { item ->
            if (item.slotId in registered) item else item.copy(detail = context.getString(R.string.dish_waiting))
        }
    }
