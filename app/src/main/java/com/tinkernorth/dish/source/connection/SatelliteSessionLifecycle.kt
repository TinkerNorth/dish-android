// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.os.Build
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.source.system.isTelevision
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Owns [SatelliteConnectionManager]'s session failure, server-close, backoff retry, key-rejection,
 * rekey, and ordered teardown transitions so the manager stays thin and focused on public commands.
 */
internal class SatelliteSessionLifecycle(
    private val scope: CoroutineScope,
    private val store: ConnectionStore,
    private val gate: SatelliteTransitionGate,
    private val hostFacts: SatelliteHostFacts,
    private val mutations: SatelliteMutationCoordinator,
    private val connections: StateFlow<Map<String, SatelliteConnection>>,
    private val events: MutableSharedFlow<ConnectionEvent>,
    private val onRetryConnect: (DiscoveredServer) -> Unit,
) : SatelliteSessionOpenerHost {
    var sessionOpener: SatelliteSessionOpener? = null

    fun emitErrorIfUserInitiated(
        intent: ConnectIntent,
        error: ConnectionError,
    ) {
        if (intent == ConnectIntent.USER_INITIATED) events.tryEmit(ConnectionEvent.Error(error))
    }

    override suspend fun onDropUntrustedKey(
        conn: SatelliteConnection,
        intent: ConnectIntent,
        generation: Int,
        emitUserError: Boolean,
    ) {
        if (dropRejectedSession(conn, generation) && emitUserError) {
            emitErrorIfUserInitiated(intent, ConnectionError.RepairNeeded)
        }
    }

    override suspend fun onMissingKey(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        generation: Int,
    ) {
        if (gate.markDisconnectedIfCurrent(conn, generation) && intent == ConnectIntent.USER_INITIATED) {
            events.tryEmit(ConnectionEvent.PairingRequired(server))
        }
    }

    override suspend fun onFailSession(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        error: ConnectionError,
        retry: Boolean,
        generation: Int,
        emitUserError: Boolean,
    ) {
        val ended =
            gate.ifCurrent(conn.id, generation) {
                conn.markDisconnected()
                gate.recordFailure(conn.id, error)
                if (retry) scheduleRetry(conn, server, intent, generation)
            } != null
        if (ended && emitUserError) emitErrorIfUserInitiated(intent, error)
    }

    override fun onSessionDead(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    ) {
        gate.ifSessionCurrent(conn, session) {
            scheduleRetry(conn, server, ConnectIntent.RETRY_AFTER_DEATH, disconnectAt(conn.id))
        }
    }

    override fun onServerClose(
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
                    store.markSatelliteRefused(id)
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

    override suspend fun onRekey(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    ) {
        sessionOpener?.openSession(
            conn,
            server,
            ConnectIntent.RETRY_AFTER_DEATH,
            session.generation,
            replacing = session,
            requiresLiveSession = true,
        )
    }

    override fun onApplyFailures(
        serverName: String,
        failures: List<ControllerApplyDto>,
    ) {
        val error = ConnectionError.ApplyFailed(serverName, formatApplyFailureDetail(failures))
        scope.launch { events.emit(ConnectionEvent.Error(error)) }
    }

    suspend fun reopenSessionForReconcile(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    ) {
        sessionOpener?.openSession(conn, server, ConnectIntent.RETRY_AFTER_DEATH, session.generation, replacing = session)
    }

    fun dropRejectedSession(
        conn: SatelliteConnection,
        generation: Int,
    ): Boolean {
        if (!gate.markDisconnectedIfCurrent(conn, generation)) return false
        store.forgetSatelliteSharedKey(conn.id)
        store.markSatelliteRefused(conn.id)
        gate.markStale(conn.id)
        return true
    }

    fun dropRejectedSession(
        conn: SatelliteConnection,
        session: SessionTicket,
    ) {
        if (gate.ifSessionCurrent(conn, session) { conn.markDisconnected() } == null) return
        store.forgetSatelliteSharedKey(conn.id)
        store.markSatelliteRefused(conn.id)
        gate.markStale(conn.id)
    }

    fun disconnectAt(id: String): Int =
        synchronized(gate.lock) {
            val generation = gate.advanceDisconnectGeneration(id)
            gate.noteAwaitingApproval(id, false)
            hostFacts.features.clearRuntimeBackendState(id)
            val conn = connections.value[id] ?: return generation
            val srv = conn.server.value
            val cid = conn.connectionId
            conn.markDisconnected()
            val proof = cid?.let { mutations.credentialsFor(id)?.proof }
            if (cid != null && proof != null) {
                mutations.releaseSessionInOrder(srv, cid, proof)
            }
            generation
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
                if (connections.value[id]?.state?.value == SatelliteSessionState.Idle &&
                    id !in gate.staleSatelliteIds.value
                ) {
                    val target = store.remembered().firstOrNull { it.id == id }?.toDiscovered() ?: server
                    gate.ifCurrent(id, generation) { onRetryConnect(target) }
                }
            }
        gate.trackPendingRetry(id, retry)
    }
}

internal class SatelliteSlotSyncHandler(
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

internal class SatelliteManagerMutationHost(
    private val lifecycleProvider: () -> SatelliteSessionLifecycle,
) : SatelliteMutationHost {
    override fun onCredentialsRejected(
        conn: SatelliteConnection,
        session: SessionTicket,
    ) = lifecycleProvider().dropRejectedSession(conn, session)

    override suspend fun reopenForReconcile(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        session: SessionTicket,
    ) = lifecycleProvider().reopenSessionForReconcile(conn, server, session)

    override fun onApplyFailures(
        serverName: String,
        failures: List<ControllerApplyDto>,
    ) = lifecycleProvider().onApplyFailures(serverName, failures)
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

private fun formatApplyFailureDetail(failures: List<ControllerApplyDto>): String = failures.joinToString { "#${it.ctrlIdx}: ${it.result}" }
