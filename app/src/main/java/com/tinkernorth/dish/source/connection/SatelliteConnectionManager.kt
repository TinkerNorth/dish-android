// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.os.Build
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.model.screenGrantOf
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.core.net.isPrivateHostLiteral
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.source.system.isTelevision
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

private const val EVENT_BUFFER = 8
private const val DISC_PORT = 9879
private const val DISC_TIMEOUT_MS = 4000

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
        // Provider (not direct injection) breaks the Hilt cycle: composer → hub → this manager.
        private val capabilityProvider: Provider<CapabilityComposer>,
        private val hostFacts: SatelliteHostFacts,
    ) : SatellitePairingHost,
        SatellitePairingPort {
        private val _connections = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
        val connections: StateFlow<Map<String, SatelliteConnection>> = _connections.asStateFlow()

        private val _discoveredServers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
        val discoveredServers: StateFlow<List<DiscoveredServer>> = _discoveredServers.asStateFlow()
        private val discoveryLock = Mutex()
        private var manualDiscoveryJob: Job? = null

        private val _isScanning = MutableStateFlow(false)
        val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

        private val _lastScanAtMs = MutableStateFlow<Long?>(null)
        val lastScanAtMs: StateFlow<Long?> = _lastScanAtMs.asStateFlow()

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
        private val manualConnector =
            SatelliteManualConnector(
                ioDispatcher = ioDispatcher,
                store = store,
                gate = gate,
                pairing = pairing,
                isLive = { id -> _connections.value[id]?.state?.value == SatelliteSessionState.Live },
                findOrCreate = ::findOrCreate,
                openSession = { conn, srv, gen -> openSession(conn, srv, ConnectIntent.USER_INITIATED, gen, emitUserError = false) },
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

        // GET /api/connections/{id}/diagnostics over the session's own proof, for a support report.
        suspend fun connectionDiagnostics(
            id: String,
            timeoutMs: Int,
        ): DiagnosticsAnswer = mutations.connectionDiagnostics(get(id), timeoutMs)

        // Where a live satellite answers and what proves this device to it; null without a session.
        fun peerFor(id: String): SatellitePeer? = mutations.peerFor(get(id))

        // Drops the live session and stored pairing key when a /api/screen* route returns a
        // terminal 401 (NOT_PAIRED / BAD_PROOF) for the current proof.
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

        fun startDiscovery() {
            if (!_isScanning.compareAndSet(expect = false, update = true)) return
            manualDiscoveryJob =
                scope.launch {
                    try {
                        sweepDiscoveryOnce()
                        _lastScanAtMs.value = System.currentTimeMillis()
                    } finally {
                        _isScanning.value = false
                    }
                }
        }

        fun stopDiscovery() {
            manualDiscoveryJob?.cancel()
            manualDiscoveryJob = null
        }

        suspend fun sweepDiscoveryOnce() {
            val wakeTargets =
                discoveryLock.withLock {
                    val servers = discoveryRepo.discoverServers(DISC_PORT, DISC_TIMEOUT_MS)
                    currentCoroutineContext().ensureActive()
                    servers.forEach { srv -> hostFacts.rememberedMacs?.learnMac(satelliteConnectionIdFor(srv), srv.macAddress) }
                    store.refreshFromDiscovery(servers)
                    val targets = collectDiscoveredRetryTargets(servers, _connections.value, store, gate)
                    val normalized =
                        servers.sortedWith(compareBy(DiscoveredServer::name, DiscoveredServer::ip, DiscoveredServer::udpPort))
                    if (satelliteHostsDiffer(_discoveredServers.value, normalized)) _discoveredServers.value = normalized
                    targets
                }
            wakeTargets.forEach { target -> connect(target, ConnectIntent.RETRY_AFTER_DEATH) }
        }

        private fun newConnection(
            id: String,
            server: DiscoveredServer,
        ): SatelliteConnection {
            fun onSlotChanged(slotId: String) {
                scope.launch(ioDispatcher) {
                    val conn = _connections.value[id] ?: return@launch
                    val ctrlIdx = conn.slots.value[slotId]?.controllerIndex ?: return@launch
                    mutations.syncController(conn, ctrlIdx)
                }
            }

            fun onSlotRemoved(ctrlIdx: Int) {
                scope.launch(ioDispatcher) {
                    val conn = _connections.value[id] ?: return@launch
                    mutations.syncController(conn, ctrlIdx)
                }
            }

            return SatelliteConnection(
                id,
                server,
                scope,
                controllerRepo,
                hooks =
                    SatelliteConnection.Hooks(
                        wireCapsFor = { slotId -> capabilityProvider.get().wireCapsFor(slotId) },
                        touchpadModeFor = { slotId -> capabilityProvider.get().touchpadWireMode(slotId) },
                        onSlotChanged = ::onSlotChanged,
                        onSlotRemoved = ::onSlotRemoved,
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

        // The satellite is IPv4 end to end (its receiver and discovery bind AF_INET, as does the
        // dish's UDP socket), so an IPv6 address is refused before any round trip or connection row,
        // and a user who asked is told to use its IPv4 address.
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
            // Only user-initiated connects (which prompt) may open LAN sockets before the Android 17 grant.
            if (intent != ConnectIntent.USER_INITIATED && !isGranted(context)) return
            if (refusedAsIpv6(server, intent)) return
            val id = satelliteConnectionIdFor(server)
            if (intent == ConnectIntent.USER_INITIATED) gate.noteUserAttempt(id)
            // Atomic find-or-create: prevents two concurrent first-time connects allocating duplicates.
            val conn = findOrCreate(id, server)
            val generation = gate.beginHandshakeIfIdle(conn, server, intent) ?: return
            scope.launch {
                if (store.satelliteSharedKey(id) != null) {
                    openSession(conn, server, intent, generation)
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

        /**
         * Path B: the dish shows [clientPin]; the operator accepts it on the
         * satellite. Submit, then poll /api/pair/status until accept (→ open
         * the session), decline, or timeout: the pairing key only arrives via
         * the poll. An already-paired device never lands here: connect()
         * routes a keyed satellite straight to the session PUT.
         */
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

        /**
         * Resolves, collision-checks, and probes [host] before updating a remembered satellite's
         * address/ports, tearing down the prior live session before key/pin migration, clearing
         * stale diagnostics, migrating legacy IDs/facts, and reconnecting cleanly.
         */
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
            openSession(conn, server, intent, generation)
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
            openSession(conn, server, ConnectIntent.RETRY_AFTER_DEATH, session.generation, replacing = session)
        }

        private fun restartForSessionPut(
            conn: SatelliteConnection,
            replacing: SessionTicket?,
            requiresLiveSession: Boolean,
        ): Boolean {
            if (replacing == null) return conn.state.value == SatelliteSessionState.Linking
            return gate.ifSessionCurrent(conn, replacing) { conn.restartForFreshPut(requiresLiveSession) } == true
        }

        /**
         * The declarative connect: ONE `PUT /api/connections` carries identity,
         * proof of the pairing key, and the FULL controller topology. The
         * response is the applied state; partial controller failures ride in it
         * and surface without aborting the session.
         */
        private suspend fun openSession(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            generation: Int,
            replacing: SessionTicket? = null,
            requiresLiveSession: Boolean = false,
            emitUserError: Boolean = true,
        ): ConnectionError? =
            withContext(ioDispatcher) {
                try {
                    val attempt = SessionAttempt(conn, server, intent, generation, emitUserError)
                    val id = satelliteConnectionIdFor(server)
                    var failure: ConnectionError? = null
                    val sent =
                        mutations.mutationLockFor(id).withLock {
                            if (gate.isSuperseded(id, generation) || !restartForSessionPut(conn, replacing, requiresLiveSession)) {
                                return@withContext null
                            }
                            val outcome = executeSessionPut(id, attempt)
                            failure = outcome.error
                            outcome.descriptors
                        }
                    if (sent != null) mutations.convergeSlotChangesSinceSnapshot(conn, sent)
                    failure
                } catch (ce: CancellationException) {
                    if (replacing == null && conn.state.value != SatelliteSessionState.Live) {
                        gate.markDisconnectedIfCurrent(conn, generation)
                    }
                    throw ce
                }
            }

        private suspend fun executeSessionPut(
            id: String,
            attempt: SessionAttempt,
        ): SessionPutOutcome {
            if (!isPrivateHostLiteral(attempt.server.ip)) {
                return failAttempt(attempt, ConnectionError.ServerUnreachable, retry = false)
            }
            val creds = mutations.credentialsFor(id)
            if (creds == null) {
                dropUntrustedKey(attempt.conn, attempt.intent, attempt.generation, attempt.emitUserError)
                return SessionPutOutcome(error = ConnectionError.RepairNeeded)
            }
            val descriptors = attempt.conn.desiredDescriptors()
            val put = protocol.putSession(id, attempt.conn, attempt.server, creds.proof, descriptors)
            val superseded = gate.isSuperseded(id, attempt.generation)
            val parsed = if (put != null && !superseded) protocol.parseSessionPutReply(put) else null
            return when {
                superseded -> {
                    releaseStaleSatelliteGrant(discoveryRepo, json, identity.deviceId, attempt.server, put?.reply, creds.proof)
                    SessionPutOutcome()
                }
                put == null -> failAttempt(attempt, ConnectionError.SatelliteUpdateRequired, retry = false)
                parsed is SatelliteProtocolNegotiator.PutReply.Failed -> failAttempt(attempt, parsed.error, parsed.retry)
                else -> {
                    val resp = (parsed as SatelliteProtocolNegotiator.PutReply.Ready).response
                    if (resp.unauthorized) {
                        dropUntrustedKey(attempt.conn, attempt.intent, attempt.generation, attempt.emitUserError)
                        SessionPutOutcome(error = ConnectionError.RepairNeeded)
                    } else {
                        val adoptErr = adoptSessionResponse(id, attempt, creds, descriptors, put, resp)
                        if (adoptErr != null) SessionPutOutcome(error = adoptErr) else SessionPutOutcome(descriptors = descriptors)
                    }
                }
            }
        }

        private suspend fun failAttempt(
            attempt: SessionAttempt,
            error: ConnectionError,
            retry: Boolean,
        ): SessionPutOutcome {
            failSession(attempt.conn, attempt.server, attempt.intent, error, retry, attempt.generation, attempt.emitUserError)
            return SessionPutOutcome(error = error)
        }

        private suspend fun adoptSessionResponse(
            id: String,
            attempt: SessionAttempt,
            creds: SatelliteCredentials,
            descriptors: List<ControllerDescriptor>,
            put: NegotiatedPut,
            resp: SessionResponse,
        ): ConnectionError? {
            val connId = resp.connectionId
            val tokenHex = resp.token
            val saltHex = resp.sessionSalt
            if (connId == null || tokenHex == null || saltHex == null) {
                return failAttempt(attempt, sessionRefusal(resp.error), retry = true).error
            }
            val negotiated = resp.protocolVersion.takeIf { it > 0 } ?: put.speak
            val handle = controllerRepo.openWire(attempt.server, creds.pairingKey, tokenHex, saltHex, negotiated)
            if (handle == null) {
                mutations.releaseSession(attempt.server, connId, creds.proof)
                return failAttempt(attempt, ConnectionError.WireFailed, retry = false).error
            }
            protocol.noteNegotiated(id, negotiated)
            store.rememberSatellite(attempt.server)
            gate.clearStale(id)
            gate.resetRetryAttempts(id)
            gate.noteLive(id)
            noteMouseControlGrant(hostFacts, id, resp)
            val grant = sessionGrantOf(handle, connId, descriptors, put, resp)
            val facts = SatelliteConnection.SessionFacts(resp.maxControllers, negotiated)
            val callbacks = sessionCallbacks(attempt.conn, attempt.server, SessionTicket(attempt.generation, connId, handle))
            if (!gate.adoptGrant(attempt.conn, attempt.generation, grant, facts, callbacks)) {
                controllerRepo.closeSocket(handle)
                mutations.releaseSession(attempt.server, connId, creds.proof)
                return ConnectionError.ServerUnreachable
            }
            return null
        }

        private fun sessionCallbacks(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ): SatelliteConnection.SessionCallbacks {
            val handler =
                SatelliteSessionCallbacksBridge(
                    scope = scope,
                    ioDispatcher = ioDispatcher,
                    mutations = mutations,
                    target = SatelliteSessionTarget(conn, server, session),
                    actions =
                        SatelliteSessionCallbackActions(
                            onDead = ::onSessionDead,
                            onServerClose = ::handleServerClose,
                            onRekey = ::rekey,
                            onApplyFail = ::reportApplyFailures,
                        ),
                )
            return SatelliteConnection.SessionCallbacks(
                onDead = handler::onDead,
                onClosedByServer = handler::onClosedByServer,
                onReconcileNeeded = handler::onReconcileNeeded,
                onRekeyNeeded = handler::onRekeyNeeded,
                onApplyFailures = handler::onApplyFailures,
            )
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
            openSession(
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

        // A session opened before its PC's capabilities were read could not ask for the screen. Once
        // they are read it is put again, once: a session that asked, whatever it was told, is settled.
        suspend fun askForTheScreenOnce(id: String) {
            val conn = _connections.value[id] ?: return
            val connectionId = conn.connectionId ?: return
            if (conn.screenGrant.asked || !protocol.asksForScreen(id, conn.protocolVersion)) return
            rekey(conn, conn.server.value, SessionTicket(gate.generationOf(id), connectionId, conn.handle))
        }

        // The user's disconnect: it also holds the satellite down against the app's own reconnects.
        fun disconnect(id: String) {
            synchronized(gate.lock) {
                gate.markClosedByPerson(id)
                disconnectAt(id)
            }
        }

        // Stops an in-flight pairing / reverse-pairing approval poll when the pairing UI is
        // dismissed before completion, without setting closed-by-person or dropping a live link.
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
    }

private fun formatApplyFailureDetail(failures: List<ControllerApplyDto>): String = failures.joinToString { "#${it.ctrlIdx}: ${it.result}" }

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

private class SatelliteSessionTarget(
    val conn: SatelliteConnection,
    val server: DiscoveredServer,
    val session: SessionTicket,
)

private class SatelliteSessionCallbackActions(
    val onDead: (SatelliteConnection, DiscoveredServer, SessionTicket) -> Unit,
    val onServerClose: (SatelliteConnection, DiscoveredServer, Int, SessionTicket) -> Unit,
    val onRekey: suspend (SatelliteConnection, DiscoveredServer, SessionTicket) -> Unit,
    val onApplyFail: (String, List<ControllerApplyDto>) -> Unit,
)

private class SatelliteSessionCallbacksBridge(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val mutations: SatelliteMutationCoordinator,
    private val target: SatelliteSessionTarget,
    private val actions: SatelliteSessionCallbackActions,
) {
    fun onDead() = actions.onDead(target.conn, target.server, target.session)

    fun onClosedByServer(reason: Int) = actions.onServerClose(target.conn, target.server, reason, target.session)

    fun onReconcileNeeded() {
        scope.launch(ioDispatcher) { mutations.reconcile(target.conn, target.server, target.session) }
    }

    fun onRekeyNeeded() {
        scope.launch(ioDispatcher) { actions.onRekey(target.conn, target.server, target.session) }
    }

    fun onApplyFailures(failures: List<ControllerApplyDto>) = actions.onApplyFail(target.server.name, failures)
}

private fun sessionGrantOf(
    handle: Int,
    connectionId: String,
    descriptors: List<ControllerDescriptor>,
    put: NegotiatedPut,
    resp: SessionResponse,
) = SatelliteConnection.SessionGrant(
    handle = handle,
    connectionId = connectionId,
    epoch = resp.epoch,
    applied = resp.controllers,
    descriptors = descriptors,
    mouseControlGranted = resp.hostFeatures.mouseControl.granted,
    screen = screenGrantOf(put.askedForScreen, resp.hostFeatures.screen),
)

private fun noteMouseControlGrant(
    hostFacts: SatelliteHostFacts,
    id: String,
    resp: SessionResponse,
) {
    val denyReason = if (resp.hostFeatures.mouseControl.granted) null else resp.hostFeatures.mouseControl.reason
    if (denyReason == null) return
    hostFacts.features.noteHostRuntime(id, mouseControlDenyReason = denyReason)
}

private data class SatelliteHostProjection(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val httpPort: Int,
    val pairPort: Int,
)

private fun satelliteHostProjection(server: DiscoveredServer): SatelliteHostProjection =
    SatelliteHostProjection(
        id = satelliteConnectionIdFor(server),
        name = server.name,
        address = server.ip,
        port = server.udpPort,
        httpPort = server.httpPort,
        pairPort = server.pairPort,
    )

private class SessionAttempt(
    val conn: SatelliteConnection,
    val server: DiscoveredServer,
    val intent: ConnectIntent,
    val generation: Int,
    val emitUserError: Boolean,
)

private class SessionPutOutcome(
    val descriptors: List<ControllerDescriptor>? = null,
    val error: ConnectionError? = null,
)

private fun collectDiscoveredRetryTargets(
    servers: List<DiscoveredServer>,
    connections: Map<String, SatelliteConnection>,
    store: ConnectionStore,
    gate: SatelliteTransitionGate,
): List<DiscoveredServer> {
    val wakeTargets = mutableListOf<DiscoveredServer>()
    servers.forEach { server ->
        val id = satelliteConnectionIdFor(server)
        val conn = connections[id]
        val idle = conn == null || conn.state.value == SatelliteSessionState.Idle
        if (conn != null && idle && satelliteHostProjection(conn.server.value) != satelliteHostProjection(server)) {
            conn.updateServer(server)
        }
        if (store.satelliteSharedKey(id) != null && idle && gate.wakePendingRetry(id)) {
            wakeTargets += store.remembered().firstOrNull { it.id == id }?.toDiscovered() ?: server
        }
    }
    return wakeTargets
}

private fun satelliteHostsDiffer(
    current: List<DiscoveredServer>,
    incoming: List<DiscoveredServer>,
): Boolean = current.map(::satelliteHostProjection).sortedBy { it.id } != incoming.map(::satelliteHostProjection).sortedBy { it.id }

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
