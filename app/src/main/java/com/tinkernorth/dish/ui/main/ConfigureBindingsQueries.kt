// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.SlotCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** O(visible) live Direct-USB poll rate leaf backed by `PollRateStore` for [slotId]. */
fun ConfigureBindingsViewModel.directPollRateFor(slotId: String): Flow<Int?> {
    val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
    return pollRates.rateFor(deviceId)
}

fun ConfigureBindingsViewModel.lastUsedTypeFor(hostId: String): Int? =
    loadedSlotId?.let { slotId ->
        val typesFlow: StateFlow<*> = coordinator.satTypes
        (typesFlow.value as? Map<*, *>)?.get(hostId to slotId) as? Int
    }

fun ConfigureBindingsViewModel.destinationPotential(
    slotId: String,
    hostKind: ConnectionKind,
    hostId: String?,
): CapabilitySet = computeDestinationPotential(capabilities, slotId, hostKind, hostId)

fun ConfigureBindingsViewModel.moonlightResolvedType(type: Int): Int {
    val state = currentUiState
    return resolveMoonlightTypeForState(
        capabilityComposer = capabilities,
        slotId = loadedSlotId,
        hostId = state.draft?.hostId,
        candidateDirect = state.candidateDirect,
        type = type,
    )
}

fun ConfigureBindingsViewModel.refreshMoonlight() = moonlightActions.refresh()

fun ConfigureBindingsViewModel.moonlightEndpoint(hostId: String): String = moonlightActions.endpoint(hostId)

fun ConfigureBindingsViewModel.selectMoonlightApp(app: MoonlightAppUi) = moonlightActions.selectApp(app)

fun ConfigureBindingsViewModel.onMoonlightAction(action: MoonlightAction) = moonlightActions.onAction(action)

fun ConfigureBindingsViewModel.capabilityForCandidate(
    slotId: String,
    candidateType: Int,
    candidateHostKind: ConnectionKind,
    candidateHostId: String?,
): SlotCapabilities =
    capabilities.capabilityForCandidate(
        slotId = slotId,
        candidateType = candidateType,
        candidateHostKind = candidateHostKind,
        candidateHostId = candidateHostId,
        candidateDirect = currentUiState.candidateDirect,
    )

fun ConfigureBindingsViewModel.typeLabel(type: Int): String = fallbackTypeLabel(appContext, currentUiState.typeOptions, type)

private val ConfigureBindingsViewModel.currentUiState: ConfigUiState
    get() {
        val uiFlow: StateFlow<*> = ui
        return uiFlow.value as? ConfigUiState ?: ConfigUiState()
    }
