// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

// Owns every generation-guarded state transition, retry backoff, approval poll cancellation,
// and user-disconnect hold for SatelliteConnectionManager under a single transitionLock.
internal class SatelliteTransitionGate {
    private val _staleSatelliteIds = MutableStateFlow<Set<String>>(emptySet())
    val staleSatelliteIds: StateFlow<Set<String>> = _staleSatelliteIds.asStateFlow()

    // Satellites the user disconnected: every reconnect the app makes on its own (the foreground
    // auto reconnect, a reappearing host, a silent retry) leaves them down until the user connects
    // one again or forgets it. A teardown the manager makes itself marks nothing. In memory only,
    // for this process. Added and checked under transitionLock, so a user disconnect lands wholly
    // before or after a silent connect's check. Published so the play model knows no pad waits
    // for such a link.
    private val _closedByThePerson = MutableStateFlow<Set<String>>(emptySet())
    val closedByThePerson: StateFlow<Set<String>> = _closedByThePerson.asStateFlow()

    private val _diagnostics = MutableStateFlow<Map<String, SatelliteLinkDiagnostics>>(emptyMap())
    val diagnostics: StateFlow<Map<String, SatelliteLinkDiagnostics>> = _diagnostics.asStateFlow()

    // Path-B approval polls run up to APPROVAL_TIMEOUT_MS and can call openSession
    // long after the user forgot the satellite. Keyed by id so disconnect/forget
    // (and a re-issued request) can cancel the in-flight poll.
    private val approvalPollJobs = ConcurrentHashMap<String, Job>()

    // Consecutive silent-retry count per satellite id: drives the exponential backoff.
    // Reset on a successful session or any user action.
    private val retryAttempts = ConcurrentHashMap<String, Int>()

    // Silent retries still waiting out their backoff, per satellite id: disconnect cancels
    // them all, since one that fired afterwards would undo the disconnect.
    private val pendingRetries = ConcurrentHashMap<String, MutableSet<Job>>()

    // Bumped by every disconnect. A handshake notes the generation it started under; when a
    // disconnect has moved it on by the time a round trip answers, the handshake stops without
    // touching the connection (a newer handshake may own it by then) and hands back any session
    // it was granted. Written only under transitionLock.
    private val disconnectGenerations = ConcurrentHashMap<String, Int>()

    // A disconnect (from the UI thread) and a handshake, converge or retry (on the app scope's
    // workers) each change the connection under this lock together with the generation check that
    // decides the change, so a disconnect lands wholly before or wholly after it, never between.
    val lock = Any()

    fun generationOf(id: String): Int = disconnectGenerations[id] ?: 0

    fun isSuperseded(
        id: String,
        generation: Int,
    ): Boolean = generationOf(id) != generation

    // Runs [transition] only while no disconnect has overtaken [generation]; null when one has.
    inline fun <T> ifCurrent(
        id: String,
        generation: Int,
        transition: () -> T,
    ): T? =
        synchronized(lock) {
            if (isSuperseded(id, generation)) null else transition()
        }

    // Runs [transition] only while [session] is still the connection's: no disconnect overtook it and
    // no later session replaced it. Null when either has.
    inline fun <T> ifSessionCurrent(
        conn: SatelliteConnection,
        session: SessionTicket,
        transition: () -> T,
    ): T? =
        synchronized(lock) {
            val isTheSameSession = conn.connectionId == session.connectionId && conn.handle == session.handle
            if (isSuperseded(conn.id, session.generation) || !isTheSameSession) null else transition()
        }

    // The generation is read before the connection turns Linking: a disconnect that lands as a
    // handshake starts must supersede it, not hand it the generation that disconnect began.
    fun beginHandshake(
        conn: SatelliteConnection,
        server: DiscoveredServer,
    ): Int =
        synchronized(lock) {
            val generation = generationOf(conn.id)
            conn.updateServer(server)
            conn.markConnecting()
            generation
        }

