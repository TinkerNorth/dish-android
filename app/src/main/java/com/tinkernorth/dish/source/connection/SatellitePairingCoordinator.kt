// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.PairResponse
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.repository.ConnectionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

internal interface SatellitePairingHost {
    suspend fun openPairedSession(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        generation: Int,
    )

    suspend fun failPairingSession(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        error: ConnectionError,
        generation: Int,
    )

    suspend fun onPairingRequired(server: DiscoveredServer)

    suspend fun onApprovalError(error: ConnectionError)
}

internal class SatellitePairingCoordinator(
    private val discoveryRepo: DiscoveryGateway,
    private val store: ConnectionStore,
    private val protocol: SatelliteProtocolNegotiator,
    private val gate: SatelliteTransitionGate,
    private val identity: SatelliteDeviceIdentity,
    private val json: Json,
    private val scope: CoroutineScope,
    private val host: SatellitePairingHost,
) {
    private sealed interface PairParse {
        data class Ready(
            val response: PairResponse,
        ) : PairParse

        data class Failed(
            val error: ConnectionError,
        ) : PairParse
    }

    suspend fun pairAndConnect(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        intent: ConnectIntent,
        generation: Int,
    ) {
        val id = satelliteConnectionIdFor(server)
        val parsed = parsePairReply(protocol.pair(id, server, pin = ""))
        if (parsed is PairParse.Failed) {
            return host.failPairingSession(conn, server, intent, parsed.error, generation)
        }
        val pair = (parsed as PairParse.Ready).response
        if (!pair.ok || pair.sharedKey == null) {
            handleMissingKey(conn, server, id, intent, generation)
            return
        }
        if (gate.isSuperseded(id, generation)) return
        gate.clearStale(id)
        store.setSatelliteSharedKey(id, pair.sharedKey)
        host.openPairedSession(conn, server, intent, generation)
    }

    suspend fun pairWithPin(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        pin: String,
        generation: Int,
    ) {
        val id = satelliteConnectionIdFor(server)
        val parsed = parsePairReply(protocol.pair(id, server, pin))
        if (parsed is PairParse.Failed) {
            return failPinAttempt(conn, server, parsed.error, generation)
        }
        val pair = (parsed as PairParse.Ready).response
        if (!pair.ok || pair.sharedKey == null) {
            return failPinAttempt(conn, server, pairingRefusal(pair.error), generation)
        }
        if (gate.isSuperseded(id, generation)) return
        gate.clearStale(id)
        store.setSatelliteSharedKey(id, pair.sharedKey)
        host.openPairedSession(conn, server, ConnectIntent.USER_INITIATED, generation)
    }

    // Path A wrong-PIN failure must NOT tear down an active Path B approval poll or reset
    // the connection from Linking -> Idle (which would drop a subsequent Path B approval).
    private suspend fun failPinAttempt(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        error: ConnectionError,
        generation: Int,
    ) {
        if (gate.isApprovalPollActive(conn.id)) {
            if (!gate.isSuperseded(conn.id, generation)) host.onApprovalError(error)
        } else {
            host.failPairingSession(conn, server, ConnectIntent.USER_INITIATED, error, generation)
        }
    }

    suspend fun awaitApproval(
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
        pollApprovalUntilSettled(conn, server, id, generation)
    }

    private suspend fun pollApprovalUntilSettled(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        id: String,
        generation: Int,
    ) {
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
                scope.launch { host.openPairedSession(conn, server, ConnectIntent.USER_INITIATED, generation) }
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

    sealed interface ManualProbeOutcome {
        data class Keyed(
            val sharedKey: String,
        ) : ManualProbeOutcome

        data object NeedsPin : ManualProbeOutcome

        data class Failed(
            val error: ConnectionError,
        ) : ManualProbeOutcome
    }

    suspend fun probeManualPair(
        id: String,
        server: DiscoveredServer,
    ): ManualProbeOutcome {
        val parsed = parsePairReply(protocol.pair(id, server, pin = ""))
        if (parsed is PairParse.Failed) return ManualProbeOutcome.Failed(parsed.error)
        val pair = (parsed as PairParse.Ready).response
        return if (pair.ok && pair.sharedKey != null) {
            ManualProbeOutcome.Keyed(pair.sharedKey)
        } else {
            ManualProbeOutcome.NeedsPin
        }
    }

    private fun parsePairReply(reply: HttpReply?): PairParse =
        when {
            reply == null || reply.unreachable -> PairParse.Failed(unreachableMessage(reply))
            reply.status == HTTP_TOO_MANY_REQUESTS -> PairParse.Failed(parseRateLimitedPairingError(reply.body))
            reply.status == SatelliteProtocolNegotiator.HTTP_SERVICE_UNAVAILABLE ->
                PairParse.Failed(ConnectionError.ServerBusy)
            reply.status == SatelliteProtocolNegotiator.HTTP_CONFLICT ->
                PairParse.Failed(protocol.protocolRejectMessage(reply.body))
            else -> {
                val decoded = runCatching { json.decodeFromString(PairResponse.serializer(), reply.body) }.getOrNull()
                if (decoded == null) {
                    PairParse.Failed(ConnectionError.ServerUnreachable)
                } else if (decoded.error == ERROR_PIN_BURNED || decoded.code == CODE_PAKE_CONFIRM_FAILED) {
                    PairParse.Failed(ConnectionError.PairingRateLimited(decoded.retryAfterSec?.takeIf { it > 0 }))
                } else {
                    PairParse.Ready(decoded)
                }
            }
        }

    private fun parseRateLimitedPairingError(body: String): ConnectionError {
        val decoded = runCatching { json.decodeFromString(PairResponse.serializer(), body) }.getOrNull()
        return ConnectionError.PairingRateLimited(decoded?.retryAfterSec?.takeIf { it > 0 })
    }

    private suspend fun handleMissingKey(
        conn: SatelliteConnection,
        server: DiscoveredServer,
        id: String,
        intent: ConnectIntent,
        generation: Int,
    ) {
        // Reachable but no key and no PIN sent: first-time pair / server forgot us.
        if (gate.markDisconnectedIfCurrent(conn, generation)) {
            when (intent) {
                ConnectIntent.USER_INITIATED -> host.onPairingRequired(server)
                ConnectIntent.AUTO_RECONNECT,
                ConnectIntent.RETRY_AFTER_DEATH,
                -> gate.markStale(id)
            }
        }
    }

    private suspend fun failApprovalRequest(
        conn: SatelliteConnection,
        error: ConnectionError,
        generation: Int,
    ) {
        gate.noteAwaitingApproval(conn.id, false)
        if (gate.finishCurrentApprovalPoll(conn, currentCoroutineContext().job, generation)) {
            host.onApprovalError(error)
        }
    }

    private companion object {
        const val APPROVAL_POLL_INTERVAL_MS = 2000L

        // Matches the satellite's 2-minute pairing-request TTL. Stop waiting
        // once the request can no longer be accepted on the other side.
        const val APPROVAL_TIMEOUT_MS = 120_000L
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val ERROR_PIN_BURNED = "pinBurned"
        const val CODE_PAKE_CONFIRM_FAILED = "pakeConfirmFailed"
    }
}
