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
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.resolveComputeDispatcher
import com.tinkernorth.dish.ui.screens.ActivePairingState
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectionsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        store: ConnectionStore,
        private val hostFeatures: SatelliteHostFeaturesStore,
        gamepadRegistry: PhysicalGamepadRegistry,
        mouseSurfaceStore: MouseSurfaceStore,
        private val capabilityComposer: CapabilityComposer,
    ) : ViewModel() {
        private val defaultVirtualName: String = context.getString(R.string.default_virtual_controller_name)
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope)

        private data class SatBtSlice(
            val discovered: List<DiscoveredServer>,
            val bluetoothSummaries: List<ConnectionSummary>,
            val rememberedBtIds: Set<String>,
            val scanning: Boolean,
        )

        private val satBt =
            combine(
                hub.connections,
                satellite.discoveredServers,
                satellite.isScanning,
                store.rememberedBtFlow,
            ) { conns, discovered, scanning, rememberedBt ->
                SatBtSlice(
                    discovered = discovered,
                    bluetoothSummaries = bluetoothSummaries(conns),
                    rememberedBtIds = rememberedBt.mapTo(mutableSetOf()) { it.id },
                    scanning = scanning,
                )
            }

        private data class MoonlightSlice(
            val discovered: List<MoonlightHost>,
            val scanning: Boolean,
            val pairedIds: Set<String>,
            val verifiedIds: Set<String>,
            val takenOverIds: Set<String>,
        )

        private val moonlightSlice =
            combine(
                moonlight.discovered,
                moonlight.isScanning,
                moonlight.remembered,
                moonlight.verifiedHostIds,
                moonlight.takenOverHostIds,
            ) { discovered, scanning, remembered, verified, takenOver ->
                MoonlightSlice(
                    discovered = discovered,
                    scanning = scanning,
                    pairedIds = remembered.filter { it.paired }.mapTo(mutableSetOf()) { it.id },
                    verifiedIds = verified,
                    takenOverIds = takenOver,
                )
            }

        private data class SatelliteLiveSlice(
            val occupancyById: Map<String, SatelliteLiveOccupancy>,
            val diagnosticsById: Map<String, SatelliteLinkDiagnostics>,
            val nowMs: Long,
        )

        @OptIn(ExperimentalCoroutinesApi::class)
        private val satelliteOccupancyFlow: Flow<Map<String, SatelliteLiveOccupancy>> =
            satellite.connections.flatMapLatest(::occupancyMapFlow)

        @OptIn(ExperimentalCoroutinesApi::class)
        private val retryClockFlow: Flow<Long> =
            satellite.linkDiagnostics
                .map(::hasAnyActiveRetry)
                .distinctUntilChanged()
                .flatMapLatest(::retryTickerFor)
                .distinctUntilChanged()

        private val satelliteLiveSlice: Flow<SatelliteLiveSlice> =
            combine(
                satelliteOccupancyFlow,
                satellite.linkDiagnostics,
                retryClockFlow,
                ::SatelliteLiveSlice,
            )

        private data class CardContextSlice(
            val padNames: Map<String, String>,
            val openMouseSlots: Set<String>,
            val mouseWireSlots: Set<String>,
            val liveSlice: SatelliteLiveSlice,
        )

        private val touchpadModesFlow: Flow<Map<String, String>> =
            capabilityComposer.state
                .map(::touchpadModesForCaps)
                .distinctUntilChanged()

        private fun touchpadModesForCaps(caps: Map<String, SlotCapabilities>): Map<String, String> =
            caps.keys.associateWith(capabilityComposer::touchpadWireMode)

        private val cardContext =
            combine(
                gamepadRegistry.devices,
                mouseSurfaceStore.state,
                touchpadModesFlow,
                satelliteLiveSlice,
                ::cardContextOf,
            )

        private fun cardContextOf(
            devices: Map<Int, PhysicalGamepadRegistry.Device>,
            openMouse: Set<String>,
            touchpadModes: Map<String, String>,
            liveSlice: SatelliteLiveSlice,
        ): CardContextSlice {
            val names =
                buildMap {
                    put(VIRTUAL_SLOT_ID, defaultVirtualName)
                    devices.values.forEach { dev -> put(dev.id.toString(), dev.name) }
                }
            val mouseWireSlots =
                names.keys.filterTo(hashSetOf()) { slotId ->
                    (touchpadModes[slotId] ?: capabilityComposer.touchpadWireMode(slotId)) == TOUCHPAD_MODE_MOUSE
                }
            return CardContextSlice(
                padNames = names,
                openMouseSlots = openMouse,
                mouseWireSlots = mouseWireSlots,
                liveSlice = liveSlice,
            )
        }

        internal fun buildUiFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<ConnectionsUiState> =
            combine(
                satBt,
                hub.connections,
                moonlightSlice,
                hostFeatures.state,
                cardContext,
                ::buildConnectionsUi,
            ).distinctUntilChanged()
                .flowOn(computeDispatcher)

        val ui: StateFlow<ConnectionsUiState> =
            buildUiFlow(effectiveComputeDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), ConnectionsUiState.Empty)

        private fun buildConnectionsUi(
            slice: SatBtSlice,
            conns: List<ConnectionSummary>,
            ml: MoonlightSlice,
            features: Map<String, HostFeatureSet>,
            ctxSlice: CardContextSlice,
        ): ConnectionsUiState =
            ConnectionsUiState(
                satelliteRows =
                    satelliteRows(
                        conns = conns,
                        discovered = slice.discovered,
                        features = features,
                        context =
                            SatelliteRowsContext(
                                padNames = ctxSlice.padNames,
                                maxSlotsById = satelliteMaxSlots(conns),
                                openMouseSlots = ctxSlice.openMouseSlots,
                                pointerPadNamesById = satellitePointerPads(conns, ctxSlice),
                                occupancyById = ctxSlice.liveSlice.occupancyById,
                                diagnosticsById = ctxSlice.liveSlice.diagnosticsById,
                                nowMs = ctxSlice.liveSlice.nowMs,
                            ),
                    ),
                bluetoothSummaries = slice.bluetoothSummaries,
                moonlightRows =
                    moonlightRows(
                        conns = conns,
                        discovered = ml.discovered,
                        pairedIds = ml.pairedIds,
                        verifiedIds = ml.verifiedIds,
                        padNames = ctxSlice.padNames,
                        rttMsById = moonlightRttMs(conns),
                        takenOverIds = ml.takenOverIds,
                    ),
                rememberedBtIds = slice.rememberedBtIds,
                scanning = slice.scanning,
                moonlightScanning = ml.scanning,
                lastScanAtMs = null,
                padNames = ctxSlice.padNames,
            )

        private fun satelliteMaxSlots(conns: List<ConnectionSummary>): Map<String, Int> =
            conns
                .filter { it.kind == ConnectionKind.SATELLITE }
                .mapNotNull { conn ->
                    val maxControllers =
                        satellite
                            .get(conn.id)
                            ?.sessionFacts
                            ?.value
                            ?.maxControllers
                    maxControllers?.takeIf { it > 0 }?.let { conn.id to it }
                }.toMap()

        private fun satellitePointerPads(
            conns: List<ConnectionSummary>,
            ctxSlice: CardContextSlice,
        ): Map<String, List<String>> =
            conns
                .filter { it.kind == ConnectionKind.SATELLITE }
                .associate { conn ->
                    conn.id to pointerPadNamesFor(conn, ctxSlice)
                }

        private fun pointerPadNamesFor(
            conn: ConnectionSummary,
            ctxSlice: CardContextSlice,
        ): List<String> =
            conn.boundSlotIds
                .filter { slotId -> slotId !in ctxSlice.openMouseSlots && slotId in ctxSlice.mouseWireSlots }
                .mapNotNull { ctxSlice.padNames[it] }

        private fun moonlightRttMs(conns: List<ConnectionSummary>): Map<String, Long> =
            conns
                .filter { it.kind == ConnectionKind.MOONLIGHT }
                .mapNotNull { conn -> moonlight.get(conn.id)?.controlRoundTripMs()?.let { conn.id to it } }
                .toMap()

        internal suspend fun submitManualSatellite(
            address: ParsedSatelliteAddress,
            onPairingRequired: (DiscoveredServer) -> Unit = ::openSatellitePairing,
        ): CustomConnectionSubmitResult {
            val server =
                DiscoveredServer(
                    name = address.host,
                    ip = address.host,
                    udpPort = address.udpPort,
                    pairPort = address.httpsPort,
                    httpPort = address.httpsPort,
                    source = DiscoverySource.MANUAL,
                )
            return when (val result = satellite.connectManual(server)) {
                is ManualSatelliteConnectResult.Connected -> CustomConnectionSubmitResult.Done
                is ManualSatelliteConnectResult.PairingRequired -> {
                    onPairingRequired(result.server)
                    CustomConnectionSubmitResult.Done
                }
                is ManualSatelliteConnectResult.Failed ->
                    CustomConnectionSubmitResult.Error(
                        connectionErrorWords(result.error, ContextStringLookup(context)).body,
                    )
            }
        }

        internal suspend fun submitManualMoonlight(
            hostPort: ParsedHostPort,
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult =
            when (val result = moonlight.probeAndAddManualHost(hostPort.host, hostPort.port)) {
                is MoonlightManualAddResult.Added -> {
                    if (!result.alreadyPaired) onPairMoonlight(result.host)
                    CustomConnectionSubmitResult.Done
                }
                is MoonlightManualAddResult.Failed ->
                    CustomConnectionSubmitResult.Error(
                        moonlightErrorText(result.error, ContextStringLookup(context)),
                    )
            }

        private val activePairingState = MutableStateFlow<ActivePairingState?>(null)
        internal val activePairing: StateFlow<ActivePairingState?> = activePairingState.asStateFlow()

        internal fun openSatellitePairing(server: DiscoveredServer) {
            val pin = generatePin()
            activePairingState.value = ActivePairingState(server = server, clientPin = pin)
            satellite.requestApproval(server, pin)
        }

        internal fun submitSatellitePairingPin(pin: String) {
            val current = activePairingState.value ?: return
            activePairingState.value = current.copy(submittingPin = true, errorMessage = null)
            satellite.pairWithPin(current.server, pin)
        }

        internal fun retrySatellitePairingApproval() {
            val current = activePairingState.value ?: return
            activePairingState.value =
                current.copy(
                    awaitingApproval = true,
                    remainingSec = PAIRING_COUNTDOWN_SECONDS,
                    errorMessage = null,
                )
            satellite.requestApproval(current.server, current.clientPin)
        }

        internal fun onSatellitePairingError(message: String): Boolean {
            val current = activePairingState.value ?: return false
            activePairingState.value =
                current.copy(
                    submittingPin = false,
                    awaitingApproval = false,
                    wrongPinCount = current.wrongPinCount + 1,
                    errorMessage = message,
                )
            return true
        }

        internal fun dismissSatellitePairing() {
            val active = activePairingState.value
            activePairingState.value = null
            active?.server?.let { satellite.cancelPairing(satelliteConnectionIdFor(it)) }
        }

        internal fun tickSatellitePairing() {
            activePairingState.update { current ->
                if (current == null || !current.awaitingApproval || current.remainingSec <= 0) return@update current
                val next = current.remainingSec - 1
                current.copy(remainingSec = next, awaitingApproval = next > 0)
            }
        }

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

private fun occupancyMapFlow(conns: Map<String, SatelliteConnection>): Flow<Map<String, SatelliteLiveOccupancy>> {
    if (conns.isEmpty()) return flowOf(emptyMap())
    val flows =
        conns.map { (id, conn) ->
            conn.occupancy.map { occ -> if (occ != null) id to occ else null }
        }
    return combine(flows) { pairs -> pairs.filterNotNull().toMap() }
}

private fun hasAnyActiveRetry(diagnostics: Map<String, SatelliteLinkDiagnostics>): Boolean = diagnostics.values.any { it.retryAtMs != null }

private fun retryTickerFor(hasActiveRetry: Boolean): Flow<Long> {
    if (!hasActiveRetry) return flowOf(0L)
    return flow {
        while (true) {
            emit((System.currentTimeMillis() / RETRY_TICK_MS) * RETRY_TICK_MS)
            delay(RETRY_TICK_MS)
        }
    }
}

private const val RETRY_TICK_MS = 1000L
private const val PAIRING_COUNTDOWN_SECONDS = 120
