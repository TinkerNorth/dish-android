// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.ControllerPutResponse
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.model.SessionViewDto
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import kotlinx.serialization.json.Json

// A connection that can be spoken to over REST right now: its UDP tuple is up and
// the shared key is still remembered. Handles per-session GET/PUT/DELETE REST calls.
internal class SatelliteLiveSession(
    val conn: SatelliteConnection,
    val session: SessionTicket,
    val server: DiscoveredServer,
    val proof: String,
    private val discoveryRepo: DiscoveryGateway,
    private val json: Json,
    private val deviceId: String,
    private val host: SatelliteMutationHost,
) {
    val connectionId: String get() = session.connectionId

    fun applyMutation(
        descriptor: ControllerDescriptor?,
        response: ControllerPutResponse,
    ) {
        conn.adoptEpoch(response.epoch)
        if (descriptor != null && response.controller != null) {
            val applied = listOf(response.controller)
            conn.applyResults(
                applied,
                listOf(descriptor),
                onApplyFailures = ::onApplyFailures,
            )
            host.onApplyResults(conn.id, applied)
        }
    }

    private fun onApplyFailures(failures: List<ControllerApplyDto>) = host.onApplyFailures(server.name, failures)

    suspend fun fetchView(): SessionViewDto? {
        val raw =
            replyOrNull {
                discoveryRepo.getSession(server.ip, server.httpPort, connectionId, deviceId, proof)
            }?.takeIf { !it.unreachable }?.body ?: return null
        return runCatching { json.decodeFromString(SessionViewDto.serializer(), raw) }.getOrNull()
    }

    suspend fun putController(descriptor: ControllerDescriptor): ControllerPutResponse? {
        val raw =
            replyOrNull {
                discoveryRepo.putController(
                    server.ip,
                    server.httpPort,
                    connectionId,
                    descriptor.ctrlIdx,
                    deviceId,
                    proof,
                    descriptor.toJson(),
                )
            }?.takeIf { !it.unreachable }?.body ?: return null
        return runCatching { json.decodeFromString(ControllerPutResponse.serializer(), raw) }.getOrNull()
    }

    suspend fun deleteController(ctrlIdx: Int): ControllerPutResponse? {
        val raw =
            replyOrNull {
                discoveryRepo.deleteController(
                    server.ip,
                    server.httpPort,
                    connectionId,
                    ctrlIdx,
                    deviceId,
                    proof,
                )
            }?.takeIf { !it.unreachable }?.body ?: return null
        return runCatching { json.decodeFromString(ControllerPutResponse.serializer(), raw) }.getOrNull()
    }
}

// A session PUT that answered after a disconnect: whatever it was granted goes straight back.
internal suspend fun releaseStaleSatelliteGrant(
    discoveryRepo: DiscoveryGateway,
    json: Json,
    deviceId: String,
    server: DiscoveredServer,
    reply: HttpReply?,
    proof: String,
) {
    val body = reply?.takeIf { !it.unreachable }?.body ?: return
    val granted = runCatching { json.decodeFromString(SessionResponse.serializer(), body) }.getOrNull()
    val connectionId = granted?.connectionId ?: return
    replyOrNull { discoveryRepo.disconnect(server.ip, server.httpPort, connectionId, deviceId, proof) }
}
