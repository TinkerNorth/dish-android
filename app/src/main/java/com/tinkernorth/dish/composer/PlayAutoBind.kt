// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX

/** One controller considered when playing an app automatically binds unbound physical pads (D-91). */
data class AutoBindCandidate(
    val slotId: String,
    val name: String,
    val isPhysical: Boolean,
    val isDisconnecting: Boolean,
    val boundConnectionId: String?,
)

/** One controller selected to bind by [planPlayAutoBind]. */
data class AutoBoundSlot(
    val slotId: String,
    val name: String,
    val controllerType: Int,
)

/** Undo token recording the exact slots bound by one play action so Undo touches nothing else. */
data class PlayAutoBindUndoToken(
    val connectionId: String,
    val pcName: String,
    val boundSlots: List<AutoBoundSlot>,
)

/**
 * Pure D-91 playing-binds rule:
 * - Binds connected, unbound physical controllers to [pcId] using each pad's remembered
 *   `Emulate as` type for that PC (or [defaultType] when none is remembered).
 * - Never moves a controller already bound elsewhere.
 * - Never binds virtual/on-screen or disconnecting controllers.
 * - Stops when the PC's slot limit is reached (leaving remaining controllers unbound).
 */
fun planPlayAutoBind(
    pcId: String,
    candidates: List<AutoBindCandidate>,
    usedSlots: Int,
    maxSlots: Int,
    rememberedTypeFor: (pcId: String, slotId: String) -> Int?,
    defaultType: Int = CONTROLLER_TYPE_XBOX,
): List<AutoBoundSlot> {
    val freeSlots = if (maxSlots > 0) (maxSlots - usedSlots).coerceAtLeast(0) else Int.MAX_VALUE
    if (freeSlots == 0) return emptyList()
    return candidates
        .asSequence()
        .filter { it.isPhysical && !it.isDisconnecting && it.boundConnectionId == null }
        .take(freeSlots)
        .map { candidate ->
            val type = rememberedTypeFor(pcId, candidate.slotId) ?: defaultType
            AutoBoundSlot(slotId = candidate.slotId, name = candidate.name, controllerType = type)
        }.toList()
}

/**
 * Applies the playing-binds plan to [hub] and returns a [PlayAutoBindUndoToken] if at least one
 * controller was actually bound.
 */
fun applyPlayAutoBind(
    hub: BindingOrchestratorPort,
    connectionId: String,
    pcName: String,
    candidates: List<AutoBindCandidate>,
    usedSlots: Int,
    maxSlots: Int,
    defaultType: Int = CONTROLLER_TYPE_XBOX,
): PlayAutoBindUndoToken? {
    val planned =
        planPlayAutoBind(
            pcId = connectionId,
            candidates = candidates,
            usedSlots = usedSlots,
            maxSlots = maxSlots,
            rememberedTypeFor = { pcId, slotId -> hub.satTypes.value[pcId to slotId] },
            defaultType = defaultType,
        )
    if (planned.isEmpty()) return null
    val actuallyBound = planned.filter { slot -> hub.bind(slot.slotId, connectionId, slot.controllerType) }
    if (actuallyBound.isEmpty()) return null
    return PlayAutoBindUndoToken(connectionId = connectionId, pcName = pcName, boundSlots = actuallyBound)
}

/**
 * Undoes ONLY the exact slots bound by [token] that are still bound to [token.connectionId],
 * leaving pre-existing or re-targeted bindings untouched.
 */
fun undoPlayAutoBind(
    hub: BindingOrchestratorPort,
    token: PlayAutoBindUndoToken,
) {
    val currentBindings = hub.bindings.value
    for (slot in token.boundSlots) {
        if (currentBindings[slot.slotId] == token.connectionId) {
            hub.unbind(slot.slotId)
        }
    }
}
