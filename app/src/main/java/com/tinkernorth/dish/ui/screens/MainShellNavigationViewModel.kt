// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellPlace
import com.tinkernorth.dish.composer.decodeShellBackStack
import com.tinkernorth.dish.composer.encodeShellBackStack
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import javax.inject.Inject

/**
 * Persisted subset of [ShellNavigationState]. Transient overlays (`activePairing`,
 * `pendingDeepLink`, `pendingContextUnbind`, `pendingContextForget`, `pendingNavigation`,
 * `addAddressPrefill`) live only in memory and never trigger [SavedStateHandle] writes.
 */
@Immutable
internal data class PersistedShellNavigationState(
    val backStack: List<ShellEntry> = listOf(ShellEntry.Tab(ShellPlace.HOME)),
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val editingBindingSlotId: String? = null,
    val editingBindingIdentity: LogicalControllerIdentity? = null,
    val showingControllerSettingsFromBinding: Boolean = false,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val selectedLibraryConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val updateChipDismissed: Boolean = false,
)

/**
 * Configuration-change and process-death resilient owner of [ShellNavigationState].
 * Survives device rotation, multi-window resizes, and light/dark theme recreation without
 * dropping the active tab, selected detail item, open sheet, or active pairing prompt.
 */
@HiltViewModel
class MainShellNavigationViewModel
    @Inject
    constructor(
        private val savedState: SavedStateHandle,
    ) : ViewModel() {
        private val persistLock = Any()
        private val initialState = restoreState(savedState)
        private var lastPersisted: PersistedShellNavigationState = persistedSnapshotOf(initialState)
        private val stateFlow = MutableStateFlow(initialState)
        internal val state: StateFlow<ShellNavigationState> = stateFlow.asStateFlow()

        internal fun update(transform: (ShellNavigationState) -> ShellNavigationState) {
            val next = stateFlow.updateAndGet(transform)
            persistIfChanged(next)
        }

        private fun persistIfChanged(state: ShellNavigationState) {
            val candidate = persistedSnapshotOf(state)
            synchronized(persistLock) {
                if (candidate == lastPersisted) return
                lastPersisted = candidate
                persistState(savedState, candidate)
            }
        }

        private companion object {
            const val KEY_BACK_STACK = "shell_back_stack"
            const val KEY_PLACE = "shell_place"
            const val KEY_SELECTED_SLOT = "shell_selected_slot"
            const val PREFIX_SELECTED_IDENTITY = "shell_identity"
            const val KEY_EDIT_BINDING_SLOT = "shell_edit_binding_slot"
            const val PREFIX_EDIT_IDENTITY = "shell_edit_identity"
            const val KEY_CTRL_SETTINGS_FROM_BINDING = "shell_ctrl_settings_from_binding"
            const val KEY_REMAP_SLOT = "shell_remap_slot"
            const val KEY_SELECTED_CONN = "shell_selected_conn"
            const val KEY_SELECTED_LIBRARY_CONN = "shell_selected_library_conn"
            const val KEY_ADD_ADDRESS_SHEET = "shell_add_address_sheet"
            const val KEY_UPDATE_DISMISSED = "shell_update_dismissed"
        }

        private fun restoreState(handle: SavedStateHandle): ShellNavigationState {
            val encodedStack = handle.get<ArrayList<String>>(KEY_BACK_STACK)
            val placeName = handle.get<String>(KEY_PLACE)
            val place = DishPlace.entries.firstOrNull { it.name == placeName } ?: DishPlace.HOME
            val base =
                ShellNavigationState(
                    place = place,
                    selectedSlotId = handle.get<String>(KEY_SELECTED_SLOT),
                    selectedControllerIdentity = restoreIdentity(handle, PREFIX_SELECTED_IDENTITY),
                    editingBindingSlotId = handle.get<String>(KEY_EDIT_BINDING_SLOT),
                    editingBindingIdentity = restoreIdentity(handle, PREFIX_EDIT_IDENTITY),
                    showingControllerSettingsFromBinding = handle.get<Boolean>(KEY_CTRL_SETTINGS_FROM_BINDING) ?: false,
                    showingRemapForSlotId = handle.get<String>(KEY_REMAP_SLOT),
                    selectedConnectionId = handle.get<String>(KEY_SELECTED_CONN),
                    selectedLibraryConnectionId = handle.get<String>(KEY_SELECTED_LIBRARY_CONN),
                    showAddAddressSheet = handle.get<Boolean>(KEY_ADD_ADDRESS_SHEET) ?: false,
                    updateChipDismissed = handle.get<Boolean>(KEY_UPDATE_DISMISSED) ?: false,
                )
            return if (encodedStack != null) {
                val decoded = decodeShellBackStack(encodedStack)
                if (decoded.size > 1) {
                    base.projectBackStack(decoded)
                } else {
                    base.copy(backStack = decoded)
                }
            } else {
                val fallbackStack =
                    if (place == DishPlace.HOME) {
                        listOf(ShellEntry.Tab(ShellPlace.HOME))
                    } else {
                        listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.Tab(place.toShellPlace()))
                    }
                base.copy(backStack = fallbackStack)
            }
        }

        private fun restoreIdentity(
            handle: SavedStateHandle,
            prefix: String,
        ): LogicalControllerIdentity? {
            val identitySlot = handle.get<String>("${prefix}_slot") ?: return null
            val transportName = handle.get<String>("${prefix}_transport")
            return LogicalControllerIdentity(
                slotId = identitySlot,
                vendorId = handle.get<Int>("${prefix}_vid") ?: 0,
                productId = handle.get<Int>("${prefix}_pid") ?: 0,
                descriptor = handle.get<String>("${prefix}_desc").orEmpty(),
                name = handle.get<String>("${prefix}_name").orEmpty(),
                transport = transportName?.let { n -> Transport.entries.firstOrNull { t -> t.name == n } },
                isUsbSynthetic = handle.get<Boolean>("${prefix}_synthetic") ?: false,
                isReceiverSlot = handle.get<Boolean>("${prefix}_receiver") ?: false,
            )
        }

        private fun persistState(
            handle: SavedStateHandle,
            state: PersistedShellNavigationState,
        ) {
            handle[KEY_BACK_STACK] = encodeShellBackStack(state.backStack)
            handle[KEY_PLACE] = state.place.name
            handle[KEY_SELECTED_SLOT] = state.selectedSlotId
            persistIdentity(handle, PREFIX_SELECTED_IDENTITY, state.selectedControllerIdentity)
            handle[KEY_EDIT_BINDING_SLOT] = state.editingBindingSlotId
            persistIdentity(handle, PREFIX_EDIT_IDENTITY, state.editingBindingIdentity)
            handle[KEY_CTRL_SETTINGS_FROM_BINDING] = state.showingControllerSettingsFromBinding
            handle[KEY_REMAP_SLOT] = state.showingRemapForSlotId
            handle[KEY_SELECTED_CONN] = state.selectedConnectionId
            handle[KEY_SELECTED_LIBRARY_CONN] = state.selectedLibraryConnectionId
            handle[KEY_ADD_ADDRESS_SHEET] = state.showAddAddressSheet
            handle[KEY_UPDATE_DISMISSED] = state.updateChipDismissed
        }

        private fun persistIdentity(
            handle: SavedStateHandle,
            prefix: String,
            identity: LogicalControllerIdentity?,
        ) {
            handle["${prefix}_slot"] = identity?.slotId
            handle["${prefix}_vid"] = identity?.vendorId ?: 0
            handle["${prefix}_pid"] = identity?.productId ?: 0
            handle["${prefix}_desc"] = identity?.descriptor
            handle["${prefix}_name"] = identity?.name
            handle["${prefix}_transport"] = identity?.transport?.name
            handle["${prefix}_synthetic"] = identity?.isUsbSynthetic ?: false
            handle["${prefix}_receiver"] = identity?.isReceiverSlot ?: false
        }
    }

