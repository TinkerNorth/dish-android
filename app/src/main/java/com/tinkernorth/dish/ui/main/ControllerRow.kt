// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.inputrate.SlotInputRates

const val DEFAULT_SATELLITE_MAX_SLOTS = 16
const val DEFAULT_MOONLIGHT_MAX_SLOTS = 4

@Immutable
data class SlotAssignment(
    val slotNumber: Int,
    val maxSlots: Int = DEFAULT_SATELLITE_MAX_SLOTS,
    val registered: Boolean = false,
    val applyError: String? = null,
)

@Immutable
data class ControllerRow(
    val slot: ControllerSlot,
    val connections: List<ConnectionSummary>,
    val motionCap: SlotCapabilities = SlotCapabilities.NONE,
    val pointer: PointerSlotUi? = null,
    val pathCard: PathCard? = null,
    val inputRates: SlotInputRates? = null,
    val screenPeakHz: Int = 0,
    val hostCompat: DishProtocolCompat = DishProtocolCompat.UNKNOWN,
    val slotAssignment: SlotAssignment? = null,
)

/** Per-slot live rate leaf observed only by visible controller cards. */
@Immutable
data class ControllerRateTelemetry(
    val inputRates: SlotInputRates? = null,
    val screenPeakHz: Int = 0,
)

/** Per-slot live battery leaf observed only by visible controller cards. */
@Immutable
data class ControllerBatteryTelemetry(
    val battery: BatteryUi? = null,
)

internal fun controllerRowFor(
    state: MainUiState,
    slotId: String,
): ControllerRow? {
    val slot = state.slots.firstOrNull { it.id == slotId } ?: return null
    return controllerRowFromSlot(state, slot)
}

internal fun controllerRowsById(state: MainUiState): Map<String, ControllerRow> {
    val out = HashMap<String, ControllerRow>(state.slots.size)
    for (slot in state.slots) {
        out[slot.id] = controllerRowFromSlot(state, slot)
    }
    return out
}

private fun controllerRowFromSlot(
    state: MainUiState,
    slot: ControllerSlot,
): ControllerRow {
    val compat = slot.boundConnectionId?.let { state.hostCompat[it] } ?: DishProtocolCompat.UNKNOWN
    return ControllerRow(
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

internal fun LinkState.isAvailableForPicker(): Boolean =
    when (this) {
        LinkState.Connected, LinkState.Unstable -> true
        LinkState.Connecting,
        LinkState.Ready, LinkState.Found,
        LinkState.Saved, LinkState.Stale,
        -> false
    }

internal fun LinkState.isLiveLink(): Boolean = this == LinkState.Connected || this == LinkState.Unstable

internal fun connectionsVisibleInPicker(
    all: List<ConnectionSummary>,
    boundConnectionId: String?,
): List<ConnectionSummary> =
    all.filter {
        it.live.isAvailableForPicker() || it.kind == ConnectionKind.MOONLIGHT || it.id == boundConnectionId
    }

internal fun motionRateUserFacingOn(
    cap: SlotCapabilities,
    boundStatus: ConnectionSummary?,
): Boolean {
    val inputHasMotion = cap.inputOk(Feature.MOTION)
    val userWantsIt = cap.userWants(Feature.MOTION)
    val boundToLiveSatellite = boundStatus?.kind == ConnectionKind.SATELLITE && boundStatus.live == LinkState.Connected
    val typeSinksIt = cap.typeOk(Feature.MOTION) && Feature.MOTION !in cap.runtimeDown
    return inputHasMotion && userWantsIt && boundToLiveSatellite && typeSinksIt
}
