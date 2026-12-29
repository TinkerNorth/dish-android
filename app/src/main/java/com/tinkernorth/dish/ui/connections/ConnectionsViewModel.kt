// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostTelemetryStore
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DishDispatchers
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.UniversalHostProbeService
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.main.resolveComputeDispatcher
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

class ConnectionsHostSources
    internal constructor(
        val satellite: SatelliteConnectionManager,
        val moonlight: MoonlightConnectionManager,
        val store: ConnectionStore,
        val hostFeatures: SatelliteHostFeaturesStore,
        val hostTelemetry: HostTelemetryStore,
        val rememberedMacs: RememberedMacStore? = null,
        val hostProber: UniversalHostProbeService? = null,
    ) {
        @Inject
        constructor(
            satellite: SatelliteConnectionManager,
            moonlight: MoonlightConnectionManager,
            store: ConnectionStore,
            hostFeatures: SatelliteHostFeaturesStore,
            hostTelemetry: HostTelemetryStore,
            rememberedMacs: Provider<RememberedMacStore>,
            hostProber: Provider<UniversalHostProbeService>,
        ) : this(
            satellite = satellite,
            moonlight = moonlight,
            store = store,
            hostFeatures = hostFeatures,
            hostTelemetry = hostTelemetry,
            rememberedMacs = rememberedMacs.get(),
            hostProber = hostProber.get(),
        )
    }

