// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.system.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

private const val EVENT_BUFFER = 8

@Singleton
class SatelliteConnectionManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val scope: CoroutineScope,
        private val discoveryRepo: DiscoveryGateway,
        val controllerRepo: ControllerRepository,
        private val store: ConnectionStore,
        private val json: Json,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        // Provider (not direct injection) breaks the Hilt cycle: composer -> hub -> this manager.
        private val capabilityProvider: Provider<CapabilityComposer>,
        private val hostFacts: SatelliteHostFacts,
    ) : SatellitePairingHost,
        SatellitePairingPort {
        private val _connections = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
        val connections: StateFlow<Map<String, SatelliteConnection>> = _connections.asStateFlow()

        private val _events =
            MutableSharedFlow<ConnectionEvent>(
                replay = 0,
                extraBufferCapacity = EVENT_BUFFER,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        val events: SharedFlow<ConnectionEvent> = _events.asSharedFlow()

        private val gate = SatelliteTransitionGate(initialStaleIds = store.refusedSatelliteIdsFlow.value)
        val staleSatelliteIds: StateFlow<Set<String>> get() = gate.staleSatelliteIds
        val closedByThePerson: StateFlow<Set<String>> get() = gate.closedByThePerson
        val linkDiagnostics: StateFlow<Map<String, SatelliteLinkDiagnostics>> get() = gate.diagnostics

        private val discoveryController =
            SatelliteDiscoveryController(
                scope = scope,
                discoverServers = discoveryRepo::discoverServers,
                store = store,
                gate = gate,
                rememberedMacs = hostFacts.rememberedMacs,
            )
        val discoveredServers: StateFlow<List<DiscoveredServer>> get() = discoveryController.discoveredServers
        val isScanning: StateFlow<Boolean> get() = discoveryController.isScanning
        val lastScanAtMs: StateFlow<Long?> get() = discoveryController.lastScanAtMs

        private val identity = SatelliteDeviceIdentity(context, hostFacts.deviceName)
        private val protocol = SatelliteProtocolNegotiator(discoveryRepo, json, hostFacts, identity)
        private val pairing = SatellitePairingCoordinator(discoveryRepo, store, protocol, gate, identity, json, scope, this)

        private val mutations: SatelliteMutationCoordinator =
            SatelliteMutationCoordinator(
                scope,
                ioDispatcher,
                discoveryRepo,
                store,
                identity,
                gate,
                json,
                SatelliteManagerMutationHost { lifecycle },
            )

        private val lifecycle: SatelliteSessionLifecycle =
            SatelliteSessionLifecycle(
                scope = scope,
                store = store,
                gate = gate,
                hostFacts = hostFacts,
                mutations = mutations,
                connections = _connections,
                events = _events,
                onRetryConnect = ::wakeDiscoveredTarget,
            )

        private val sessionOpener =
            SatelliteSessionOpener(
                deps =
                    SatelliteSessionOpenerDeps(
                        runtime =
                            SatelliteSessionRuntimeDeps(
                                scope = scope,
                                ioDispatcher = ioDispatcher,
                                discoveryRepo = discoveryRepo,
                                controllerRepo = controllerRepo,
                                json = json,
                            ),
                        state =
                            SatelliteSessionStateDeps(
                                store = store,
                                hostFacts = hostFacts,
                                gate = gate,
                                identity = identity,
                                protocol = protocol,
                                mutations = mutations,
                            ),
                    ),
                host = lifecycle,
            ).also { lifecycle.sessionOpener = it }

        private val manualConnector =
            SatelliteManualConnector(
                ioDispatcher = ioDispatcher,
                store = store,
                gate = gate,
                pairing = pairing,
                isLive = { id -> _connections.value[id]?.state?.value == SatelliteSessionState.Live },
                findOrCreate = ::findOrCreate,
                openSession = { conn, srv, gen ->
                    sessionOpener.openSession(conn, srv, ConnectIntent.USER_INITIATED, gen, emitUserError = false)
                },
            )

        init {
            val (formFactor, platform) = resolveSatelliteClientIdentity(context)
            discoveryRepo.setClientIdentity(formFactor, platform)
            scope.launch {
                capabilityProvider.get().wireProjection.collect {
                    _connections.value.values.forEach { conn -> conn.refreshCapsIfChanged() }
                }
            }
        }

        fun get(id: String): SatelliteConnection? = _connections.value[id]

        suspend fun connectionDiagnostics(
            id: String,
            timeoutMs: Int,
        ): DiagnosticsAnswer = mutations.connectionDiagnostics(get(id), timeoutMs)

        fun peerFor(id: String): SatellitePeer? = mutations.peerFor(get(id))

        internal fun onScreenCredentialsRejected(
            id: String,
            rejectedProof: String,
        ) {
            if (mutations.credentialsFor(id)?.proof != rejectedProof) return
            val conn = _connections.value[id] ?: return
            val connectionId = conn.connectionId ?: return
            lifecycle.dropRejectedSession(conn, SessionTicket(gate.generationOf(id), connectionId, conn.handle))
        }

        fun remembered(): List<RememberedSatellite> = store.remembered()

        fun startDiscovery() = discoveryController.startDiscovery(::connectionsSnapshot, ::wakeDiscoveredTarget)

        fun stopDiscovery() = discoveryController.stopDiscovery()

        suspend fun sweepDiscoveryOnce() = discoveryController.sweepDiscoveryOnce(::connectionsSnapshot, ::wakeDiscoveredTarget)

        fun connect(
            server: DiscoveredServer,
            intent: ConnectIntent = ConnectIntent.USER_INITIATED,
        ) {
            if (intent != ConnectIntent.USER_INITIATED && !isGranted(context)) return
            if (refusedAsIpv6(server, intent)) return
            val id = satelliteConnectionIdFor(server)
            val hasKey = !store.satelliteSharedKey(id).isNullOrEmpty()
            // A background auto-reconnect or retry never dials an unpaired/backup-restored host
            // with no shared key and must never mark it as refused/stale.
            if (intent != ConnectIntent.USER_INITIATED && !hasKey) return
            if (intent == ConnectIntent.USER_INITIATED) gate.noteUserAttempt(id)
            val conn = findOrCreate(id, server)
            val generation = gate.beginHandshakeIfIdle(conn, server, intent) ?: return
            scope.launch {
                if (store.satelliteSharedKey(id) != null) {
                    sessionOpener.openSession(conn, server, intent, generation)
                } else {
                    pairing.pairAndConnect(conn, server, intent, generation)
                }
            }
        }

        override fun pairWithPin(
            server: DiscoveredServer,
            pin: String,
        ) {
            if (refusedAsIpv6(server, ConnectIntent.USER_INITIATED)) return
            val id = satelliteConnectionIdFor(server)
            gate.noteUserAttempt(id)
            val conn = findOrCreate(id, server)
            if (conn.state.value == SatelliteSessionState.Live) return
            val generation = gate.beginHandshake(conn, server)
            scope.launch { pairing.pairWithPin(conn, server, pin, generation) }
        }

        override fun requestApproval(
            server: DiscoveredServer,
            clientPin: String,
        ) {
            if (refusedAsIpv6(server, ConnectIntent.USER_INITIATED)) return
            val id = satelliteConnectionIdFor(server)
            gate.noteUserAttempt(id)
            val conn = findOrCreate(id, server)
            gate.noteAwaitingApproval(id, true)
            gate.startApprovalPoll(scope, conn, server) { generation ->
                pairing.awaitApproval(conn, server, clientPin, generation)
            }
        }

        suspend fun connectManual(server: DiscoveredServer): ManualSatelliteConnectResult = manualConnector.connectManual(server)

        suspend fun updateRememberedAddress(
            connectionId: String,
            host: String,
            udpPort: Int,
            httpPort: Int,
            pairPort: Int,
            beforeReconnect: (oldId: String, newId: String) -> Unit = { _, _ -> },
        ): ManualSatelliteConnectResult =
            withContext(ioDispatcher) {
                updateRememberedSatelliteAddress(
                    deps =
                        SatelliteAddressUpdateDeps(
                            discoveryRepo = discoveryRepo,
                            store = store,
                            json = json,
                            gate = gate,
                            protocol = protocol,
                            hostFacts = hostFacts,
                            connections = _connections,
                            disconnectAt = { id -> synchronized(gate.lock) { lifecycle.disconnectAt(id) } },
                            connectUser = { target -> connect(target, ConnectIntent.USER_INITIATED) },
                        ),
                    connectionId = connectionId,
                    host = host,
                    udpPort = udpPort,
                    httpPort = httpPort,
                    pairPort = pairPort,
                    beforeReconnect = beforeReconnect,
                )
            }

        override suspend fun openPairedSession(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            generation: Int,
        ) {
            sessionOpener.openSession(conn, server, intent, generation)
        }

        override suspend fun failPairingSession(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            error: ConnectionError,
            generation: Int,
        ) = lifecycle.onFailSession(conn, server, intent, error, retry = false, generation, emitUserError = true)

        override suspend fun onPairingRequired(server: DiscoveredServer) {
            _events.emit(ConnectionEvent.PairingRequired(server))
        }

        override suspend fun onApprovalError(error: ConnectionError) {
            lifecycle.emitErrorIfUserInitiated(ConnectIntent.USER_INITIATED, error)
        }

        suspend fun askForTheScreenOnce(id: String) {
            val conn = _connections.value[id] ?: return
            val connectionId = conn.connectionId ?: return
            if (conn.screenGrant.asked || !protocol.asksForScreen(id, conn.protocolVersion)) return
            lifecycle.onRekey(conn, conn.server.value, SessionTicket(gate.generationOf(id), connectionId, conn.handle))
        }

        fun disconnect(id: String) {
            synchronized(gate.lock) {
                gate.markClosedByPerson(id)
                lifecycle.disconnectAt(id)
            }
        }

        override fun cancelPairing(id: String) {
            synchronized(gate.lock) {
                val conn = _connections.value[id]
                if (conn != null && conn.state.value == SatelliteSessionState.Live) return
                gate.advanceDisconnectGeneration(id)
                gate.noteAwaitingApproval(id, false)
                conn?.markDisconnected()
            }
        }

        override fun resolveServerForPairing(connectionId: String): DiscoveredServer? = resolveServerById(connectionId)

        fun forget(id: String) {
            val conn = _connections.value[id]
            val proof = mutations.credentialsFor(id)?.proof
            if (conn != null && proof != null) {
                mutations.unpairInBackground(conn.server.value, proof)
            }
            disconnect(id)
            gate.forget(id)
            store.forgetSatellite(id, reachedAt = conn?.server?.value?.ip)
            protocol.forget(id)
            _connections.update { it - id }
        }

        private fun connectionsSnapshot(): Map<String, SatelliteConnection> = _connections.value

        private fun wakeDiscoveredTarget(target: DiscoveredServer) = connect(target, ConnectIntent.RETRY_AFTER_DEATH)

        private fun newConnection(
            id: String,
            server: DiscoveredServer,
        ): SatelliteConnection {
            val syncHandler = SatelliteSlotSyncHandler(id, scope, ioDispatcher, ::get, mutations)
            return SatelliteConnection(
                id,
                server,
                scope,
                controllerRepo,
                hooks =
                    SatelliteConnection.Hooks(
                        wireCapsFor = { slotId -> capabilityProvider.get().wireCapsFor(slotId) },
                        touchpadModeFor = { slotId -> capabilityProvider.get().touchpadWireMode(slotId) },
                        onSlotChanged = syncHandler::onSlotChanged,
                        onSlotRemoved = syncHandler::onSlotRemoved,
                    ),
                motionBackendStatusStore = hostFacts.motionBackend,
                pointerRefusedStore = hostFacts.pointerRefused,
                hostFeaturesStore = hostFacts.features,
                screenSession = SatelliteScreenSession(id, controllerRepo, hostFacts.screen, store.screenGrants),
            )
        }

        private fun findOrCreate(
            id: String,
            server: DiscoveredServer,
        ): SatelliteConnection =
            _connections
                .updateAndGet { map ->
                    if (map.containsKey(id)) return@updateAndGet map
                    map + (id to newConnection(id, server))
                }.getValue(id)

        private fun refusedAsIpv6(
            server: DiscoveredServer,
            intent: ConnectIntent,
        ): Boolean {
            if (!isIpv6Literal(server.ip)) return false
            scope.launch { lifecycle.emitErrorIfUserInitiated(intent, ConnectionError.Ipv6Unsupported) }
            return true
        }
    }
