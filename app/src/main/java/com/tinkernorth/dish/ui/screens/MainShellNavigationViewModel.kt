// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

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
        private val stateFlow = MutableStateFlow(restoreState(savedState))
        internal val state: StateFlow<ShellNavigationState> = stateFlow.asStateFlow()

        internal fun update(transform: (ShellNavigationState) -> ShellNavigationState) {
            stateFlow.update { current ->
                val next = transform(current)
                persistState(savedState, next)
                next
            }
        }

        private companion object {
            const val KEY_PLACE = "shell_place"
            const val KEY_SELECTED_SLOT = "shell_selected_slot"
            const val KEY_REMAP_SLOT = "shell_remap_slot"
            const val KEY_SELECTED_CONN = "shell_selected_conn"
            const val KEY_ADD_ADDRESS_SHEET = "shell_add_address_sheet"
            const val KEY_UPDATE_DISMISSED = "shell_update_dismissed"
        }

        private fun restoreState(handle: SavedStateHandle): ShellNavigationState {
            val placeName = handle.get<String>(KEY_PLACE)
            val place = DishPlace.entries.firstOrNull { it.name == placeName } ?: DishPlace.HOME
            return ShellNavigationState(
                place = place,
                selectedSlotId = handle.get<String>(KEY_SELECTED_SLOT),
                showingRemapForSlotId = handle.get<String>(KEY_REMAP_SLOT),
                selectedConnectionId = handle.get<String>(KEY_SELECTED_CONN),
                showAddAddressSheet = handle.get<Boolean>(KEY_ADD_ADDRESS_SHEET) ?: false,
                updateChipDismissed = handle.get<Boolean>(KEY_UPDATE_DISMISSED) ?: false,
            )
        }

        private fun persistState(
            handle: SavedStateHandle,
            state: ShellNavigationState,
        ) {
            handle[KEY_PLACE] = state.place.name
            handle[KEY_SELECTED_SLOT] = state.selectedSlotId
            handle[KEY_REMAP_SLOT] = state.showingRemapForSlotId
            handle[KEY_SELECTED_CONN] = state.selectedConnectionId
            handle[KEY_ADD_ADDRESS_SHEET] = state.showAddAddressSheet
            handle[KEY_UPDATE_DISMISSED] = state.updateChipDismissed
        }
    }
