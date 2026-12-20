// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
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
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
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
            const val KEY_PLACE = "shell_place"
            const val KEY_SELECTED_SLOT = "shell_selected_slot"
            const val KEY_IDENTITY_SLOT = "shell_identity_slot"
            const val KEY_IDENTITY_VID = "shell_identity_vid"
            const val KEY_IDENTITY_PID = "shell_identity_pid"
            const val KEY_IDENTITY_DESC = "shell_identity_desc"
            const val KEY_IDENTITY_NAME = "shell_identity_name"
            const val KEY_IDENTITY_TRANSPORT = "shell_identity_transport"
            const val KEY_IDENTITY_SYNTHETIC = "shell_identity_synthetic"
            const val KEY_IDENTITY_RECEIVER = "shell_identity_receiver"
            const val KEY_REMAP_SLOT = "shell_remap_slot"
            const val KEY_SELECTED_CONN = "shell_selected_conn"
            const val KEY_ADD_ADDRESS_SHEET = "shell_add_address_sheet"
            const val KEY_UPDATE_DISMISSED = "shell_update_dismissed"
        }

        private fun restoreState(handle: SavedStateHandle): ShellNavigationState {
            val placeName = handle.get<String>(KEY_PLACE)
            val place = DishPlace.entries.firstOrNull { it.name == placeName } ?: DishPlace.HOME
            val identitySlot = handle.get<String>(KEY_IDENTITY_SLOT)
            val identity =
                identitySlot?.let {
                    val transportName = handle.get<String>(KEY_IDENTITY_TRANSPORT)
                    LogicalControllerIdentity(
                        slotId = it,
                        vendorId = handle.get<Int>(KEY_IDENTITY_VID) ?: 0,
                        productId = handle.get<Int>(KEY_IDENTITY_PID) ?: 0,
                        descriptor = handle.get<String>(KEY_IDENTITY_DESC).orEmpty(),
                        name = handle.get<String>(KEY_IDENTITY_NAME).orEmpty(),
                        transport = transportName?.let { n -> Transport.entries.firstOrNull { t -> t.name == n } },
                        isUsbSynthetic = handle.get<Boolean>(KEY_IDENTITY_SYNTHETIC) ?: false,
                        isReceiverSlot = handle.get<Boolean>(KEY_IDENTITY_RECEIVER) ?: false,
                    )
                }
            return ShellNavigationState(
                place = place,
                selectedSlotId = handle.get<String>(KEY_SELECTED_SLOT),
                selectedControllerIdentity = identity,
                showingRemapForSlotId = handle.get<String>(KEY_REMAP_SLOT),
                selectedConnectionId = handle.get<String>(KEY_SELECTED_CONN),
                showAddAddressSheet = handle.get<Boolean>(KEY_ADD_ADDRESS_SHEET) ?: false,
                updateChipDismissed = handle.get<Boolean>(KEY_UPDATE_DISMISSED) ?: false,
            )
        }

        private fun persistState(
            handle: SavedStateHandle,
            state: PersistedShellNavigationState,
        ) {
            handle[KEY_PLACE] = state.place.name
            handle[KEY_SELECTED_SLOT] = state.selectedSlotId
            val identity = state.selectedControllerIdentity
            handle[KEY_IDENTITY_SLOT] = identity?.slotId
            handle[KEY_IDENTITY_VID] = identity?.vendorId ?: 0
            handle[KEY_IDENTITY_PID] = identity?.productId ?: 0
            handle[KEY_IDENTITY_DESC] = identity?.descriptor
            handle[KEY_IDENTITY_NAME] = identity?.name
            handle[KEY_IDENTITY_TRANSPORT] = identity?.transport?.name
            handle[KEY_IDENTITY_SYNTHETIC] = identity?.isUsbSynthetic ?: false
            handle[KEY_IDENTITY_RECEIVER] = identity?.isReceiverSlot ?: false
            handle[KEY_REMAP_SLOT] = state.showingRemapForSlotId
            handle[KEY_SELECTED_CONN] = state.selectedConnectionId
            handle[KEY_ADD_ADDRESS_SHEET] = state.showAddAddressSheet
            handle[KEY_UPDATE_DISMISSED] = state.updateChipDismissed
        }
    }

internal fun persistedSnapshotOf(state: ShellNavigationState): PersistedShellNavigationState =
    PersistedShellNavigationState(
        place = state.place,
        selectedSlotId = state.selectedSlotId,
        selectedControllerIdentity = state.selectedControllerIdentity,
        showingRemapForSlotId = state.showingRemapForSlotId,
        selectedConnectionId = state.selectedConnectionId,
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