    // Idempotent on live/in-flight: a foreground kick must not restart pair/auth mid-handshake, so a
    // connection that is not Idle only takes the fresh address, and null says no handshake began.
    // The Idle check and the turn to Linking are one locked step: of two connects landing together,
    // exactly one finds the connection Idle. A connect the user did not ask for begins nothing on
    // a satellite the user disconnected.
    fun beginHandshakeIfIdle(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
    ): Int? =
        synchronized(lock) {
            val wasKicked = _diagnostics.value[conn.id]?.closeReason == SatelliteConnection.CLOSE_REASON_KICKED
            val isHeldDown = intent != ConnectIntent.USER_INITIATED && (conn.id in _closedByThePerson.value || wasKicked)
            if (isHeldDown) return null
            if (conn.state.value != SatelliteSessionState.Idle) {
                conn.updateServer(server)
                return null
            }
            beginHandshake(conn, server)
        }

    // False when a disconnect overtook the handshake: a newer one may own the connection by then.
    fun markDisconnectedIfCurrent(
        conn: SatelliteConnection,
        generation: Int,
    ): Boolean = ifCurrent(conn.id, generation) { conn.markDisconnected() } != null

    // The grant becomes the connection's only while this handshake still owns it: no disconnect
    // overtook it, and it is still Linking (a sibling handshake under the same generation, a PIN
    // submitted while a connect was linking, may have gone Live first).
    fun adoptGrant(
        conn: SatelliteConnection,
        generation: Int,
        grant: SatelliteConnection.SessionGrant,
        facts: SatelliteConnection.SessionFacts,
        callbacks: SatelliteConnection.SessionCallbacks,
    ): Boolean =
        ifCurrent(conn.id, generation) {
            val ownsTheConnection = conn.state.value == SatelliteSessionState.Linking
            if (ownsTheConnection) {
                conn.protocolVersion = facts.protocolVersion
                conn.noteSessionFacts(facts.maxControllers, facts.protocolVersion)
            }
            ownsTheConnection && conn.markConnected(grant, callbacks)
        } == true

    // Registers a new approval poll in the same locked step that starts its handshake and
    // cancels any prior poll for [conn.id].
    fun startApprovalPoll(
        scope: CoroutineScope,
        conn: SatelliteConnection,
        server: DiscoveredServer,
        block: suspend (Int) -> Unit,
    ) {
        val id = conn.id
        val poll =
            synchronized(lock) {
                approvalPollJobs.remove(id)?.cancel()
                val generation = beginHandshake(conn, server)
                val registered = scope.launch(start = CoroutineStart.LAZY) { block(generation) }
                approvalPollJobs[id] = registered
                registered
            }
        poll.invokeOnCompletion { approvalPollJobs.remove(id, poll) }
        poll.start()
    }

    // Ends the approval request only while [poll] is still the registered one and no disconnect
    // overtook [generation].
    fun finishCurrentApprovalPoll(
        conn: SatelliteConnection,
        poll: Job,
        generation: Int,
    ): Boolean =
        synchronized(lock) {
            val isTheCurrentRequest = approvalPollJobs[conn.id] === poll
            isTheCurrentRequest && markDisconnectedIfCurrent(conn, generation)
        }

    fun isApprovalPollActive(id: String): Boolean = synchronized(lock) { approvalPollJobs[id]?.isActive == true }

    fun noteUserAttempt(id: String) {
        retryAttempts.remove(id)
        _closedByThePerson.update { closed -> closed - id }
        updateDiagnostics(id) { it.copy(retryAtMs = null, closeReason = null, busy503 = false) }
    }

    fun noteLive(id: String) {
        _diagnostics.update { map -> if (id in map) map - id else map }
    }

    fun noteRetryScheduled(
        id: String,
        delayMs: Long,
    ) {
        val retryAt = System.currentTimeMillis() + delayMs
        updateDiagnostics(id) { it.copy(retryAtMs = retryAt) }
    }

    fun noteCloseReason(
        id: String,
        reason: Int,
    ) {
        updateDiagnostics(id) { it.copy(closeReason = reason, busy503 = false, awaitingApproval = false) }
    }

    fun noteBusy503(id: String) {
        updateDiagnostics(id) { it.copy(busy503 = true) }
    }

