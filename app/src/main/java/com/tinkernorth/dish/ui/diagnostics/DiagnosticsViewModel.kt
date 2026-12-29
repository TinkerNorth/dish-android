// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.source.controllerdb.ControllerDbStatus
import com.tinkernorth.dish.source.store.DiagnosticsLogEntry
import com.tinkernorth.dish.source.store.DiagnosticsLogStore
import com.tinkernorth.dish.source.store.LatencyProfilingStore
import com.tinkernorth.dish.source.system.WifiLink
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DiagnosticsViewModel
    @Inject
    constructor(
        latencyProfilingStore: LatencyProfilingStore,
        private val physicalInputNative: PhysicalInputNative,
        private val sources: DiagnosticsSources,
        diagnosticsLog: DiagnosticsLogStore,
        private val support: DiagnosticsSupport,
    ) : ViewModel() {
        sealed interface LatencyUi {
            data object Off : LatencyUi

            data object Waiting : LatencyUi

            data class Stats(
                val panel: LatencyPanel,
            ) : LatencyUi
        }

        data class Overview(
            val controllers: List<ControllerDiag>,
            val hosts: List<HostDiag>,
            val radios: RadioFacts,
            val latencyRows: LatencyRows,
            val ignoredInputs: List<IgnoredInputDiag> = emptyList(),
        ) {
            companion object {
                val EMPTY = Overview(emptyList(), emptyList(), RadioFacts.NONE, LatencyRows(emptyList(), emptyList()))
            }
        }

        // The latency card reads the probe's state and the overview's rows together, so the screen
        // renders one emission instead of caching two.
        data class LatencyPanelUi(
            val ui: LatencyUi,
            val rows: LatencyRows,
        )

        private val computeDispatcher = diagnosticsComputeDispatcher(viewModelScope, sources.defaultDispatcher)

        // WhileSubscribed ties the probe to the screen: the collector lives inside
        // repeatOnLifecycle(STARTED), so leaving the screen stops the fast pings.
        @OptIn(ExperimentalCoroutinesApi::class)
        val latency: StateFlow<LatencyUi> =
            latencyProfilingStore.state
                .flatMapLatest(::latencyUiFor)
                .flowOn(computeDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), LatencyUi.Off)

        private fun latencyUiFor(enabled: Boolean): Flow<LatencyUi> = if (enabled) probeTicks() else flowOf(LatencyUi.Off)

        private val world: Flow<DiagnosticsWorld> =
            sources.world.shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 1)

        val overview: StateFlow<Overview> =
            world
                .map(::overviewOf)
                .flowOn(computeDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Overview.EMPTY)

        val wifi: StateFlow<WifiLink?> =
            overview
                .map { it.radios.wifi }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

        val latencyPanel: StateFlow<LatencyPanelUi> =
            combine(latency, overview, ::latencyPanelOf)
                .flowOn(computeDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), LatencyPanelUi(LatencyUi.Off, Overview.EMPTY.latencyRows))

        private fun latencyPanelOf(
            ui: LatencyUi,
            overview: Overview,
        ): LatencyPanelUi = LatencyPanelUi(ui, overview.latencyRows)

        val events: StateFlow<List<DiagnosticsLogEntry>> = diagnosticsLog.state

        val controllerDb: StateFlow<ControllerDbStatus> get() = support.controllerDb.status

        sealed interface SupportEvent {
            data class Captured(
                val name: String,
                val ok: Boolean,
            ) : SupportEvent
        }

        private val _supportEvents = MutableSharedFlow<SupportEvent>(extraBufferCapacity = 1)
        val supportEvents: SharedFlow<SupportEvent> = _supportEvents.asSharedFlow()

        fun checkControllerDbNow() = support.controllerDb.checkNow()

        fun capture(diag: ControllerDiag) {
            val deviceId = diag.slotId.toIntOrNull() ?: return
            viewModelScope.launch {
                val ok = support.capture(deviceId, diag.slotId)
                _supportEvents.emit(SupportEvent.Captured(diag.name, ok))
            }
        }

        private fun overviewOf(w: DiagnosticsWorld): Overview = diagnosticsOverviewOf(w, sources::touchpadMode)

        private fun probeTicks(): Flow<LatencyUi> =
            flow {
                physicalInputNative.setLatencyProbe(true)
                val summary = DoubleArray(BENCH_SUMMARY_FIELDS)
                val recent = DoubleArray(BENCH_RECENT_CAP)
                try {
                    while (true) {
                        val recentCount = physicalInputNative.readHotPathBench(false, summary, recent)
                        val panel = latencyPanelFromNative(summary, recent, recentCount)
                        emit(panel?.let { LatencyUi.Stats(it) } ?: LatencyUi.Waiting)
                        delay(LATENCY_POLL_MS)
                    }
                } finally {
                    physicalInputNative.setLatencyProbe(false)
                }
            }

        private companion object {
            const val LATENCY_POLL_MS = 1000L
        }
    }

internal fun diagnosticsOverviewOf(
    world: DiagnosticsWorld,
    touchpadMode: (String) -> String,
): DiagnosticsViewModel.Overview {
    val controllers = controllerDiags(world, touchpadMode)
    val hosts = hostDiags(world, touchpadMode)
    return DiagnosticsViewModel.Overview(controllers, hosts, world.radios, latencyRows(controllers, hosts), ignoredInputDiags(world))
}
