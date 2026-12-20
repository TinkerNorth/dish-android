// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.model.CatalogTypeDto
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry

internal fun applyCatalogDefaultType(
    state: ConfigUiState,
    types: List<CatalogTypeDto>,
): ConfigUiState {
    val d = state.draft ?: return state
    if (d.type != null) return state
    val firstId = types.firstOrNull()?.id ?: return state
    return state.copy(draft = d.copy(type = firstId))
}

internal fun computeSlotPresence(
    snapshot: BindingSnapshot?,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
): Boolean {
    if (snapshot == null || snapshot.link == BindingLink.ONSCREEN) return true
    val id = snapshot.slotId.toIntOrNull() ?: return true
    val twins = devices.values.filter { device -> isTwinDevice(device, id, snapshot) }
    return twins.any { !it.isDisconnecting }
}

internal fun reduceSelectHostState(
    state: ConfigUiState,
    hostId: String,
    rememberedType: Int?,
    isBluetooth: Boolean,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val currentDraft = state.draft
    val sameHost = currentDraft?.hostId == hostId
    val resolvedNewHostType = if (isBluetooth) CONTROLLER_TYPE_XBOX else rememberedType
    val nextType = if (sameHost) currentDraft.type else resolvedNewHostType
    val edited = state.hasUserEditedBinding || !sameHost
    return resolveStateCapabilities(
        state =
            state.copy(
                draft = currentDraft?.copy(hostId = hostId, type = nextType),
                moonlight = if (sameHost) state.moonlight else null,
                hasUserEditedBinding = edited,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
}

internal fun reduceSelectTypeState(
    state: ConfigUiState,
    type: Int,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val changed = state.draft?.type != type
    return resolveStateCapabilities(
        state =
            state.copy(
                draft = state.draft?.copy(type = type),
                hasUserEditedBinding = state.hasUserEditedBinding || changed,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
}

internal fun reduceSelectDirectState(
    state: ConfigUiState,
    on: Boolean,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val changed = state.draft?.directOn != on
    return resolveStateCapabilities(
        state =
            state.copy(
                draft = state.draft?.copy(directOn = on),
                hasUserEditedBinding = state.hasUserEditedBinding || changed,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
}

internal fun reduceFollowTwinState(
    state: ConfigUiState,
    newSlotId: String,
    nextSnapshot: BindingSnapshot,
    nextHosts: List<BindingHost>,
    controllerPresent: Boolean,
    boundHostId: String?,
    boundType: Int?,
    nextDirectOn: Boolean,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val syncDraft =
        if (!state.hasUserEditedBinding && state.draft != null) {
            state.draft.copy(
                hostId = boundHostId ?: state.draft.hostId,
                type = boundType ?: state.draft.type,
                directOn = if (nextSnapshot.directCapable) nextDirectOn else state.draft.directOn,
            )
        } else {
            state.draft
        }
    return resolveStateCapabilities(
        state =
            state.copy(
                snapshot = nextSnapshot,
                hosts = nextHosts,
                controllerPresent = controllerPresent,
                committedHostId = boundHostId,
                committedType = boundType,
                committedDirectOn = liveDirectOn(nextSnapshot),
                draft = syncDraft,
            ),
        slotId = newSlotId,
        capabilityComposer = capabilityComposer,
    )
}

internal fun liveDirectOn(snapshot: BindingSnapshot): Boolean = snapshot.isUsbSynthetic && !snapshot.directNeedsReplug

internal fun reduceApplyFinishedState(
    state: ConfigUiState,
    snap: BindingSnapshot,
    slotId: String,
    hasWarning: Boolean,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val liveDirect = liveDirectOn(snap)
    val d = state.draft
    val nextDraft = if (hasWarning && d != null) d.copy(directOn = liveDirect) else d
    return resolveStateCapabilities(
        state =
            state.copy(
                snapshot = snap,
                draft = nextDraft,
                committedHostId = nextDraft?.hostId,
                committedType = nextDraft?.type,
                committedDirectOn = liveDirect,
                hasUserEditedBinding = false,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
}

internal fun reduceApplyErrorState(
    state: ConfigUiState,
    snap: BindingSnapshot,
    slotId: String,
    capabilityComposer: CapabilityComposer,
): ConfigUiState =
    resolveStateCapabilities(
        state =
            state.copy(
                snapshot = snap,
                committedDirectOn = liveDirectOn(snap),
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )

internal fun reduceDevicesChangedState(
    state: ConfigUiState,
    refreshed: BindingSnapshot,
    controllerPresent: Boolean,
    slotId: String,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    val nextCommittedDirect = if (controllerPresent) liveDirectOn(refreshed) else state.committedDirectOn
    val canSyncDraft = controllerPresent && refreshed.bound && !state.hasUserEditedBinding
    val nextDraft = if (canSyncDraft) state.draft?.copy(directOn = nextCommittedDirect) else state.draft
    return resolveStateCapabilities(
        state =
            state.copy(
                snapshot = refreshed,
                controllerPresent = controllerPresent,
                committedDirectOn = nextCommittedDirect,
                draft = nextDraft,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
}