@HiltViewModel
class ConnectionsViewModel
    internal constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val hosts: ConnectionsHostSources,
        gamepadRegistry: PhysicalGamepadRegistry,
        mouseSurfaceStore: MouseSurfaceStore,
        private val capabilityComposer: CapabilityComposer,
        defaultDispatcher: CoroutineDispatcher? = null,
    ) : ViewModel() {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            hub: ConnectionCoordinator,
            hosts: ConnectionsHostSources,
            gamepadRegistry: PhysicalGamepadRegistry,
            mouseSurfaceStore: MouseSurfaceStore,
            capabilityComposer: CapabilityComposer,
            dispatchers: DishDispatchers,
        ) : this(
            context = context,
            hub = hub,
            hosts = hosts,
            gamepadRegistry = gamepadRegistry,
            mouseSurfaceStore = mouseSurfaceStore,
            capabilityComposer = capabilityComposer,
            defaultDispatcher = dispatchers.default,
        )

        private val satellite: SatelliteConnectionManager get() = hosts.satellite
        private val moonlight: MoonlightConnectionManager get() = hosts.moonlight
        private val store: ConnectionStore get() = hosts.store
        private val hostFeatures: SatelliteHostFeaturesStore get() = hosts.hostFeatures

        private val defaultVirtualName: String = context.getString(R.string.default_virtual_controller_name)
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope, defaultDispatcher)
        private val isTelevision: Boolean = runCatching { context.isTelevision() }.getOrDefault(false)

        private val manualForms = ManualHostFormCoordinator(context, hub, hosts)

        private data class SatBtSlice(
            val discovered: List<DiscoveredServer>,
            val rememberedBtIds: Set<String>,
            val scanning: Boolean,
        )

        private val satBt: Flow<SatBtSlice> =
            combine(
                satellite.discoveredServers,
                satellite.isScanning,
                store.rememberedBtFlow,
            ) { discovered, scanning, rememberedBt ->
                SatBtSlice(
                    discovered = discovered,
                    rememberedBtIds = rememberedBt.mapTo(mutableSetOf()) { it.id },
                    scanning = scanning,
                )
            }.distinctUntilChanged()

        private data class MoonlightSlice(
            val discovered: List<MoonlightHost>,
            val scanning: Boolean,
            val pairedIds: Set<String>,
            val verifiedIds: Set<String>,
            val takenOverIds: Set<String>,
        )

        private val moonlightSlice: Flow<MoonlightSlice> =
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
            }.distinctUntilChanged()

        private data class SatelliteLiveSlice(
            val occupancyById: Map<String, SatelliteLiveOccupancy>,
            val diagnosticsById: Map<String, SatelliteLinkDiagnostics>,
        )

        @OptIn(ExperimentalCoroutinesApi::class)
        private val satelliteOccupancyFlow: Flow<Map<String, SatelliteLiveOccupancy>> =
            satellite.connections
                .flatMapLatest(::occupancyMapFlow)
                .distinctUntilChanged()

        private val satelliteLiveSlice: Flow<SatelliteLiveSlice> =
            combine(satelliteOccupancyFlow, satellite.linkDiagnostics, ::SatelliteLiveSlice)
                .distinctUntilChanged()

        private data class CardContextSlice(
            val padNames: Map<String, String>,
            val openMouseSlots: Set<String>,
            val mouseWireSlots: Set<String>,
            val liveSlice: SatelliteLiveSlice,
        )

        private val padNamesFlow: Flow<Map<String, String>> =
            gamepadRegistry.devices
                .map(::padNamesForDevices)
                .distinctUntilChanged()

        private val telemetryProjector = ConnectionsTelemetryProjector(context, hub, hosts, padNamesFlow)

        private val touchpadModesFlow: Flow<Map<String, String>> =
            capabilityComposer.state
                .map(::touchpadModesForCaps)
                .distinctUntilChanged()

        private fun padNamesForDevices(devices: Map<Int, PhysicalGamepadRegistry.Device>): Map<String, String> =
            buildMap(devices.size + 1) {
                put(VIRTUAL_SLOT_ID, defaultVirtualName)
                devices.values.forEach { dev -> put(dev.id.toString(), dev.name) }
            }

        private fun touchpadModesForCaps(caps: Map<String, SlotCapabilities>): Map<String, String> =
            caps.keys.associateWith(capabilityComposer::touchpadWireMode)

        private val cardContext: Flow<CardContextSlice> =
            combine(padNamesFlow, mouseSurfaceStore.state, touchpadModesFlow, satelliteLiveSlice, ::cardContextOf)
                .distinctUntilChanged()

        private fun cardContextOf(
            names: Map<String, String>,
            openMouse: Set<String>,
            touchpadModes: Map<String, String>,
            liveSlice: SatelliteLiveSlice,
        ): CardContextSlice {
            val mouseWireSlots =
                names.keys.filterTo(hashSetOf()) { slotId ->
                    (touchpadModes[slotId] ?: capabilityComposer.touchpadWireMode(slotId)) == TOUCHPAD_MODE_MOUSE
                }
            return CardContextSlice(names, openMouse, mouseWireSlots, liveSlice)
        }

        fun rememberedMacFor(connectionId: String): String? = hosts.rememberedMacs?.macFor(connectionId)

        internal fun buildUiFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<ConnectionsUiState> =
            combine(satBt, hub.connections, moonlightSlice, hostFeatures.state, cardContext, ::buildConnectionsUi)
                .distinctUntilChanged()
                .flowOn(computeDispatcher)

        val ui: StateFlow<ConnectionsUiState> =
            buildUiFlow(effectiveComputeDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ConnectionsUiState.Empty)

        fun pcStatusTelemetryFor(connectionId: String): Flow<PcStatusTelemetry> = telemetryProjector.pcStatusTelemetryFor(connectionId)

        fun pcSessionTelemetryFor(connectionId: String): Flow<PcSessionTelemetry> = telemetryProjector.pcSessionTelemetryFor(connectionId)

        fun pcDetailTelemetryFor(connectionId: String): Flow<PcLiveDetailTelemetry> = telemetryProjector.pcDetailTelemetryFor(connectionId)

        private fun buildConnectionsUi(
            slice: SatBtSlice,
            conns: List<ConnectionSummary>,
            ml: MoonlightSlice,
            features: Map<String, HostFeatureSet>,
            ctxSlice: CardContextSlice,
        ): ConnectionsUiState {
            val preferred =
                hosts.rememberedMacs
                    ?.state
                    ?.value
                    ?.preferredProtocolByHostId
                    .orEmpty()
            val (dedupSatDiscovered, dedupMlDiscovered) =
                deduplicateDiscoveredPeers(slice.discovered, ml.discovered, conns, ml.pairedIds, preferred)
            val base =
                ConnectionsUiState(
                    satelliteRows =
                        satelliteRows(
                            conns = conns,
                            discovered = dedupSatDiscovered,
                            features = features,
                            context =
                                SatelliteRowsContext(
                                    padNames = ctxSlice.padNames,
                                    maxSlotsById = satelliteMaxSlots(conns),
                                    openMouseSlots = ctxSlice.openMouseSlots,
                                    pointerPadNamesById = satellitePointerPads(conns, ctxSlice),
                                    occupancyById = ctxSlice.liveSlice.occupancyById,
                                    diagnosticsById = ctxSlice.liveSlice.diagnosticsById,
                                ),
                        ),
                    bluetoothSummaries = bluetoothSummaries(conns),
                    moonlightRows =
                        moonlightRows(
                            conns = conns,
                            discovered = dedupMlDiscovered,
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
            return filterConnectionsUiForPlatform(base, isTelevision = isTelevision)
        }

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
                    conn.id to
                        conn.boundSlotIds
                            .filter { slotId -> slotId !in ctxSlice.openMouseSlots && slotId in ctxSlice.mouseWireSlots }
                            .mapNotNull { ctxSlice.padNames[it] }
                }

        private fun moonlightRttMs(conns: List<ConnectionSummary>): Map<String, Long> =
            conns
                .filter { it.kind == ConnectionKind.MOONLIGHT }
                .mapNotNull { conn -> moonlight.get(conn.id)?.controlRoundTripMs()?.let { conn.id to it } }
                .toMap()

        internal suspend fun submitManualSatellite(
            address: ParsedSatelliteAddress,
            onPairingRequired: (DiscoveredServer) -> Unit,
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult = manualForms.submitManualSatellite(address, onPairingRequired, onPairMoonlight)

        internal suspend fun submitManualMoonlight(
            hostPort: ParsedHostPort,
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult = manualForms.submitManualMoonlight(hostPort, onPairMoonlight)

        internal suspend fun updateRememberedSatelliteAddress(
            connectionId: String,
            address: ParsedSatelliteAddress,
            onHostIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
            onPairingRequired: (DiscoveredServer) -> Unit,
        ): CustomConnectionSubmitResult =
            manualForms.updateRememberedSatelliteAddress(connectionId, address, onHostIdChanged, onPairingRequired)

        internal suspend fun updateRememberedMoonlightAddress(
            connectionId: String,
            hostPort: ParsedHostPort,
            onHostIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult =
            manualForms.updateRememberedMoonlightAddress(connectionId, hostPort, onHostIdChanged, onPairMoonlight)

        internal fun rememberedSatelliteAddressPrefill(connectionId: String): Pair<String, String>? =
            manualForms.rememberedSatelliteAddressPrefill(connectionId)

        internal fun rememberedMoonlightAddressPrefill(connectionId: String): String? =
            manualForms.rememberedMoonlightAddressPrefill(connectionId)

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

@Immutable
data class PcLiveDetailTelemetry(
    val isLive: Boolean = false,
    val rttMs: Long? = null,
    val protocolVersion: Int? = null,
    val backendAvailable: Boolean? = null,
    val ownSlots: Int = 0,
    val otherSlots: Int = 0,
    val maxSlots: Int = 0,
)

private fun occupancyMapFlow(conns: Map<String, SatelliteConnection>): Flow<Map<String, SatelliteLiveOccupancy>> {
    if (conns.isEmpty()) return flowOf(emptyMap())
    val flows =
        conns.map { (id, conn) ->
            conn.occupancy.map { occ -> if (occ != null) id to occ else null }
        }
    return combine(flows) { pairs -> pairs.filterNotNull().toMap() }
}

private const val STOP_TIMEOUT_MS = 5_000L

/** On a TV (`D-97`/`D-98`), Bluetooth HID gadget hosts are omitted while Satellite and Moonlight/Sunshine/Apollo/Wolf PCs appear. */
internal fun filterConnectionsUiForPlatform(
    ui: ConnectionsUiState,
    isTelevision: Boolean,
): ConnectionsUiState =
    if (!isTelevision) {
        ui
    } else {
        ui.copy(
            bluetoothSummaries = emptyList(),
            rememberedBtIds = emptySet(),
        )
    }
