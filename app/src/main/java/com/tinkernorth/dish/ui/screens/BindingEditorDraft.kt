// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable

/**
 * Pure draft state machine for the Binding Editor (D-70, D-5, N-14).
 *
 * The Binding Editor drafts ONLY Destination (`hostId`) and Emulated controller type (`emulatedType`),
 * keeping immediate per-controller toggles on `ControllerDetailScreen`.
 */
@Immutable
data class BindingEditorDraft(
    val initialHostId: String?,
    val initialEmulatedType: Int?,
    val hostId: String?,
    val emulatedType: Int?,
    val lastUsedTypesByHost: Map<String, Int> = emptyMap(),
) {
    /** N-14 dirty-draft guard: true when user changed destination or emulated type from initial state. */
    val isDirty: Boolean
        get() = hostId != initialHostId || emulatedType != initialEmulatedType

    /** True when the draft is complete and ready to apply. */
    val canApply: Boolean
        get() = !hostId.isNullOrBlank() && emulatedType != null

    /** D-5: returns the last used emulated type for the currently chosen PC, if known. */
    val lastUsedTypeForSelectedHost: Int?
        get() = hostId?.let { lastUsedTypesByHost[it] }

    /** Switches destination and seeds the emulated type from per-PC history (D-5) when available. */
    fun selectHost(
        newHostId: String,
        fallbackType: Int? = null,
    ): BindingEditorDraft {
        val remembered = lastUsedTypesByHost[newHostId]
        val nextType = remembered ?: fallbackType ?: emulatedType
        return copy(hostId = newHostId, emulatedType = nextType)
    }

    fun selectType(newType: Int): BindingEditorDraft = copy(emulatedType = newType)

    /** Marks the current draft as committed (clears dirty state). */
    fun committed(): BindingEditorDraft {
        val updatedHistory =
            if (hostId != null && emulatedType != null) {
                lastUsedTypesByHost + (hostId to emulatedType)
            } else {
                lastUsedTypesByHost
            }
        return copy(
            initialHostId = hostId,
            initialEmulatedType = emulatedType,
            lastUsedTypesByHost = updatedHistory,
        )
    }
}

fun seedBindingEditorDraft(
    boundHostId: String?,
    boundType: Int?,
    lastUsedTypesByHost: Map<String, Int> = emptyMap(),
): BindingEditorDraft =
    BindingEditorDraft(
        initialHostId = boundHostId,
        initialEmulatedType = boundType,
        hostId = boundHostId,
        emulatedType = boundType,
        lastUsedTypesByHost = lastUsedTypesByHost,
    )