    fun noteIdentityChanged(id: String) {
        updateDiagnostics(id) { it.copy(identityChanged = true, retryAtMs = null, busy503 = false) }
    }

    fun noteAwaitingApproval(
        id: String,
        awaiting: Boolean,
    ) {
        updateDiagnostics(id) { it.copy(awaitingApproval = awaiting) }
    }

    fun recordFailure(
        id: String,
        error: ConnectionError,
    ) {
        when (error) {
            ConnectionError.ServerBusy -> noteBusy503(id)
            ConnectionError.IdentityChanged -> noteIdentityChanged(id)
            else -> Unit
        }
    }

    private fun updateDiagnostics(
        id: String,
        transform: (SatelliteLinkDiagnostics) -> SatelliteLinkDiagnostics,
    ) {
        _diagnostics.update { map ->
            val current = map[id] ?: SatelliteLinkDiagnostics()
            val next = transform(current)
            if (next == SatelliteLinkDiagnostics()) map - id else map + (id to next)
        }
    }

    fun resetRetryAttempts(id: String) {
        retryAttempts.remove(id)
    }

    fun nextRetryDelayMs(id: String): Long {
        val attempt = retryAttempts.merge(id, 1, Int::plus) ?: 1
        return (RETRY_BASE_MS shl (attempt - 1).coerceAtMost(RETRY_MAX_SHIFT))
            .coerceAtMost(RETRY_MAX_MS)
    }

    fun trackPendingRetry(
        id: String,
        retry: Job,
    ) {
        val pending = pendingRetries.computeIfAbsent(id) { ConcurrentHashMap.newKeySet() }
        pending += retry
        retry.invokeOnCompletion { pending -= retry }
    }

    // Discovery saw a paired PC again while a silent retry was waiting out its backoff: cancel
    // the timer and reset backoff so the manager dials at once. A PC the person disconnected,
    // one that went stale, one whose identity changed, or one replaced by a newer session is
    // never woken.
    fun wakePendingRetry(id: String): Boolean =
        synchronized(lock) {
            if (id in _closedByThePerson.value || id in _staleSatelliteIds.value) return false
            val diag = _diagnostics.value[id]
            val nonRetriableClose =
                diag?.closeReason == SatelliteConnection.CLOSE_REASON_REPLACED ||
                    diag?.closeReason == SatelliteConnection.CLOSE_REASON_KICKED
            if (diag?.identityChanged == true || nonRetriableClose) return false
            val jobs = pendingRetries.remove(id)
            if (jobs.isNullOrEmpty()) return false
            jobs.forEach { it.cancel() }
            retryAttempts.remove(id)
            updateDiagnostics(id) { it.copy(retryAtMs = null) }
            true
        }

    fun markStale(id: String) {
        _staleSatelliteIds.update { if (id in it) it else it + id }
    }

    fun clearStale(id: String) {
        _staleSatelliteIds.update { if (id in it) it - id else it }
    }

    fun markClosedByPerson(id: String) {
        _closedByThePerson.update { closed -> closed + id }
    }

    fun clearClosedByPerson(id: String) {
        _closedByThePerson.update { closed -> closed - id }
    }

    // Stops any reverse-pairing poll and pending silent retries, bumps generation, and returns
    // the new generation. Must be called under [lock].
    fun advanceDisconnectGeneration(id: String): Int {
        approvalPollJobs.remove(id)?.cancel()
        pendingRetries.remove(id)?.forEach { it.cancel() }
        val generation = generationOf(id) + 1
        disconnectGenerations[id] = generation
        return generation
    }

    fun forget(id: String) {
        clearClosedByPerson(id)
        clearStale(id)
        retryAttempts.remove(id)
        _diagnostics.update { it - id }
    }

    private companion object {
        // Bounded exponential backoff for silent reconnects: 1s, 2s, 4s …
        // capped at 60s. A momentary Wi-Fi drop self-heals fast; a real
        // outage stops hammering the satellite's buffers.
        const val RETRY_BASE_MS = 1000L
        const val RETRY_MAX_MS = 60_000L
        const val RETRY_MAX_SHIFT = 6
    }
}
