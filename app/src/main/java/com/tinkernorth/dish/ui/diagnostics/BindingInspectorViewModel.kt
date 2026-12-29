// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class BindingInspectorUiState(
    val binding: BindingDiag?,
    val loaded: Boolean,
    val nowMs: Long,
)

@HiltViewModel
class BindingInspectorViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val sources: DiagnosticsSources,
    ) : ViewModel() {
        val slotId: String = savedState.get<String>(EXTRA_SLOT_ID) ?: VIRTUAL_SLOT_ID
        private val computeDispatcher = diagnosticsComputeDispatcher(viewModelScope, sources.defaultDispatcher)

        val ui: StateFlow<BindingInspectorUiState> =
            sources.world
                .map(::buildUiState)
                .flowOn(computeDispatcher)
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(),
                    BindingInspectorUiState(binding = null, loaded = false, nowMs = 0L),
                )

        private fun buildUiState(world: DiagnosticsWorld): BindingInspectorUiState =
            BindingInspectorUiState(
                binding = bindingDiag(slotId, world, sources::touchpadMode),
                loaded = true,
                nowMs = world.nowMs,
            )

        companion object {
            const val EXTRA_SLOT_ID = "extra_slot_id"
            const val EXTRA_LABEL = "extra_label"
        }
    }
