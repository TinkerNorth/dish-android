// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.satelliteLinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.ConnectIntent
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightError
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.connections.MoonlightPinPrompt
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.moonlightTrustFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val EVENT_BUFFER = 4

// Stage 3 destination. Thin orchestration over SatelliteConnectionManager:
// 3A is a local path pick; 3B drives discovery + the manager's connect/auto-
// reconnect; 3C reuses PairPinDialog and the manager's pairWithPin/requestApproval.
// The host list is derived by combining the manager's discovered servers with
// its live connections + stale set, reusing the same FSM->LinkState mapping the
// dashboard composer uses so both screens agree by construction. Discovered
// servers carry the DiscoveredServer the pair/connect calls need; the composer's
// ConnectionSummary does not, which is why this maps from the manager directly.
@HiltViewModel
class SetupConnectionViewModel
    @Inject
    constructor(
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val hub: ConnectionCoordinator,
        private val hostFeaturesStore: SatelliteHostFeaturesStore,
    ) : ViewModel() {
        enum class Step { PATH, SATELLITE, MOONLIGHT }

        data class Host(
            val id: String,
            val name: String,
            val link: LinkState,
            val server: DiscoveredServer,
            val compat: DishProtocolCompat = DishProtocolCompat.UNKNOWN,
            val holdsPairing: Boolean = true,
        )

        // A Moonlight host is picked, never connected: pairing is remembered trust and the
        // session belongs to the binding, so the row carries the trust word and nothing live.
        data class MoonlightRow(
            val id: String,
            val name: String,
            val trust: MoonlightTrustState,
        )

        data class State(
            val step: Step = Step.PATH,
            val scanning: Boolean = false,
            val hosts: List<Host> = emptyList(),
            val moonlightHosts: List<MoonlightRow> = emptyList(),
            val moonlightScanning: Boolean = false,
        )

        sealed interface Event {
            // 3C: the tapped host has no pairing key; open the reused PIN dialog.
            data class ShowPairing(
                val server: DiscoveredServer,
            ) : Event

            // A satellite reached Connected/Unstable: hand off to the configure step.
            data class Connected(
                val hostId: String,
            ) : Event

            data class Error(
                val error: ConnectionError,
            ) : Event

            data class MoonlightFailure(
                val error: MoonlightError,
            ) : Event
        }

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state.asStateFlow()

        private val _events = MutableSharedFlow<Event>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<Event> = _events.asSharedFlow()

        private val _moonlightPin = MutableStateFlow<MoonlightPinPrompt?>(null)
        val moonlightPin: StateFlow<MoonlightPinPrompt?> = _moonlightPin.asStateFlow()

        private var moonlightPairingJob: Job? = null
        private var pairingMoonlightHostId: String? = null

        // Hosts we've kicked an auto-reconnect for, so a remembered host that
        // reappears mid-scan only fires one silent reconnect (the row then reads
        // "Reconnecting" off its Connecting LinkState).
        private val autoReconnected = mutableSetOf<String>()

        // The host the user is actively pairing/connecting, so the Connected
        // hand-off fires once for their tap and not for every background session.
        private var pendingHostId: String? = null

        init {
            // Live link state must come from the coordinator: it flattens each
            // session's nested state flow, whereas satellite.connections is a map
            // whose identity doesn't change when a session goes Connecting -> Live,
            // so combining on it alone never observes a pairing actually complete.
            combine(
                satellite.discoveredServers,
                hub.connections,
                satellite.connections,
                satellite.staleSatelliteIds,
                hostFeaturesStore.state,
            ) { discovered, summaries, conns, stale, features ->
                buildHosts(discovered, summaries, conns, stale, features)
            }.onEach { hosts -> onHosts(hosts) }.launchIn(viewModelScope)

            satellite.isScanning
                .onEach { scanning -> _state.update { it.copy(scanning = scanning) } }
                .launchIn(viewModelScope)

            satellite.events
                .onEach { onConnectionEvent(it) }
                .launchIn(viewModelScope)

            combine(
                hub.connections,
                moonlight.remembered,
                moonlight.verifiedHostIds,
            ) { summaries, remembered, verified ->
                buildMoonlightRows(summaries, remembered.filter { it.paired }.mapTo(mutableSetOf()) { it.id }, verified)
            }.onEach { rows -> _state.update { it.copy(moonlightHosts = rows) } }
                .launchIn(viewModelScope)

            moonlight.isScanning
                .onEach { scanning -> _state.update { it.copy(moonlightScanning = scanning) } }
                .launchIn(viewModelScope)

            moonlight.events
                .onEach { onMoonlightEvent(it) }
                .launchIn(viewModelScope)
        }

        // 3A: Satellite path stays on this screen and starts discovery; the
        // Activity routes the Bluetooth-host pick to its own branch.
        fun chooseSatellite(triggerScan: Boolean = true) {
            if (_state.value.step == Step.SATELLITE) return
            _state.update { it.copy(step = Step.SATELLITE) }
            if (triggerScan) startDiscovery()
        }

        fun startDiscovery() = satellite.startDiscovery()

        // 3A: the Moonlight path lists hosts here and hands the picked one straight to
        // configure. Pairing is not a gate: a binding is a durable intent and the session
        // section on the next screen is where trust is verified and repaired.
        fun chooseMoonlight(triggerScan: Boolean = true) {
            if (_state.value.step == Step.MOONLIGHT) return
            _state.update { it.copy(step = Step.MOONLIGHT) }
            if (triggerScan) startMoonlightDiscovery()
        }

        fun startMoonlightDiscovery() = moonlight.startDiscovery()

        /** Rescans both LAN transports cleanly when requested on the destination step. */
        fun rescanAll() {
            satellite.startDiscovery()
            moonlight.startDiscovery()
        }

        suspend fun connectManualSatellite(address: ParsedSatelliteAddress): ManualSatelliteConnectResult {
            val server =
                DiscoveredServer(
                    name = address.host,
                    ip = address.host,
                    udpPort = address.udpPort,
                    pairPort = address.httpsPort,
                    httpPort = address.httpsPort,
                    source = DiscoverySource.MANUAL,
                )
            val result = satellite.connectManual(server)
            when (result) {
                is ManualSatelliteConnectResult.Connected -> {
                    pendingHostId = null
                    emit(Event.Connected(result.connectionId))
                }
                is ManualSatelliteConnectResult.PairingRequired -> {
                    pendingHostId = satelliteConnectionIdFor(result.server)
                    _state.update { it.copy(step = Step.SATELLITE) }
                    emit(Event.ShowPairing(result.server))
                }
                is ManualSatelliteConnectResult.Failed -> Unit
            }
            return result
        }

        suspend fun connectManualMoonlight(hostPort: ParsedHostPort): MoonlightManualAddResult {
            val result = moonlight.probeAndAddManualHost(hostPort.host, hostPort.port)
            if (result is MoonlightManualAddResult.Added) {
                _state.update { it.copy(step = Step.MOONLIGHT) }
                if (result.alreadyPaired) {
                    emit(Event.Connected(result.host.id))
                } else {
                    pairMoonlight(result.host)
                }
            }
            return result
        }

        fun pairMoonlight(host: MoonlightHost) {
            moonlightPairingJob?.cancel()
            pairingMoonlightHostId = host.id
            moonlightPairingJob = viewModelScope.launch { pairMoonlightHost(host) }
        }

        fun cancelMoonlightPairing() {
            moonlightPairingJob?.cancel()
            moonlightPairingJob = null
            pairingMoonlightHostId = null
            _moonlightPin.value = null
        }

        private suspend fun pairMoonlightHost(host: MoonlightHost) {
            val pairing = currentCoroutineContext().job
            try {
                coroutineScope {
                    val pins =
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            moonlight.events.collect { onMoonlightPairingEvent(host.id, it) }
                        }
                    val paired = moonlight.pairHost(host)
                    pins.cancel()
                    if (paired && pairingMoonlightHostId == host.id) {
                        pairingMoonlightHostId = null
                        emit(Event.Connected(host.id))
                    }
                }
            } finally {
                if (moonlightPairingJob == pairing) {
                    _moonlightPin.value = null
                    if (pairingMoonlightHostId == host.id) pairingMoonlightHostId = null
                }
            }
        }

        private fun onMoonlightPairingEvent(
            hostId: String,
            event: MoonlightConnectionEvent,
        ) {
            if (event is MoonlightConnectionEvent.PairingPinReady && event.host.id == hostId) {
                _moonlightPin.value = MoonlightPinPrompt(hostName = event.host.name, pin = event.pin)
            }
        }

        fun onMoonlightHostTapped(id: String) = emit(Event.Connected(id))

        // 3B/3C: a paired/ready host connects; an unpaired one promotes to the
        // PIN dialog. A live host short-circuits straight to the hand-off.
        fun onHostTapped(id: String) {
            val host = _state.value.hosts.firstOrNull { it.id == id } ?: return
            pendingHostId = id
            when (host.link) {
                LinkState.Connected, LinkState.Unstable -> emit(Event.Connected(id))
                LinkState.Stale -> emit(Event.ShowPairing(host.server))
                else -> satellite.connect(host.server, ConnectIntent.USER_INITIATED)
            }
        }

        fun pairWithPin(
            server: DiscoveredServer,
            pin: String,
        ) {
            pendingHostId = satelliteConnectionIdFor(server)
            satellite.pairWithPin(server, pin)
        }

        fun requestApproval(
            server: DiscoveredServer,
            clientPin: String,
        ) {
            pendingHostId = satelliteConnectionIdFor(server)
            satellite.requestApproval(server, clientPin)
        }

        fun cancelPairing(server: DiscoveredServer) {
            val id = satelliteConnectionIdFor(server)
            if (pendingHostId == id) pendingHostId = null
            satellite.cancelPairing(id)
        }

        // Back from the satellite list rewinds to the path pick; the path pick
        // itself is the screen's root (Activity finishes).
        fun back(): Boolean =
            when (_state.value.step) {
                Step.SATELLITE, Step.MOONLIGHT -> {
                    _state.update { it.copy(step = Step.PATH) }
                    true
                }
                Step.PATH -> false
            }

        private fun onHosts(hosts: List<Host>) {
            _state.update { it.copy(hosts = hosts) }
            // A remembered host reappearing on Wi-Fi reconnects itself once; the
            // manager skips the pair handshake when it already holds the key.
            hosts.forEach { host ->
                if (host.holdsPairing && host.link == LinkState.Saved && host.id !in autoReconnected) {
                    autoReconnected += host.id
                    satellite.connect(host.server, ConnectIntent.AUTO_RECONNECT)
                }
            }
            // Only the host the user drove (tapped or paired) hands off; a background reconnect
            // going live must not yank the user forward.
            val target = hosts.firstOrNull { it.id == pendingHostId && it.link.isLive() }
            if (target != null) {
                pendingHostId = null
                emit(Event.Connected(target.id))
            }
        }

        private fun onConnectionEvent(event: ConnectionEvent) {
            when (event) {
                is ConnectionEvent.PairingRequired -> emit(Event.ShowPairing(event.server))
                is ConnectionEvent.Error -> emit(Event.Error(event.error))
            }
        }

        private fun onMoonlightEvent(event: MoonlightConnectionEvent) {
            if (event is MoonlightConnectionEvent.Error) {
                emit(Event.MoonlightFailure(event.error))
            }
        }

        private fun buildHosts(
            discovered: List<DiscoveredServer>,
            summaries: List<ConnectionSummary>,
            conns: Map<String, SatelliteConnection>,
            stale: Set<String>,
            features: Map<String, HostFeatureSet> = emptyMap(),
        ): List<Host> {
            val discoveredById = discovered.associateBy { satelliteConnectionIdFor(it) }
            // The coordinator's summary carries the reactive LinkState; prefer it,
            // and fall back to a computed state for a freshly discovered host the
            // coordinator hasn't surfaced yet.
            val summaryById = summaries.filter { it.kind == ConnectionKind.SATELLITE }.associateBy { it.id }
            val ids = discoveredById.keys + summaryById.keys + conns.keys
            return ids.mapNotNull { id ->
                val server = conns[id]?.server?.value ?: discoveredById[id] ?: return@mapNotNull null
                val summary = summaryById[id]
                val refused = id in stale
                Host(
                    id = id,
                    name = server.name,
                    link =
                        summary?.live ?: satelliteLinkState(
                            state = conns[id]?.state?.value,
                            hasSharedKey = false,
                            refusedByHost = refused,
                            isDiscovered = id in discoveredById,
                        ),
                    server = server,
                    compat = features[id]?.compat ?: DishProtocolCompat.UNKNOWN,
                    holdsPairing = summary?.holdsPairing ?: refused,
                )
            }
        }

        // Only a record that says paired is trust; the same list also carries hosts the
        // user added or bound to so a binding cannot lose its host underneath it.
        private fun buildMoonlightRows(
            summaries: List<ConnectionSummary>,
            pairedIds: Set<String>,
            verifiedIds: Set<String>,
        ): List<MoonlightRow> =
            summaries
                .filter { it.kind == ConnectionKind.MOONLIGHT }
                .map { MoonlightRow(it.id, it.label, moonlightTrustFor(it, it.id in pairedIds, it.id in verifiedIds)) }

        private fun emit(event: Event) {
            viewModelScope.launch { _events.emit(event) }
        }

        private fun LinkState.isLive(): Boolean = this == LinkState.Connected || this == LinkState.Unstable
    }
