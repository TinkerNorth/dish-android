// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostLiveTelemetry
import com.tinkernorth.dish.composer.HostTelemetryStore
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.isSatelliteBackendUnavailable
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.UniversalHostProber
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.UniversalHostProbeService
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.connection.nextDistinctPairingPin
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.resolveCardText
import com.tinkernorth.dish.ui.main.resolveComputeDispatcher
import com.tinkernorth.dish.ui.screens.ActivePairingState
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.reducePairingError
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
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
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
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val hosts: ConnectionsHostSources,
        gamepadRegistry: PhysicalGamepadRegistry,
        mouseSurfaceStore: MouseSurfaceStore,
        private val capabilityComposer: CapabilityComposer,
    ) : ViewModel() {
        private val satellite: SatelliteConnectionManager get() = hosts.satellite
        private val moonlight: MoonlightConnectionManager get() = hosts.moonlight
        private val store: ConnectionStore get() = hosts.store
        private val hostFeatures: SatelliteHostFeaturesStore get() = hosts.hostFeatures
        private val hostTelemetry: HostTelemetryStore get() = hosts.hostTelemetry

        private val defaultVirtualName: String = context.getString(R.string.default_virtual_controller_name)
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope)
        private val isTelevision: Boolean = runCatching { context.isTelevision() }.getOrDefault(false)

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
            combine(
                satelliteOccupancyFlow,
                satellite.linkDiagnostics,
                ::SatelliteLiveSlice,
            ).distinctUntilChanged()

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
            combine(
                padNamesFlow,
                mouseSurfaceStore.state,
                touchpadModesFlow,
                satelliteLiveSlice,
                ::cardContextOf,
            ).distinctUntilChanged()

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
            return CardContextSlice(
                padNames = names,
                openMouseSlots = openMouse,
                mouseWireSlots = mouseWireSlots,
                liveSlice = liveSlice,
            )
        }

        fun rememberedMacFor(connectionId: String): String? = hosts.rememberedMacs?.macFor(connectionId)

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
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ConnectionsUiState.Empty)

        /**
         * O(visible) per-host live RTT leaf backed by [HostTelemetryStore]. Only wakes the
         * subscribed host card's status row when RTT changes, and stops polling 5 s after
         * the last host card leaves composition.
         */
        fun pcStatusTelemetryFor(connectionId: String): Flow<PcStatusTelemetry> =
            hostTelemetry
                .telemetryFor(connectionId)
                .map(::statusTelemetryOf)
                .distinctUntilChanged()

        /**
         * O(visible) per-host live session & occupancy leaf backed by [HostTelemetryStore].
         * Exposes live `ownSlots`, `otherSlots`, `maxSlots`, `showSlotMeter`, raw `retryAtMs`
         * deadline, and localized `occupancySummary` without rebuilding [ConnectionsUiState].
         */
        fun pcSessionTelemetryFor(connectionId: String): Flow<PcSessionTelemetry> =
            combine(
                hostTelemetry.telemetryFor(connectionId),
                summaryFlowFor(connectionId),
                padNamesFlow,
                ::sessionTelemetryOf,
            ).distinctUntilChanged()

        /**
         * O(visible) live telemetry leaf for [PcDetailScreen] carrying RTT, protocol version,
         * backend availability, and active slot occupancy without rebuilding [ConnectionsUiState].
         */
        fun pcDetailTelemetryFor(connectionId: String): Flow<PcLiveDetailTelemetry> =
            combine(
                hostTelemetry.telemetryFor(connectionId),
                summaryFlowFor(connectionId),
                hostFeatures.state.map { it[connectionId] }.distinctUntilChanged(),
                ::detailTelemetryOf,
            ).distinctUntilChanged()

        private fun detailTelemetryOf(
            live: HostLiveTelemetry?,
            summary: ConnectionSummary?,
            features: HostFeatureSet?,
        ): PcLiveDetailTelemetry {
            val isLive = summary?.live == LinkState.Connected || summary?.live == LinkState.Unstable
            if (!isLive || summary.kind == ConnectionKind.BLUETOOTH) {
                return PcLiveDetailTelemetry(isLive = false)
            }
            val ownSlots = ownSlotsFor(summary.kind, live, summary)
            val otherSlots = if (summary.kind == ConnectionKind.SATELLITE) live?.otherSlots ?: 0 else 0
            val maxSlots = maxSlotsFor(summary.kind, live)
            val satConn = if (summary.kind == ConnectionKind.SATELLITE) satellite.get(summary.id) else null
            val protocolVersion =
                satConn
                    ?.sessionFacts
                    ?.value
                    ?.protocolVersion
                    ?.takeIf { it > 0 }
                    ?: features?.protocolVersion?.takeIf { it > 0 }
            val backendAvailable =
                if (summary.kind == ConnectionKind.SATELLITE) {
                    !isSatelliteBackendUnavailable(
                        capabilitiesBackendUnavailable = features?.backendUnavailable == true,
                        ackBackendAvailable = live?.ackBackendAvailable,
                        ackActiveControllers = live?.ackActiveControllers ?: 0,
                    )
                } else {
                    null
                }
            return PcLiveDetailTelemetry(
                isLive = true,
                rttMs = live?.rttMs,
                protocolVersion = protocolVersion,
                backendAvailable = backendAvailable,
                ownSlots = ownSlots,
                otherSlots = otherSlots,
                maxSlots = maxSlots,
            )
        }

        private fun summaryFlowFor(connectionId: String): Flow<ConnectionSummary?> =
            hub.connections
                .map { conns -> conns.firstOrNull { it.id == connectionId } }
                .distinctUntilChanged()

        private fun statusTelemetryOf(live: HostLiveTelemetry?): PcStatusTelemetry {
            val rtt = live?.rttMs
            return PcStatusTelemetry(
                rttMs = rtt,
                latencyText = rtt?.let { String.format(Locale.ROOT, "%d ms", it) },
            )
        }

        private fun sessionTelemetryOf(
            live: HostLiveTelemetry?,
            summary: ConnectionSummary?,
            padNames: Map<String, String>,
        ): PcSessionTelemetry {
            val kind = summary?.kind
            val online = summary?.live == LinkState.Connected
            val ownSlots = ownSlotsFor(kind, live, summary)
            val otherSlots = if (online && kind == ConnectionKind.SATELLITE) live?.otherSlots ?: 0 else 0
            val maxSlots = maxSlotsFor(kind, live)
            val showSlotMeter = online && maxSlots > 0 && kind != ConnectionKind.BLUETOOTH
            return PcSessionTelemetry(
                ownSlots = ownSlots,
                otherSlots = otherSlots,
                maxSlots = maxSlots,
                showSlotMeter = showSlotMeter,
                retryAtMs = live?.retryAtMs,
                occupancySummary = occupancySummaryFor(online, summary, padNames, ownSlots, maxSlots, otherSlots),
            )
        }

        private fun ownSlotsFor(
            kind: ConnectionKind?,
            live: HostLiveTelemetry?,
            summary: ConnectionSummary?,
        ): Int =
            when (kind) {
                ConnectionKind.MOONLIGHT -> maxOf(live?.ownSlots ?: 0, summary?.boundSlotIds?.size ?: 0)
                ConnectionKind.SATELLITE, ConnectionKind.BLUETOOTH -> summary?.registeredSlotIds?.size ?: 0
                null -> live?.ownSlots ?: 0
            }

        private fun maxSlotsFor(
            kind: ConnectionKind?,
            live: HostLiveTelemetry?,
        ): Int =
            when (kind) {
                ConnectionKind.SATELLITE -> live?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_SLOTS
                ConnectionKind.MOONLIGHT -> live?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_MOONLIGHT_SLOTS
                ConnectionKind.BLUETOOTH -> 0
                null -> live?.maxSlots ?: 0
            }

        private fun occupancySummaryFor(
            online: Boolean,
            summary: ConnectionSummary?,
            padNames: Map<String, String>,
            ownSlots: Int,
            maxSlots: Int,
            otherSlots: Int,
        ): String? {
            if (!online || summary == null || summary.kind == ConnectionKind.BLUETOOTH) return null
            val boundPadNames = summary.registeredSlotIds.mapNotNull { padNames[it] }
            return onlineSessionValue(boundPadNames, ownSlots, maxSlots, otherSlots)
                .text
                ?.let { spec -> resolveCardText(context, spec) }
        }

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
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult {
            val isDefaultPorts =
                address.httpsPort == UniversalHostProber.DEFAULT_SATELLITE_PORT &&
                    address.udpPort == DEFAULT_SATELLITE_UDP_PORT
            if (isDefaultPorts) {
                val probed = hosts.hostProber?.probe(address.host)
                if (probed != null && probed.protocol != HostProtocolKind.SATELLITE) {
                    return submitManualMoonlight(
                        ParsedHostPort(probed.host, probed.port, isIpv6 = isIpv6Literal(probed.host)),
                        onPairMoonlight,
                    )
                }
            }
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

        internal suspend fun updateRememberedSatelliteAddress(
            connectionId: String,
            address: ParsedSatelliteAddress,
            onHostIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
            onPairingRequired: (DiscoveredServer) -> Unit = ::openSatellitePairing,
        ): CustomConnectionSubmitResult =
            when (
                val result =
                    satellite.updateRememberedAddress(
                        connectionId = connectionId,
                        host = address.host,
                        udpPort = address.udpPort,
                        httpPort = address.httpsPort,
                        pairPort = address.httpsPort,
                        beforeReconnect = hub::retargetConnectionBindings,
                    )
            ) {
                is ManualSatelliteConnectResult.Connected -> {
                    if (result.connectionId != connectionId) onHostIdChanged(connectionId, result.connectionId)
                    CustomConnectionSubmitResult.Done
                }
                is ManualSatelliteConnectResult.PairingRequired -> {
                    val nextId = satelliteConnectionIdFor(result.server)
                    if (nextId != connectionId) onHostIdChanged(connectionId, nextId)
                    onPairingRequired(result.server)
                    CustomConnectionSubmitResult.Done
                }
                is ManualSatelliteConnectResult.Failed ->
                    CustomConnectionSubmitResult.Error(
                        connectionErrorWords(result.error, ContextStringLookup(context)).body,
                    )
            }

        internal suspend fun updateRememberedMoonlightAddress(
            connectionId: String,
            hostPort: ParsedHostPort,
            onHostIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
            onPairMoonlight: (MoonlightHost) -> Unit = ::pairMoonlight,
        ): CustomConnectionSubmitResult =
            when (
                val result =
                    moonlight.updateRememberedAddress(
                        oldHostId = connectionId,
                        address = hostPort.host,
                        httpPort = hostPort.port,
                        beforeRemoveOld = hub::retargetConnectionBindings,
                    )
            ) {
                is MoonlightManualAddResult.Added -> {
                    if (result.host.id != connectionId) onHostIdChanged(connectionId, result.host.id)
                    if (!result.alreadyPaired) onPairMoonlight(result.host)
                    CustomConnectionSubmitResult.Done
                }
                is MoonlightManualAddResult.Failed ->
                    CustomConnectionSubmitResult.Error(
                        moonlightErrorText(result.error, ContextStringLookup(context)),
                    )
            }

        internal fun rememberedSatelliteAddressPrefill(connectionId: String): Pair<String, String>? {
            val remembered = store.remembered().firstOrNull { it.id == connectionId } ?: return null
            val hostPort =
                if (remembered.httpPort > 0 && remembered.httpPort != DEFAULT_SATELLITE_HTTP_PORT) {
                    "${remembered.ip}:${remembered.httpPort}"
                } else {
                    remembered.ip
                }
            val udp =
                if (remembered.udpPort > 0 && remembered.udpPort != DEFAULT_SATELLITE_UDP_PORT) {
                    remembered.udpPort.toString()
                } else {
                    ""
                }
            return hostPort to udp
        }

        internal fun rememberedMoonlightAddressPrefill(connectionId: String): String? {
            val host = moonlight.rememberedHost(connectionId) ?: return null
            return if (host.httpPort > 0 && host.httpPort != MoonlightHost.DEFAULT_HTTP_PORT) {
                "${host.address}:${host.httpPort}"
            } else {
                host.address
            }
        }

        private val activePairingState = MutableStateFlow<ActivePairingState?>(null)
        internal val activePairing: StateFlow<ActivePairingState?> = activePairingState.asStateFlow()

        private val activePairingDeadline = MutableStateFlow<Long?>(null)
        internal val activePairingExpiresAtElapsedMs: StateFlow<Long?> = activePairingDeadline.asStateFlow()

        internal fun openSatellitePairing(server: DiscoveredServer) {
            val targetId = satelliteConnectionIdFor(server)
            val now = SystemClock.elapsedRealtime()
            if (activePairingState.value?.isActiveFor(targetId, now) == true) return
            val pin = generatePin()
            val deadline = now + PAIRING_COUNTDOWN_MS
            activePairingDeadline.value = deadline
            activePairingState.value =
                ActivePairingState(
                    server = server,
                    clientPin = pin,
                    expiresAtElapsedMs = deadline,
                )
            satellite.requestApproval(server, pin)
        }

        internal fun submitSatellitePairingPin(pin: String) {
            val current = activePairingState.value ?: return
            activePairingState.value = current.copy(submittingPin = true, errorMessage = null)
            satellite.pairWithPin(current.server, pin)
        }

        internal fun retrySatellitePairingApproval() {
            val current = activePairingState.value ?: return
            val nextPin = nextDistinctPairingPin(current.clientPin)
            val deadline = SystemClock.elapsedRealtime() + PAIRING_COUNTDOWN_MS
            activePairingDeadline.value = deadline
            activePairingState.value =
                current.copy(
                    clientPin = nextPin,
                    awaitingApproval = true,
                    expiresAtElapsedMs = deadline,
                    errorMessage = null,
                )
            satellite.requestApproval(current.server, nextPin)
        }

        internal fun onSatellitePairingError(
            message: String,
            error: ConnectionError? = null,
        ): Boolean {
            val current = activePairingState.value ?: return false
            val next = reducePairingError(current, message, error)
            activePairingDeadline.value = next.expiresAtElapsedMs
            activePairingState.value = next
            return true
        }

        internal fun dismissSatellitePairing() {
            val active = activePairingState.value
            activePairingDeadline.value = null
            activePairingState.value = null
            active?.server?.let { satellite.cancelPairing(satelliteConnectionIdFor(it)) }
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
private const val PAIRING_COUNTDOWN_SECONDS = 120
private const val PAIRING_COUNTDOWN_MS = PAIRING_COUNTDOWN_SECONDS * 1_000L
private const val DEFAULT_SATELLITE_HTTP_PORT = 9443
private const val DEFAULT_SATELLITE_UDP_PORT = 9876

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
