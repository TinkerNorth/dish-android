// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.ControllerPutResponse
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.PAIRING_KEY_BYTES
import com.tinkernorth.dish.core.net.PAIRING_KEY_HEX_LEN
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.hmacProof
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

internal interface SatelliteMutationHost {
    fun onCredentialsRejected(
        conn: SatelliteConnection,
        session: SessionTicket,
    )

    suspend fun reopenForReconcile(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    )

    fun onApplyFailures(
        serverName: String,
        failures: List<ControllerApplyDto>,
    )
}

/**
 * Serializes per-connection Satellite HTTP mutations (`PUT /api/connections`, controller PUT/DELETE,
 * reconcile, disconnect/unpair, and live diagnostics) on the control plane.
 */
internal class SatelliteMutationCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val discoveryRepo: DiscoveryGateway,
    private val store: ConnectionStore,
    private val identity: SatelliteDeviceIdentity,
    private val gate: SatelliteTransitionGate,
    private val json: Json,
    private val host: SatelliteMutationHost,
) {
    // Session PUT preserves the server connection id, so it shares the controller mutation queue.
    private val mutationLocks = ConcurrentHashMap<String, Mutex>()

    // Single-flight reconcile guard per id: heartbeat ticks fire every second, reconcile can take longer.
    private val reconcileInFlight = ConcurrentHashMap<String, Boolean>()

    fun mutationLockFor(id: String): Mutex = mutationLocks.computeIfAbsent(id) { Mutex() }

    fun credentialsFor(id: String): SatelliteCredentials? {
        val keyHex = store.satelliteSharedKey(id) ?: return null
        val key = if (keyHex.length == PAIRING_KEY_HEX_LEN) runCatching { hexToBytes(keyHex) }.getOrNull() else null
        if (key == null || key.size != PAIRING_KEY_BYTES) return null
        return SatelliteCredentials(key, hmacProof(key, identity.deviceId))
    }

    fun peerFor(conn: SatelliteConnection?): SatellitePeer? {
        if (conn?.connectionId == null) return null
        return credentialsFor(conn.id)?.let { SatellitePeer(conn.server.value, identity.deviceId, it.proof, it.pairingKey) }
    }

    suspend fun connectionDiagnostics(
        conn: SatelliteConnection?,
        timeoutMs: Int,
    ): DiagnosticsAnswer {
        if (conn == null) return DiagnosticsAnswer.NotLive
        val connectionId = conn.connectionId ?: return DiagnosticsAnswer.NotLive
        val creds = credentialsFor(conn.id) ?: return DiagnosticsAnswer.NoKey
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

    suspend fun convergeSlotChangesSinceSnapshot(
        conn: SatelliteConnection,
        sent: List<ControllerDescriptor>,
    ) {
        if (conn.state.value != SatelliteSessionState.Live) return
        val converge = lateSlotConverge(sent, conn.desiredDescriptors())
        converge.deletes.forEach { ctrlIdx -> syncController(conn, ctrlIdx) }
        converge.resyncs.forEach { ctrlIdx -> syncController(conn, ctrlIdx) }
    }

    suspend fun reconcile(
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
                rejectsOurCredentials(view.code) -> host.onCredentialsRejected(conn, session)
                view.connectionId == live.connectionId && conn.matchesAppliedView(view) ->
                    gate.ifSessionCurrent(conn, session) { conn.adoptView(view) }
                else -> host.reopenForReconcile(conn, server, session)
            }
        } finally {
            reconcileInFlight.remove(id)
        }
    }

    suspend fun syncController(
        conn: SatelliteConnection,
        ctrlIdx: Int,
    ) {
        if (conn.state.value != SatelliteSessionState.Live) return
        val connectionId = conn.connectionId ?: return
        val ticket = SessionTicket(gate.generationOf(conn.id), connectionId, conn.handle)
        val live = liveSessionFor(conn, ticket) ?: return
        val folded = mutationLockFor(conn.id).withLock { convergeController(live, ctrlIdx) }
        if (folded && conn.wantsMouseControl() != conn.mouseControlGranted) {
            reconcile(conn, live.server, live.session)
        }
    }

    fun releaseSessionInOrder(
        server: DiscoveredServer,
        connectionId: String,
        proof: String,
    ) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val id = satelliteConnectionIdFor(server)
            mutationLockFor(id).withLock {
                withContext(ioDispatcher) { releaseSession(server, connectionId, proof) }
            }
        }
    }

    suspend fun releaseSession(
        server: DiscoveredServer,
        connectionId: String,
        proof: String,
    ) {
        replyOrNull { discoveryRepo.disconnect(server.ip, server.httpPort, connectionId, identity.deviceId, proof) }
    }

    fun unpairInBackground(
        server: DiscoveredServer,
        proof: String,
    ) {
        scope.launch(ioDispatcher) {
            replyOrNull { discoveryRepo.unpair(server.ip, server.httpPort, identity.deviceId, proof) }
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
            host = host,
        )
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
            host.onCredentialsRejected(live.conn, live.session)
            return false
        }
        if (response.error != null || (descriptor != null && response.controller == null)) return false
        return gate.ifSessionCurrent(live.conn, live.session) { live.applyMutation(descriptor, response) } != null
    }
}
