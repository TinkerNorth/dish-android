// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.model.screenGrantOf
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.isPrivateHostLiteral
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal interface SatelliteSessionOpenerHost {
    suspend fun onDropUntrustedKey(
        conn: SatelliteConnection,
        intent: ConnectIntent,
        generation: Int,
        emitUserError: Boolean,
    )

    suspend fun onMissingKey(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        generation: Int,
    )

    suspend fun onFailSession(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        error: ConnectionError,
        retry: Boolean,
        generation: Int,
        emitUserError: Boolean,
    )

    fun onSessionDead(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    )

    fun onServerClose(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        reason: Int,
        session: SessionTicket,
    )

    suspend fun onRekey(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    )

    fun onApplyFailures(
        serverName: String,
        failures: List<ControllerApplyDto>,
    )
}

internal class SatelliteSessionRuntimeDeps(
    val scope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher,
    val discoveryRepo: DiscoveryGateway,
    val controllerRepo: ControllerRepository,
    val json: Json,
)

internal class SatelliteSessionStateDeps(
    val store: ConnectionStore,
    val hostFacts: SatelliteHostFacts,
    val gate: SatelliteTransitionGate,
    val identity: SatelliteDeviceIdentity,
    val protocol: SatelliteProtocolNegotiator,
    val mutations: SatelliteMutationCoordinator,
)

internal class SatelliteSessionOpenerDeps(
    val runtime: SatelliteSessionRuntimeDeps,
    val state: SatelliteSessionStateDeps,
) {
    val scope: CoroutineScope get() = runtime.scope
    val ioDispatcher: CoroutineDispatcher get() = runtime.ioDispatcher
    val discoveryRepo: DiscoveryGateway get() = runtime.discoveryRepo
    val controllerRepo: ControllerRepository get() = runtime.controllerRepo
    val json: Json get() = runtime.json
    val store: ConnectionStore get() = state.store
    val hostFacts: SatelliteHostFacts get() = state.hostFacts
    val gate: SatelliteTransitionGate get() = state.gate
    val identity: SatelliteDeviceIdentity get() = state.identity
    val protocol: SatelliteProtocolNegotiator get() = state.protocol
    val mutations: SatelliteMutationCoordinator get() = state.mutations
}

/**
 * Runs declarative Satellite `PUT /api/connections` session establishment, wire opening, grant
 * adoption, and callback wiring under [SatelliteMutationCoordinator]'s per-host lock.
 */
