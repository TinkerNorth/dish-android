// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.main.VIRTUAL_SLOT_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectionsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        store: ConnectionStore,
        hostFeatures: SatelliteHostFeaturesStore,
        gamepadRegistry: PhysicalGamepadRegistry,
        mouseSurfaceStore: MouseSurfaceStore,
        private val capabilityComposer: CapabilityComposer,
    ) : ViewModel() {
        private data class SatBtSlice(
            val discovered: List<DiscoveredServer>,
            val bluetoothSummaries: List<ConnectionSummary>,
            val rememberedBtIds: Set<String>,
            val scanning: Boolean,
            val lastScanAtMs: Long?,
        )

        private val satBt =
            combine(
                hub.connections,
                satellite.discoveredServers,
                satellite.isScanning,
                satellite.lastScanAtMs,
                store.rememberedBtFlow,
            ) { conns, discovered, scanning, lastScan, rememberedBt ->
                SatBtSlice(
                    discovered = discovered,
                    bluetoothSummaries = bluetoothSummaries(conns),
                    rememberedBtIds = rememberedBt.mapTo(mutableSetOf()) { it.id },
                    scanning = scanning,
                    lastScanAtMs = lastScan,
                )
            }

        private data class MoonlightSlice(
            val discovered: List<MoonlightHost>,
            val scanning: Boolean,
            val pairedIds: Set<String>,
            val verifiedIds: Set<String>,
        )

        private val moonlightSlice =
            combine(
                moonlight.discovered,
                moonlight.isScanning,
                moonlight.remembered,
                moonlight.verifiedHostIds,
            ) { discovered, scanning, remembered, verified ->
                MoonlightSlice(
                    discovered = discovered,
                    scanning = scanning,
                    pairedIds = remembered.filter { it.paired }.mapTo(mutableSetOf()) { it.id },
                    verifiedIds = verified,
                )
            }

        private data class CardContextSlice(
            val padNames: Map<String, String>,
            val openMouseSlots: Set<String>,
        )

        private val cardContext =
            combine(
                gamepadRegistry.devices,
                mouseSurfaceStore.state,
                capabilityComposer.state,
            ) { devices, openMouse, _ ->
                val names =
                    buildMap {
                        put(VIRTUAL_SLOT_ID, context.getString(R.string.default_virtual_controller_name))
                        devices.values.forEach { dev -> put(dev.id.toString(), dev.name) }
                    }
                CardContextSlice(padNames = names, openMouseSlots = openMouse)
            }

        val ui: StateFlow<ConnectionsUiState> =
            combine(
                satBt,
                hub.connections,
                moonlightSlice,
                hostFeatures.state,
                cardContext,
            ) { slice, conns, ml, features, ctxSlice ->
                val maxSlotsById =
                    conns
                        .filter { it.kind == ConnectionKind.SATELLITE }
                        .mapNotNull { c ->
                            satellite
                                .get(c.id)
                                ?.sessionFacts
                                ?.value
                                ?.maxControllers
                                ?.takeIf { it > 0 }
                                ?.let { c.id to it }
                        }.toMap()
                val pointerPadsById =
                    conns
                        .filter { it.kind == ConnectionKind.SATELLITE }
                        .associate { c ->
                            c.id to
                                c.boundSlotIds
                                    .filter { slotId ->
                                        slotId !in ctxSlice.openMouseSlots &&
                                            capabilityComposer.touchpadWireMode(slotId) == TOUCHPAD_MODE_MOUSE
                                    }.mapNotNull { ctxSlice.padNames[it] }
                        }
                val rttById =
                    conns
                        .filter { it.kind == ConnectionKind.MOONLIGHT }
                        .mapNotNull { c -> moonlight.get(c.id)?.controlRoundTripMs()?.let { c.id to it } }
                        .toMap()
                ConnectionsUiState(
                    satelliteRows =
                        satelliteRows(
                            conns = conns,
                            discovered = slice.discovered,
                            features = features,
                            padNames = ctxSlice.padNames,
                            maxSlotsById = maxSlotsById,
                            openMouseSlots = ctxSlice.openMouseSlots,
                            pointerPadNamesById = pointerPadsById,
                        ),
                    bluetoothSummaries = slice.bluetoothSummaries,
                    moonlightRows =
                        moonlightRows(
                            conns = conns,
                            discovered = ml.discovered,
                            pairedIds = ml.pairedIds,
                            verifiedIds = ml.verifiedIds,
                            padNames = ctxSlice.padNames,
                            rttMsById = rttById,
                        ),
                    rememberedBtIds = slice.rememberedBtIds,
                    scanning = slice.scanning,
                    moonlightScanning = ml.scanning,
                    lastScanAtMs = slice.lastScanAtMs,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), ConnectionsUiState.Empty)

        private val _moonlightPin = MutableStateFlow<MoonlightPinPrompt?>(null)

        val moonlightPin: StateFlow<MoonlightPinPrompt?> = _moonlightPin.asStateFlow()

        private var moonlightPairingJob: Job? = null

        fun pairMoonlight(host: MoonlightHost) {
            moonlightPairingJob?.cancel()
            moonlightPairingJob = viewModelScope.launch { pairShowingItsPin(host) }
        }

        fun cancelMoonlightPairing() {
            moonlightPairingJob?.cancel()
            moonlightPairingJob = null
            _moonlightPin.value = null
        }

        private suspend fun pairShowingItsPin(host: MoonlightHost) {
            val pairing = currentCoroutineContext().job
            try {
                coroutineScope {
                    val pins = launch(start = CoroutineStart.UNDISPATCHED) { moonlight.events.collect { showIfItsPin(host, it) } }
                    moonlight.pairHost(host)
                    pins.cancel()
                }
            } finally {
                if (moonlightPairingJob == pairing) _moonlightPin.value = null
            }
        }

        private fun showIfItsPin(
            host: MoonlightHost,
            event: MoonlightConnectionEvent,
        ) {
            val isItsPin = event is MoonlightConnectionEvent.PairingPinReady && event.host.id == host.id
            if (isItsPin) _moonlightPin.value = MoonlightPinPrompt(hostName = event.host.name, pin = event.pin)
        }
    }
