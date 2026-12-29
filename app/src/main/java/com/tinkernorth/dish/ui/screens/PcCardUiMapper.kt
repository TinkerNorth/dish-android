// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.PcActionDisplay
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.PcCardDisplay
import com.tinkernorth.dish.ui.connections.PcFactValue
import com.tinkernorth.dish.ui.connections.PcStatusDisplay
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapBluetoothHostCard
import com.tinkernorth.dish.ui.connections.mapMoonlightDiscoveredCard
import com.tinkernorth.dish.ui.connections.mapMoonlightKnownCard
import com.tinkernorth.dish.ui.connections.mapSatelliteDiscoveredCard
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.resolveCardText
import java.util.Locale

internal fun satelliteKnownCardUi(
    context: Context,
    row: SatelliteRow.Known,
    selected: Boolean = false,
    includeLiveTelemetry: Boolean = true,
): DishPcCardUi = satelliteKnownCardUiForPlatform(context, row, selected, includeLiveTelemetry, isTelevision = false)

internal fun satelliteKnownCardUiForPlatform(
    context: Context,
    row: SatelliteRow.Known,
    selected: Boolean = false,
    includeLiveTelemetry: Boolean = true,
    isTelevision: Boolean = false,
): DishPcCardUi {
    val policy = DishPlatformPolicy(isTelevision = isTelevision)
    val display = mapSatelliteKnownCard(row)
    val online = row.summary.live == LinkState.Connected
    val showSlotsAndPointer = policy.showsPcCardSlotsAndPointer
    val filteredAction =
        if (!showSlotsAndPointer && display.action?.kind == PcActionKind.OPEN_MOUSE) {
            null
        } else {
            display.action
        }
    val adjustedDisplay =
        if (filteredAction === display.action) display else display.copy(action = filteredAction)
    val base =
        pcCardUiFromDisplay(
            context = context,
            id = row.summary.id,
            display = adjustedDisplay,
            ownSlots = if (showSlotsAndPointer) row.summary.registeredSlotIds.size else 0,
            otherSlots = if (showSlotsAndPointer) row.otherSlots else 0,
            maxSlots = if (showSlotsAndPointer) row.maxSlots else 0,
            showSlotMeter = showSlotsAndPointer && online && row.maxSlots > 0,
            selected = selected,
            includeLiveTelemetry = includeLiveTelemetry,
        )
    return if (!showSlotsAndPointer && online) {
        base.copy(sessionFact = DishFactRowUi(label = "", value = ""))
    } else {
        base
    }
}

internal fun satelliteDiscoveredCardUi(
    context: Context,
    server: DiscoveredServer,
    selected: Boolean = false,
    awaitingApproval: Boolean = false,
): DishPcCardUi =
    pcCardUiFromDisplay(
        context = context,
        id = satelliteConnectionIdFor(server),
        display = mapSatelliteDiscoveredCard(server, awaitingApproval = awaitingApproval),
        selected = selected,
    )

internal fun moonlightKnownCardUi(
    context: Context,
    row: MoonlightRow.Known,
    selected: Boolean = false,
    includeLiveTelemetry: Boolean = true,
): DishPcCardUi {
    val display = mapMoonlightKnownCard(row)
    val online = row.summary.live == LinkState.Connected
    val own = maxOf(row.controllerCount, row.summary.boundSlotIds.size)
    return pcCardUiFromDisplay(
        context = context,
        id = row.summary.id,
        display = display,
        ownSlots = own,
        otherSlots = 0,
        maxSlots = row.maxSlots,
        showSlotMeter = online && row.maxSlots > 0,
        selected = selected,
        includeLiveTelemetry = includeLiveTelemetry,
    )
}

internal fun moonlightDiscoveredCardUi(
    context: Context,
    host: MoonlightHost,
    selected: Boolean = false,
): DishPcCardUi =
    pcCardUiFromDisplay(
        context = context,
        id = host.id,
        display = mapMoonlightDiscoveredCard(host),
        selected = selected,
    )

internal fun bluetoothCardUi(
    context: Context,
    ui: BtRowUi,
    selected: Boolean = false,
): DishPcCardUi =
    pcCardUiFromDisplay(
        context = context,
        id = ui.summary.id,
        display = mapBluetoothHostCard(ui),
        selected = selected,
    )

private fun pcCardUiFromDisplay(
    context: Context,
    id: String,
    display: PcCardDisplay,
    ownSlots: Int = 0,
    otherSlots: Int = 0,
    maxSlots: Int = 0,
    showSlotMeter: Boolean = false,
    selected: Boolean = false,
    includeLiveTelemetry: Boolean = true,
): DishPcCardUi =
    DishPcCardUi(
        id = id,
        name = display.name,
        kindLabel = context.getString(display.kindRes),
        glyphRes = display.glyphRes,
        address = display.address,
        status = pcStatusUiFrom(context, display.status, includeLiveTelemetry),
        sessionFact = pcFactRowFrom(context, context.getString(R.string.dish_session), display.session),
        pointerFact = pcFactRowFrom(context, context.getString(R.string.dish_pointer), display.pointer),
        ownSlots = ownSlots,
        otherSlots = otherSlots,
        maxSlots = maxSlots,
        showSlotMeter = showSlotMeter,
        primaryAction = display.action?.let { pcActionUiFrom(context, it) },
        selected = selected,
    )

private fun pcStatusUiFrom(
    context: Context,
    status: PcStatusDisplay,
    includeLiveTelemetry: Boolean = true,
): DishStatusUi =
    DishStatusUi(
        mark = status.mark.toDishMark(),
        tone = status.tone.toDishTone(),
        label = status.formatArg?.let { context.getString(status.stateRes, it) } ?: context.getString(status.stateRes),
        latencyText =
            if (includeLiveTelemetry) {
                status.latencyMs?.let { String.format(Locale.ROOT, "%d ms", it) }
            } else {
                null
            },
        showUpdateReady = status.showUpdateReady,
        updateReadyLabel = if (status.showUpdateReady) context.getString(R.string.dish_update_ready) else null,
        banded = status.banded,
    )

private fun pcFactRowFrom(
    context: Context,
    label: String,
    fact: PcFactValue,
): DishFactRowUi {
    val value =
        fact.rawText
            ?: fact.text?.let { resolveCardText(context, it) }
            ?: context.getString(R.string.dish_not_available)
    return DishFactRowUi(
        label = label,
        value = value,
        tone = fact.tone?.toDishTone() ?: DishTone.ON_SURFACE,
    )
}

private fun pcActionUiFrom(
    context: Context,
    action: PcActionDisplay,
): DishActionUi =
    DishActionUi(
        label = context.getString(action.labelRes),
        iconRes = action.iconRes,
        filled = action.emphasis == CardButtonEmphasis.FILLED,
        enabled = action.enabled,
        disabledReason = action.disabledReasonRes?.let(context::getString),
    )