internal fun persistedSnapshotOf(state: ShellNavigationState): PersistedShellNavigationState =
    PersistedShellNavigationState(
        backStack = state.backStack,
        place = state.place,
        selectedSlotId = state.selectedSlotId,
        selectedControllerIdentity = state.selectedControllerIdentity,
        editingBindingSlotId = state.editingBindingSlotId,
        editingBindingIdentity = state.editingBindingIdentity,
        showingControllerSettingsFromBinding = state.showingControllerSettingsFromBinding,
        showingRemapForSlotId = state.showingRemapForSlotId,
        selectedConnectionId = state.selectedConnectionId,
        selectedLibraryConnectionId = state.selectedLibraryConnectionId,
        showAddAddressSheet = state.showAddAddressSheet,
        updateChipDismissed = state.updateChipDismissed,
    )

/**
 * Pure deadline helper for Wave 2 pairing-sheet countdown leaves backed by an
 * `expiresAtElapsedMs` monotonic deadline rather than a 1 Hz ViewModel tick.
 */
internal fun remainingPairingSeconds(
    expiresAtElapsedMs: Long?,
    nowElapsedMs: Long,
): Int {
    val target = expiresAtElapsedMs ?: return 0
    val remainingMs = target - nowElapsedMs
    if (remainingMs <= 0L) return 0
    return ((remainingMs + PAIRING_ROUND_MS) / PAIRING_MS_PER_SEC).toInt().coerceAtLeast(1)
}

private const val PAIRING_MS_PER_SEC = 1_000L
private const val PAIRING_ROUND_MS = 999L
