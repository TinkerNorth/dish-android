// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.ControllerPutResponse
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.PairResponse
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.PAIRING_KEY_BYTES
import com.tinkernorth.dish.core.net.PAIRING_KEY_HEX_LEN
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.hmacProof
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.core.net.isPrivateHostLiteral
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.system.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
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
        // Provider (not direct injection) breaks the Hilt cycle: composer → hub → this manager.
        private val capabilityProvider: Provider<CapabilityComposer>,
        private val hostFacts: SatelliteHostFacts,
    ) {
        private val _connections = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
        val connections: StateFlow<Map<String, SatelliteConnection>> = _connections.asStateFlow()

        private val _discoveredServers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
        val discoveredServers: StateFlow<List<DiscoveredServer>> = _discoveredServers.asStateFlow()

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

        private val identity = SatelliteDeviceIdentity(context)
        private val protocol = SatelliteProtocolNegotiator(discoveryRepo, json, hostFacts, identity)

        // Session PUT preserves the server connection id, so it shares the controller mutation queue.
        private val mutationLocks = ConcurrentHashMap<String, Mutex>()

        // Single-flight reconcile guard per id: heartbeat ticks fire every
        // second, the reconcile round-trip can take longer.
        private val reconcileInFlight = ConcurrentHashMap<String, Boolean>()

        init {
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
        ): DiagnosticsAnswer {
            val conn = get(id) ?: return DiagnosticsAnswer.NotLive
            val connectionId = conn.connectionId ?: return DiagnosticsAnswer.NotLive
            val creds = credentialsFor(id) ?: return DiagnosticsAnswer.NoKey
            val server = conn.server.value
            val reply =
                discoveryRepo.connectionDiagnostics(
                    server.ip,
                    server.httpPort,
                    connectionId,
                    identity.deviceId,
                    creds.proof,
                    timeoutMs,
                )
            return DiagnosticsAnswer.Asked(reply)
        }

        fun remembered(): List<RememberedSatellite> = store.remembered()

        fun startDiscovery() {
            if (!_isScanning.compareAndSet(expect = false, update = true)) return
            scope.launch {
                val servers = discoveryRepo.discoverServers(DISC_PORT, DISC_TIMEOUT_MS)
                store.refreshFromDiscovery(servers)
                servers.forEach { server ->
                    val conn = _connections.value[satelliteConnectionIdFor(server)]
                    if (conn != null && conn.state.value == SatelliteSessionState.Idle) {
                        conn.updateServer(server)
                    }
                }
                _discoveredServers.value = servers
                _lastScanAtMs.value = System.currentTimeMillis()
                _isScanning.value = false
            }
        }

        private fun newConnection(
            id: String,
            server: DiscoveredServer,
        ): SatelliteConnection {
            fun onSlotChanged(slotId: String) {
                scope.launch(ioDispatcher) {
                    val conn = _connections.value[id] ?: return@launch
                    val ctrlIdx = conn.slots.value[slotId]?.controllerIndex ?: return@launch
                    syncController(id, ctrlIdx)
                }
            }

            fun onSlotRemoved(ctrlIdx: Int) {
                scope.launch(ioDispatcher) { syncController(id, ctrlIdx) }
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
                    pairAndConnect(conn, server, intent, generation)
                }
            }
        }

        private suspend fun pairAndConnect(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            generation: Int,
        ) {
            val id = satelliteConnectionIdFor(server)
            val reply = protocol.pair(id, server, pin = "")
            if (reply == null || reply.unreachable) {
                return failSession(conn, server, intent, unreachableMessage(reply), retry = false, generation)
            }
            if (reply.status == SatelliteProtocolNegotiator.HTTP_CONFLICT) {
                return failSession(conn, server, intent, protocol.protocolRejectMessage(reply.body), retry = false, generation)
            }
            val pair = runCatching { json.decodeFromString(PairResponse.serializer(), reply.body) }.getOrNull()
            if (pair == null) {
                return failSession(conn, server, intent, ConnectionError.ServerUnreachable, retry = false, generation)
            }
            if (!pair.ok || pair.sharedKey == null) {
                // Reachable but no key and no PIN sent: first-time pair / server forgot us.
                if (gate.markDisconnectedIfCurrent(conn, generation)) {
                    when (intent) {
                        ConnectIntent.USER_INITIATED -> _events.emit(ConnectionEvent.PairingRequired(server))
                        ConnectIntent.AUTO_RECONNECT,
                        ConnectIntent.RETRY_AFTER_DEATH,
                        -> gate.markStale(id)
                    }
                }
                return
            }
            if (gate.isSuperseded(id, generation)) return
            gate.clearStale(id)
            store.setSatelliteSharedKey(id, pair.sharedKey)
            openSession(conn, server, intent, generation)
        }

        fun pairWithPin(
            server: DiscoveredServer,
            pin: String,
        ) {
            if (refusedAsIpv6(server, ConnectIntent.USER_INITIATED)) return
            val id = satelliteConnectionIdFor(server)
            gate.noteUserAttempt(id)
            val conn = findOrCreate(id, server)
            if (conn.state.value == SatelliteSessionState.Live) return
            val generation = gate.beginHandshake(conn, server)
            scope.launch {
                val reply = protocol.pair(id, server, pin)
                if (reply == null || reply.unreachable) {
                    return@launch failUserHandshake(conn, server, unreachableMessage(reply), generation)
                }
                if (reply.status == SatelliteProtocolNegotiator.HTTP_CONFLICT) {
                    return@launch failUserHandshake(conn, server, protocol.protocolRejectMessage(reply.body), generation)
                }
                val pair = runCatching { json.decodeFromString(PairResponse.serializer(), reply.body) }.getOrNull()
                if (pair == null) {
                    return@launch failUserHandshake(conn, server, ConnectionError.ServerUnreachable, generation)
                }
                if (!pair.ok || pair.sharedKey == null) {
                    return@launch failUserHandshake(conn, server, pairingRefusal(pair.error), generation)
                }
                if (gate.isSuperseded(id, generation)) return@launch
                gate.clearStale(id)
                store.setSatelliteSharedKey(id, pair.sharedKey)
                openSession(conn, server, ConnectIntent.USER_INITIATED, generation)
            }
        }

        /**
         * Path B: the dish shows [clientPin]; the operator accepts it on the
         * satellite. Submit, then poll /api/pair/status until accept (→ open
         * the session), decline, or timeout: the pairing key only arrives via
         * the poll. An already-paired device never lands here: connect()
         * routes a keyed satellite straight to the session PUT.
         */
        fun requestApproval(
            server: DiscoveredServer,
            clientPin: String,
        ) {
            if (refusedAsIpv6(server, ConnectIntent.USER_INITIATED)) return
            val id = satelliteConnectionIdFor(server)
            gate.noteUserAttempt(id)
            val conn = findOrCreate(id, server)
            gate.startApprovalPoll(scope, conn, server) { generation ->
                awaitApproval(conn, server, clientPin, generation)
            }
        }

        private suspend fun awaitApproval(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            clientPin: String,
            generation: Int,
        ) {
            val id = conn.id
            val reply = protocol.pair(id, server, pin = "", clientPin = clientPin)
            val pairFailure =
                when {
                    reply == null || reply.unreachable -> unreachableMessage(reply)
                    reply.status == SatelliteProtocolNegotiator.HTTP_CONFLICT -> protocol.protocolRejectMessage(reply.body)
                    else -> null
                }
            if (pairFailure != null) return failApprovalRequest(conn, pairFailure, generation)
            if (gate.isSuperseded(id, generation)) return
            var waited = 0L
            while (waited < APPROVAL_TIMEOUT_MS && conn.state.value != SatelliteSessionState.Live) {
                delay(APPROVAL_POLL_INTERVAL_MS)
                waited += APPROVAL_POLL_INTERVAL_MS
                val statusRaw =
                    replyOrNull { discoveryRepo.pairStatus(server.ip, server.httpPort, identity.deviceId) }
                        ?.takeIf { !it.unreachable }
                        ?.body
                val st = if (statusRaw.isNullOrBlank()) Status.Pending else classifyStatus(statusRaw)
                if (conn.state.value == SatelliteSessionState.Live) return
                if (st is Status.Approved) {
                    gate.clearStale(id)
                    store.setSatelliteSharedKey(id, st.sharedKeyHex)
                    scope.launch { openSession(conn, server, ConnectIntent.USER_INITIATED, generation) }
                    return
                }
                if (st is Status.Declined) {
                    return failApprovalRequest(conn, ConnectionError.ApprovalDeclined, generation)
                }
            }
            if (conn.state.value != SatelliteSessionState.Live) {
                failApprovalRequest(conn, ConnectionError.ApprovalTimedOut, generation)
            }
        }

        private suspend fun failApprovalRequest(
            conn: SatelliteConnection,
            error: ConnectionError,
            generation: Int,
        ) {
            if (gate.finishCurrentApprovalPoll(conn, currentCoroutineContext().job, generation)) {
                emitErrorIfUserInitiated(ConnectIntent.USER_INITIATED, error)
            }
        }

        private fun credentialsFor(id: String): SatelliteCredentials? {
            val keyHex = store.satelliteSharedKey(id) ?: return null
            val key = if (keyHex.length == PAIRING_KEY_HEX_LEN) runCatching { hexToBytes(keyHex) }.getOrNull() else null
            if (key == null || key.size != PAIRING_KEY_BYTES) return null
            return SatelliteCredentials(key, hmacProof(key, identity.deviceId))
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
        ) = withContext(ioDispatcher) {
            val id = satelliteConnectionIdFor(server)
            val sent =
                mutationLocks.computeIfAbsent(id) { Mutex() }.withLock {
                    if (gate.isSuperseded(id, generation)) return@withContext
                    if (!restartForSessionPut(conn, replacing, requiresLiveSession)) return@withContext
                    if (!isPrivateHostLiteral(server.ip)) {
                        return@withContext failSession(
                            conn,
                            server,
                            intent,
                            ConnectionError.ServerUnreachable,
                            retry = false,
                            generation,
                        )
                    }
                    val creds = credentialsFor(id) ?: return@withContext dropUntrustedKey(conn, intent, generation)
                    val descriptors = conn.desiredDescriptors()
                    val put = protocol.putSession(id, conn, server, creds.proof, descriptors)
                    if (gate.isSuperseded(id, generation)) {
                        return@withContext releaseStaleSatelliteGrant(
                            discoveryRepo,
                            json,
                            identity.deviceId,
                            server,
                            put?.reply,
                            creds.proof,
                        )
                    }
                    if (put == null) {
                        return@withContext failSession(
                            conn,
                            server,
                            intent,
                            ConnectionError.SatelliteUpdateRequired,
                            retry = false,
                            generation,
                        )
                    }
                    val reply = put.reply
                    if (reply?.status == SatelliteProtocolNegotiator.HTTP_CONFLICT) {
                        return@withContext failSession(
                            conn,
                            server,
                            intent,
                            protocol.protocolRejectMessage(reply.body),
                            retry = false,
                            generation,
                        )
                    }
                    if (reply?.pinMismatch == true) {
                        return@withContext failSession(conn, server, intent, ConnectionError.IdentityChanged, retry = false, generation)
                    }
                    if (reply == null || reply.unreachable) {
                        return@withContext failSession(conn, server, intent, ConnectionError.ServerUnreachable, retry = true, generation)
                    }
                    val resp = runCatching { json.decodeFromString(SessionResponse.serializer(), reply.body) }.getOrNull()
                    if (resp == null) {
                        return@withContext failSession(conn, server, intent, ConnectionError.ServerUnreachable, retry = true, generation)
                    }
                    if (resp.unauthorized) return@withContext dropUntrustedKey(conn, intent, generation)
                    val adopted = adoptSessionResponse(id, conn, server, intent, generation, creds, descriptors, put.speak, resp)
                    if (!adopted) return@withContext
                    descriptors
                }
            convergeSlotChangesSinceSnapshot(id, conn, sent)
        }

        private suspend fun adoptSessionResponse(
            id: String,
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            generation: Int,
            creds: SatelliteCredentials,
            descriptors: List<ControllerDescriptor>,
            speak: Int,
            resp: SessionResponse,
        ): Boolean {
            val connId = resp.connectionId
            val tokenHex = resp.token
            val saltHex = resp.sessionSalt
            if (connId == null || tokenHex == null || saltHex == null) {
                failSession(conn, server, intent, sessionRefusal(resp.error), retry = true, generation)
                return false
            }
            val negotiated = resp.protocolVersion.takeIf { it > 0 } ?: speak
            val handle = controllerRepo.openWire(server, creds.pairingKey, tokenHex, saltHex, negotiated)
            if (handle == null) {
                releaseSession(server, connId, creds.proof)
                failSession(conn, server, intent, ConnectionError.WireFailed, retry = false, generation)
                return false
            }
            protocol.noteNegotiated(id, negotiated)
            store.rememberSatellite(server)
            gate.clearStale(id)
            gate.resetRetryAttempts(id)
            val grant =
                SatelliteConnection.SessionGrant(
                    handle = handle,
                    connectionId = connId,
                    epoch = resp.epoch,
                    applied = resp.controllers,
                    descriptors = descriptors,
                    mouseControlGranted = resp.hostFeatures.mouseControl.granted,
                )
            val facts = SatelliteConnection.SessionFacts(resp.maxControllers, negotiated)
            val callbacks = sessionCallbacks(conn, server, SessionTicket(generation, connId, handle))
            if (!gate.adoptGrant(conn, generation, grant, facts, callbacks)) {
                controllerRepo.closeSocket(handle)
                releaseSession(server, connId, creds.proof)
                return false
            }
            return true
        }

        private fun sessionCallbacks(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ): SatelliteConnection.SessionCallbacks {
            val handler = SessionCallbackHandler(conn, server, session)
            return SatelliteConnection.SessionCallbacks(
                onDead = handler::onDead,
                onClosedByServer = handler::onClosedByServer,
                onReconcileNeeded = handler::onReconcileNeeded,
                onRekeyNeeded = handler::onRekeyNeeded,
                onApplyFailures = handler::onApplyFailures,
            )
        }

        private inner class SessionCallbackHandler(
            private val conn: SatelliteConnection,
            private val server: DiscoveredServer,
            private val session: SessionTicket,
        ) {
            fun onDead() = onSessionDead(conn, server, session)

            fun onClosedByServer(reason: Int) = handleServerClose(conn, server, reason, session)

            fun onReconcileNeeded() {
                scope.launch(ioDispatcher) { reconcile(conn, server, session) }
            }

            fun onRekeyNeeded() {
                scope.launch(ioDispatcher) { rekey(conn, server, session) }
            }

            fun onApplyFailures(failures: List<ControllerApplyDto>) = reportApplyFailures(server.name, failures)
        }

        private suspend fun dropUntrustedKey(
            conn: SatelliteConnection,
            intent: ConnectIntent,
            generation: Int,
        ) {
            if (dropRejectedSession(conn, generation)) emitErrorIfUserInitiated(intent, ConnectionError.RepairNeeded)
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
            val detail = failures.joinToString { "#${it.ctrlIdx}: ${it.result}" }
            scope.launch {
                _events.emit(ConnectionEvent.Error(ConnectionError.ApplyFailed(serverName, detail)))
            }
        }

        private suspend fun convergeSlotChangesSinceSnapshot(
            id: String,
            conn: SatelliteConnection,
            sent: List<ControllerDescriptor>,
        ) {
            if (conn.state.value != SatelliteSessionState.Live) return
            val converge = lateSlotConverge(sent, conn.desiredDescriptors())
            converge.deletes.forEach { ctrlIdx -> syncController(id, ctrlIdx) }
            converge.resyncs.forEach { ctrlIdx -> syncController(id, ctrlIdx) }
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
                    SatelliteConnection.CLOSE_REASON_REPLACED -> Unit
                    else -> scheduleRetry(conn, server, ConnectIntent.RETRY_AFTER_DEATH, closedAt)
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

        private suspend fun reconcile(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            session: SessionTicket,
        ) {
            val id = conn.id
            if (reconcileInFlight.putIfAbsent(id, true) != null) return
            try {
                val live = liveSessionFor(conn, session) ?: return
                val view = live.fetchView() ?: return
                when {
                    rejectsOurCredentials(view.code) -> dropRejectedSession(conn, session)
                    view.connectionId == live.connectionId && conn.matchesAppliedView(view) ->
                        gate.ifSessionCurrent(conn, session) { conn.adoptEpoch(view.epoch) }
                    else -> openSession(conn, server, ConnectIntent.RETRY_AFTER_DEATH, session.generation, replacing = session)
                }
            } finally {
                reconcileInFlight.remove(id)
            }
        }

        private fun liveSessionFor(
            conn: SatelliteConnection,
            session: SessionTicket,
        ): SatelliteLiveSession? {
            if (gate.ifSessionCurrent(conn, session) { true } != true) return null
            val creds = credentialsFor(conn.id) ?: return null
            return SatelliteLiveSession(
                conn = conn,
                session = session,
                server = conn.server.value,
                proof = creds.proof,
                discoveryRepo = discoveryRepo,
                json = json,
                deviceId = identity.deviceId,
                reportApplyFailures = ::reportApplyFailures,
            )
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

        private suspend fun syncController(
            id: String,
            ctrlIdx: Int,
        ) {
            val conn = _connections.value[id] ?: return
            if (conn.state.value != SatelliteSessionState.Live) return
            val connectionId = conn.connectionId ?: return
            val ticket = SessionTicket(gate.generationOf(conn.id), connectionId, conn.handle)
            val live = liveSessionFor(conn, ticket) ?: return
            val folded =
                mutationLocks.computeIfAbsent(conn.id) { Mutex() }.withLock {
                    convergeController(live, ctrlIdx)
                }
            if (folded && conn.wantsMouseControl() != conn.mouseControlGranted) {
                reconcile(conn, live.server, live.session)
            }
        }

        private suspend fun convergeController(
            live: SatelliteLiveSession,
            ctrlIdx: Int,
        ): Boolean {
            val conn = live.conn
            while (gate.ifSessionCurrent(conn, live.session) { true } == true) {
                val descriptor = conn.slotIdForIndex(ctrlIdx)?.let(conn::descriptorFor)
                val response =
                    if (descriptor == null) {
                        live.deleteController(ctrlIdx)
                    } else {
                        live.putController(descriptor)
                    }
                val folded = response != null && foldControllerMutation(live, descriptor, response)
                val current = conn.slotIdForIndex(ctrlIdx)?.let(conn::descriptorFor)
                if (current == descriptor) return folded
            }
            return false
        }

        private fun foldControllerMutation(
            live: SatelliteLiveSession,
            descriptor: ControllerDescriptor?,
            response: ControllerPutResponse,
        ): Boolean {
            if (rejectsOurCredentials(response.code)) {
                dropRejectedSession(live.conn, live.session)
                return false
            }
            if (response.error != null) return false
            if (descriptor != null && response.controller == null) return false
            return gate.ifSessionCurrent(live.conn, live.session) { live.applyMutation(descriptor, response) } != null
        }

        private suspend fun failSession(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            intent: ConnectIntent,
            error: ConnectionError,
            retry: Boolean,
            generation: Int,
        ) {
            val ended =
                gate.ifCurrent(conn.id, generation) {
                    conn.markDisconnected()
                    if (retry) scheduleRetry(conn, server, intent, generation)
                } != null
            if (ended) emitErrorIfUserInitiated(intent, error)
        }

        private suspend fun failUserHandshake(
            conn: SatelliteConnection,
            server: DiscoveredServer,
            error: ConnectionError,
            generation: Int,
        ) = failSession(conn, server, ConnectIntent.USER_INITIATED, error, retry = false, generation)

        private suspend fun emitErrorIfUserInitiated(
            intent: ConnectIntent,
            error: ConnectionError,
        ) {
            if (intent == ConnectIntent.USER_INITIATED) {
                _events.emit(ConnectionEvent.Error(error))
            }
        }

        // The user's disconnect: it also holds the satellite down against the app's own reconnects.
        fun disconnect(id: String) {
            synchronized(gate.lock) {
                gate.markClosedByPerson(id)
                disconnectAt(id)
            }
        }

        private fun disconnectAt(id: String): Int =
            synchronized(gate.lock) {
                val generation = gate.advanceDisconnectGeneration(id)
                val conn = _connections.value[id] ?: return generation
                val srv = conn.server.value
                val cid = conn.connectionId
                conn.markDisconnected()
                val proof = cid?.let { credentialsFor(id)?.proof }
                if (cid != null && proof != null) {
                    releaseSessionInOrder(srv, cid, proof)
                }
                generation
            }

        private fun releaseSessionInOrder(
            server: DiscoveredServer,
            connectionId: String,
            proof: String,
        ) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val id = satelliteConnectionIdFor(server)
                mutationLocks.computeIfAbsent(id) { Mutex() }.withLock {
                    withContext(ioDispatcher) { releaseSession(server, connectionId, proof) }
                }
            }
        }

        private suspend fun releaseSession(
            server: DiscoveredServer,
            connectionId: String,
            proof: String,
        ) {
            replyOrNull { discoveryRepo.disconnect(server.ip, server.httpPort, connectionId, identity.deviceId, proof) }
        }

        fun forget(id: String) {
            val conn = _connections.value[id]
            val proof = credentialsFor(id)?.proof
            if (conn != null && proof != null) {
                val srv = conn.server.value
                scope.launch(ioDispatcher) {
                    replyOrNull { discoveryRepo.unpair(srv.ip, srv.httpPort, identity.deviceId, proof) }
                }
            }
            disconnect(id)
            gate.forget(id)
            store.forgetSatellite(id, reachedAt = conn?.server?.value?.ip)
            protocol.forget(id)
            _connections.update { it - id }
        }

        companion object {
            private const val DISC_PORT = 9879
            private const val DISC_TIMEOUT_MS = 4000
            private const val APPROVAL_POLL_INTERVAL_MS = 2000L

            // Matches the satellite's 2-minute pairing-request TTL. Stop waiting
            // once the request can no longer be accepted on the other side.
            private const val APPROVAL_TIMEOUT_MS = 120_000L
        }
    }