internal class SatelliteSessionOpener(
    private val deps: SatelliteSessionOpenerDeps,
    private val host: SatelliteSessionOpenerHost,
) {
    suspend fun openSession(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        generation: Int,
        replacing: SessionTicket? = null,
        requiresLiveSession: Boolean = false,
        emitUserError: Boolean = true,
    ): ConnectionError? =
        withContext(deps.ioDispatcher) {
            try {
                val attempt = SessionAttempt(conn, server, intent, generation, emitUserError)
                val id = satelliteConnectionIdFor(server)
                var failure: ConnectionError? = null
                val sent =
                    deps.mutations.mutationLockFor(id).withLock {
                        if (deps.gate.isSuperseded(id, generation) || !restartForSessionPut(conn, replacing, requiresLiveSession)) {
                            return@withContext null
                        }
                        val outcome = executeSessionPut(id, attempt)
                        failure = outcome.error
                        outcome.descriptors
                    }
                if (sent != null) deps.mutations.convergeSlotChangesSinceSnapshot(conn, sent)
                failure
            } catch (ce: CancellationException) {
                if (replacing == null && conn.state.value != SatelliteSessionState.Live) {
                    deps.gate.markDisconnectedIfCurrent(conn, generation)
                }
                throw ce
            }
        }

    private fun restartForSessionPut(
        conn: SatelliteConnection,
        replacing: SessionTicket?,
        requiresLiveSession: Boolean,
    ): Boolean {
        if (replacing == null) return conn.state.value == SatelliteSessionState.Linking
        return deps.gate.ifSessionCurrent(conn, replacing) { conn.restartForFreshPut(requiresLiveSession) } == true
    }

    private suspend fun executeSessionPut(
        id: String,
        attempt: SessionAttempt,
    ): SessionPutOutcome {
        if (!isPrivateHostLiteral(attempt.server.ip)) {
            return failAttempt(attempt, ConnectionError.ServerUnreachable, retry = false)
        }
        val creds = deps.mutations.credentialsFor(id)
        if (creds == null) {
            if (deps.store.satelliteSharedKey(id) == null) {
                host.onMissingKey(attempt.conn, attempt.server, attempt.intent, attempt.generation)
                return SessionPutOutcome()
            }
            host.onDropUntrustedKey(attempt.conn, attempt.intent, attempt.generation, attempt.emitUserError)
            return SessionPutOutcome(error = ConnectionError.RepairNeeded)
        }
        val descriptors = attempt.conn.desiredDescriptors()
        val put = deps.protocol.putSession(id, attempt.conn, attempt.server, creds.proof, descriptors)
        val superseded = deps.gate.isSuperseded(id, attempt.generation)
        val parsed = if (put != null && !superseded) deps.protocol.parseSessionPutReply(put) else null
        return settleSessionPut(id, attempt, creds, descriptors, put, superseded, parsed)
    }

    private suspend fun settleSessionPut(
        id: String,
        attempt: SessionAttempt,
        creds: SatelliteCredentials,
        descriptors: List<ControllerDescriptor>,
        put: NegotiatedPut?,
        superseded: Boolean,
        parsed: SatelliteProtocolNegotiator.PutReply?,
    ): SessionPutOutcome =
        when {
            superseded -> {
                releaseStaleSatelliteGrant(deps.discoveryRepo, deps.json, deps.identity.deviceId, attempt.server, put?.reply, creds.proof)
                SessionPutOutcome()
            }
            put == null -> failAttempt(attempt, ConnectionError.SatelliteUpdateRequired, retry = false)
            parsed is SatelliteProtocolNegotiator.PutReply.Failed -> failAttempt(attempt, parsed.error, parsed.retry)
            else -> {
                val resp = (parsed as SatelliteProtocolNegotiator.PutReply.Ready).response
                if (resp.unauthorized) {
                    host.onDropUntrustedKey(attempt.conn, attempt.intent, attempt.generation, attempt.emitUserError)
                    SessionPutOutcome(error = ConnectionError.RepairNeeded)
                } else {
                    val adoptErr = adoptSessionResponse(id, attempt, creds, descriptors, put, resp)
                    if (adoptErr != null) SessionPutOutcome(error = adoptErr) else SessionPutOutcome(descriptors = descriptors)
                }
            }
        }

    private suspend fun failAttempt(
        attempt: SessionAttempt,
        error: ConnectionError,
        retry: Boolean,
    ): SessionPutOutcome {
        host.onFailSession(attempt.conn, attempt.server, attempt.intent, error, retry, attempt.generation, attempt.emitUserError)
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
        val handle = deps.controllerRepo.openWire(attempt.server, creds.pairingKey, tokenHex, saltHex, negotiated)
        if (handle == null) {
            deps.mutations.releaseSession(attempt.server, connId, creds.proof)
            return failAttempt(attempt, ConnectionError.WireFailed, retry = false).error
        }
        deps.protocol.noteNegotiated(id, negotiated)
        deps.store.rememberSatellite(attempt.server)
        deps.store.clearSatelliteRefused(id)
        deps.gate.clearStale(id)
        deps.gate.resetRetryAttempts(id)
        deps.gate.noteLive(id)
        noteMouseControlGrant(deps.hostFacts, id, resp)
        val grant = sessionGrantOf(handle, connId, descriptors, put, resp)
        val facts = SatelliteConnection.SessionFacts(resp.maxControllers, negotiated)
        val callbacks = sessionCallbacks(attempt.conn, attempt.server, SessionTicket(attempt.generation, connId, handle))
        if (!deps.gate.adoptGrant(attempt.conn, attempt.generation, grant, facts, callbacks)) {
            deps.controllerRepo.closeSocket(handle)
            deps.mutations.releaseSession(attempt.server, connId, creds.proof)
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
                scope = deps.scope,
                ioDispatcher = deps.ioDispatcher,
                mutations = deps.mutations,
                target = SatelliteSessionTarget(conn, server, session),
                host = host,
            )
        return SatelliteConnection.SessionCallbacks(
            onDead = handler::onDead,
            onClosedByServer = handler::onClosedByServer,
            onReconcileNeeded = handler::onReconcileNeeded,
            onRekeyNeeded = handler::onRekeyNeeded,
            onApplyFailures = handler::onApplyFailures,
        )
    }
}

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

private class SatelliteSessionTarget(
    val conn: SatelliteConnection,
    val server: DiscoveredServer,
    val session: SessionTicket,
)

private class SatelliteSessionCallbacksBridge(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val mutations: SatelliteMutationCoordinator,
    private val target: SatelliteSessionTarget,
    private val host: SatelliteSessionOpenerHost,
) {
    fun onDead() = host.onSessionDead(target.conn, target.server, target.session)

    fun onClosedByServer(reason: Int) = host.onServerClose(target.conn, target.server, reason, target.session)

    fun onReconcileNeeded() {
        scope.launch(ioDispatcher) { mutations.reconcile(target.conn, target.server, target.session) }
    }

    fun onRekeyNeeded() {
        scope.launch(ioDispatcher) { host.onRekey(target.conn, target.server, target.session) }
    }

    fun onApplyFailures(failures: List<ControllerApplyDto>) = host.onApplyFailures(target.server.name, failures)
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
