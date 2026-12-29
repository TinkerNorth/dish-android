// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.os.Build
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.source.system.isTelevision
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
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

        // replay=0 so activity-switch re-subscribers don't replay stale banners; buffer keeps emit non-suspending.
        private val _events =
            MutableSharedFlow<ConnectionEvent>(
                replay = 0,
                extraBufferCapacity = EVENT_BUFFER,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        val events: SharedFlow<ConnectionEvent> = _events.asSharedFlow()

        private val gate = SatelliteTransitionGate()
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
        private val mutations =
            SatelliteMutationCoordinator(
                scope,
                ioDispatcher,
                discoveryRepo,
                store,
                identity,
                gate,
                json,
                SatelliteManagerMutationHost(
                    onCredentialsRejected = ::dropRejectedSession,
                    onReopenForReconcile = ::reopenSessionForReconcile,
                    onApplyFailures = ::reportApplyFailures,
                ),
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
                host = SessionOpenerHostImpl(),
            )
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
            // The composer's wire projection moves only when a descriptor would (caps bits or
            // touchpad mode), so every emission is a reason to converge EVERY bound slot.
            scope.launch {
                capabilityProvider.get().wireProjection.collect {
                    _connections.value.values.forEach { conn ->
                        conn.refreshCapsIfChanged()
                    }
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
            val ticket = SessionTicket(gate.generationOf(id), connectionId, conn.handle)
            dropRejectedSession(conn, ticket)
        }

        fun remembered(): List<RememberedSatellite> = store.remembered()

        private fun connectionsSnapshot(): Map<String, SatelliteConnection> = _connections.value

        fun startDiscovery() = discoveryController.startDiscovery(::connectionsSnapshot, ::wakeDiscoveredTarget)

        fun stopDiscovery() = discoveryController.stopDiscovery()

        suspend fun sweepDiscoveryOnce() = discoveryController.sweepDiscoveryOnce(::connectionsSnapshot, ::wakeDiscoveredTarget)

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
            scope.launch { emitErrorIfUserInitiated(intent, ConnectionError.Ipv6Unsupported) }
            return true
        }

        fun connect(
            server: DiscoveredServer,
            intent: ConnectIntent = ConnectIntent.USER_INITIATED,
        ) {
            if (intent != ConnectIntent.USER_INITIATED && !isGranted(context)) return
            if (refusedAsIpv6(server, intent)) return
            val id = satelliteConnectionIdFor(server)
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
                            disconnectAt = { id -> synchronized(gate.lock) { disconnectAt(id) } },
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
        ) = failSession(conn, server, intent, error, retry = false, generation)

        override suspend fun onPairingRequired(server: DiscoveredServer) {
            _events.emit(ConnectionEvent.PairingRequired(server))
        }

        override suspend fun onApprovalError(error: ConnectionError) {
            emitErrorIfUserInitiated(ConnectIntent.USER_INITIATED, error)
        }

        private suspend fun reopenSessionForReconcile(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ) {
            sessionOpener.openSession(conn, server, ConnectIntent.RETRY_AFTER_DEATH, session.generation, replacing = session)
        }

        private suspend fun dropUntrustedKey(
            conn: SatelliteConnection,
            intent: ConnectIntent,
            generation: Int,
            emitUserError: Boolean = true,
        ) {
            if (dropRejectedSession(conn, generation) && emitUserError) emitErrorIfUserInitiated(intent, ConnectionError.RepairNeeded)
        }

        private fun onSessionDead(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ) {
            gate.ifSessionCurrent(conn, session) {
                scheduleRetry(conn, server, ConnectIntent.RETRY_AFTER_DEATH, disconnectAt(conn.id))
            }
        }

        private fun reportApplyFailures(
            serverName: String,
            failures: List<ControllerApplyDto>,
        ) {
            val error = ConnectionError.ApplyFailed(serverName, formatApplyFailureDetail(failures))
            scope.launch { _events.emit(ConnectionEvent.Error(error)) }
        }

        private fun handleServerClose(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            reason: Int,
            session: SessionTicket,
        ) {
            val id = conn.id
            gate.ifSessionCurrent(conn, session) {
                val closedAt = disconnectAt(id)
                when (reason) {
                    SatelliteConnection.CLOSE_REASON_UNPAIRED -> {
                        store.forgetSatelliteSharedKey(id)
                        gate.markStale(id)
                    }
                    SatelliteConnection.CLOSE_REASON_REPLACED -> gate.noteCloseReason(id, reason)
                    SatelliteConnection.CLOSE_REASON_KICKED -> {
                        gate.noteCloseReason(id, reason)
                        gate.markClosedByPerson(id)
                    }
                    else -> {
                        gate.noteCloseReason(id, reason)
                        scheduleRetry(conn, server, ConnectIntent.RETRY_AFTER_DEATH, closedAt)
                    }
                }
            }
        }

        private fun scheduleRetry(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            generation: Int,
        ) {
            if (intent == ConnectIntent.USER_INITIATED) return
            val id = conn.id
            val delayMs = gate.nextRetryDelayMs(id)
            gate.noteRetryScheduled(id, delayMs)
            val retry =
                scope.launch {
                    delay(delayMs)
                    if (_connections.value[id]?.state?.value == SatelliteSessionState.Idle &&
                        id !in gate.staleSatelliteIds.value
                    ) {
                        val target = store.remembered().firstOrNull { it.id == id }?.toDiscovered() ?: server
                        gate.ifCurrent(id, generation) { connect(target, ConnectIntent.RETRY_AFTER_DEATH) }
                    }
                }
            gate.trackPendingRetry(id, retry)
        }

        private fun dropRejectedSession(
            conn: SatelliteConnection,
            generation: Int,
        ): Boolean {
            if (!gate.markDisconnectedIfCurrent(conn, generation)) return false
            store.forgetSatelliteSharedKey(conn.id)
            gate.markStale(conn.id)
            return true
        }

        private fun dropRejectedSession(
            conn: SatelliteConnection,
            session: SessionTicket,
        ) {
            if (gate.ifSessionCurrent(conn, session) { conn.markDisconnected() } == null) return
            store.forgetSatelliteSharedKey(conn.id)
            gate.markStale(conn.id)
        }

        private suspend fun rekey(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ) {
            sessionOpener.openSession(
                conn,
                server,
                ConnectIntent.RETRY_AFTER_DEATH,
                session.generation,
                replacing = session,
                requiresLiveSession = true,
            )
        }

        private suspend fun failSession(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            error: ConnectionError,
            retry: Boolean,
            generation: Int,
            emitUserError: Boolean = true,
        ) {
            val ended =
                gate.ifCurrent(conn.id, generation) {
                    conn.markDisconnected()
                    gate.recordFailure(conn.id, error)
                    if (retry) scheduleRetry(conn, server, intent, generation)
                } != null
            if (ended && emitUserError) emitErrorIfUserInitiated(intent, error)
        }

        private fun emitErrorIfUserInitiated(
            intent: ConnectIntent,
            error: ConnectionError,
        ) {
            if (intent == ConnectIntent.USER_INITIATED) _events.tryEmit(ConnectionEvent.Error(error))
        }

        suspend fun askForTheScreenOnce(id: String) {
            val conn = _connections.value[id] ?: return
            val connectionId = conn.connectionId ?: return
            if (conn.screenGrant.asked || !protocol.asksForScreen(id, conn.protocolVersion)) return
            rekey(conn, conn.server.value, SessionTicket(gate.generationOf(id), connectionId, conn.handle))
        }

        fun disconnect(id: String) {
            synchronized(gate.lock) {
                gate.markClosedByPerson(id)
                disconnectAt(id)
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

        private fun disconnectAt(id: String): Int =
            synchronized(gate.lock) {
                val generation = gate.advanceDisconnectGeneration(id)
                gate.noteAwaitingApproval(id, false)
                hostFacts.features.clearRuntimeBackendState(id)
                val conn = _connections.value[id] ?: return generation
                val srv = conn.server.value
                val cid = conn.connectionId
                conn.markDisconnected()
                val proof = cid?.let { mutations.credentialsFor(id)?.proof }
                if (cid != null && proof != null) {
                    mutations.releaseSessionInOrder(srv, cid, proof)
                }
                generation
            }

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

        private inner class SessionOpenerHostImpl : SatelliteSessionOpenerHost {
            override suspend fun onDropUntrustedKey(
                conn: SatelliteConnection,
                intent: ConnectIntent,
                generation: Int,
                emitUserError: Boolean,
            ) = dropUntrustedKey(conn, intent, generation, emitUserError)

            override suspend fun onFailSession(
                conn: SatelliteConnection,
                server: DiscoveredServer,
                intent: ConnectIntent,
                error: ConnectionError,
                retry: Boolean,
                generation: Int,
                emitUserError: Boolean,
            ) = failSession(conn, server, intent, error, retry, generation, emitUserError)

            override fun onSessionDead(
                conn: SatelliteConnection,
                server: DiscoveredServer,
                session: SessionTicket,
            ) = this@SatelliteConnectionManager.onSessionDead(conn, server, session)

            override fun onServerClose(
                conn: SatelliteConnection,
                server: DiscoveredServer,
                reason: Int,
                session: SessionTicket,
            ) = handleServerClose(conn, server, reason, session)

            override suspend fun onRekey(
                conn: SatelliteConnection,
                server: DiscoveredServer,
                session: SessionTicket,
            ) = rekey(conn, server, session)

            override fun onApplyFailures(
                serverName: String,
                failures: List<ControllerApplyDto>,
            ) = reportApplyFailures(serverName, failures)
        }
    }

private fun formatApplyFailureDetail(failures: List<ControllerApplyDto>): String = failures.joinToString { "#${it.ctrlIdx}: ${it.result}" }

private class SatelliteSlotSyncHandler(
    private val id: String,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val connectionFor: (String) -> SatelliteConnection?,
    private val mutations: SatelliteMutationCoordinator,
) {
    fun onSlotChanged(slotId: String) {
        scope.launch(ioDispatcher) {
            val conn = connectionFor(id) ?: return@launch
            val ctrlIdx = conn.slots.value[slotId]?.controllerIndex ?: return@launch
            mutations.syncController(conn, ctrlIdx)
        }
    }

    fun onSlotRemoved(ctrlIdx: Int) {
        scope.launch(ioDispatcher) {
            val conn = connectionFor(id) ?: return@launch
            mutations.syncController(conn, ctrlIdx)
        }
    }
}

private class SatelliteManagerMutationHost(
    private val onCredentialsRejected: (SatelliteConnection, SessionTicket) -> Unit,
    private val onReopenForReconcile: suspend (SatelliteConnection, DiscoveredServer, SessionTicket) -> Unit,
    private val onApplyFailures: (String, List<ControllerApplyDto>) -> Unit,
) : SatelliteMutationHost {
    override fun onCredentialsRejected(
        conn: SatelliteConnection,
        session: SessionTicket,
    ) = onCredentialsRejected.invoke(conn, session)

    override suspend fun reopenForReconcile(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    ) = onReopenForReconcile.invoke(conn, server, session)

    override fun onApplyFailures(
        serverName: String,
        failures: List<ControllerApplyDto>,
    ) = onApplyFailures.invoke(serverName, failures)
}

internal fun resolveSatelliteClientIdentity(context: Context): Pair<String?, String?> =
    runCatching {
        val isTv = context.isTelevision()
        val isHandheld = !isTv && isKnownAndroidHandheldHardware(Build.MANUFACTURER, Build.MODEL, Build.DEVICE)
        val sw = context.resources?.configuration?.smallestScreenWidthDp ?: 0
        val formFactor =
            when {
                isTv -> "tv"
                isHandheld -> "handheld"
                sw >= 600 -> "tablet"
                sw > 0 -> "phone"
                else -> null
            }
        val platform =
            when {
                formFactor == null -> null
                isTv -> "androidtv"
                else -> "android"
            }
        formFactor to platform
    }.getOrDefault(null to null)
