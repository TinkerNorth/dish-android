// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.model.asksForTheScreen
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_MIN
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.controllersArrayJson
import com.tinkernorth.dish.core.net.dishProtocolSpeakFor
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

internal class NegotiatedPut(
    val reply: HttpReply?,
    val speak: Int,
    val askedForScreen: Boolean = false,
)

// Tracks the protocol version settled with each satellite and performs the one-retry
// 409 negotiation dance for both session PUT and pair round trips.
internal class SatelliteProtocolNegotiator(
    private val discoveryRepo: DiscoveryGateway,
    private val json: Json,
    private val hostFacts: SatelliteHostFacts,
    private val identity: SatelliteDeviceIdentity,
) {
    // The protocol version settled with each satellite (offer accepted, or the 409
    // echo). Cleared on forget so a replaced install renegotiates from scratch.
    private val negotiatedProtocol = ConcurrentHashMap<String, Int>()

    fun forget(id: String) {
        negotiatedProtocol.remove(id)
    }

    fun noteNegotiated(
        id: String,
        version: Int,
    ) {
        val settled = negotiatedProtocol.merge(id, version) { existing, candidate -> minOf(existing, candidate) } ?: version
        hostFacts.features.noteProtocolVersion(id, settled)
    }

    fun protocolRejectMessage(body: String): ConnectionError =
        when {
            (supportedVersionFrom(body) ?: 0) > DISH_PROTOCOL_CURRENT -> ConnectionError.AppUpdateRequired
            else -> ConnectionError.SatelliteUpdateRequired
        }

    // One session PUT at the version we'd speak, retried once when the 409 echoes
    // a version this client also speaks. Null when no shared version exists at
    // all; a surviving 409 maps through protocolRejectMessage in the caller.
    suspend fun putSession(
        id: String,
        conn: SatelliteConnection,
        server: DiscoveredServer,
        proof: String,
        descriptors: List<ControllerDescriptor>,
    ): NegotiatedPut? {
        val offered = versionToSpeak(id) ?: return null
        val firstReply = putSessionAt(id, conn, server, proof, descriptors, offered)
        val retryWith = firstReply?.takeIf { it.status == HTTP_CONFLICT }?.let { protocolRetryVersion(it.body, offered) }
        if (retryWith == null) return NegotiatedPut(firstReply, offered, asksForScreen(id, offered))
        noteNegotiated(id, retryWith)
        val retryReply = putSessionAt(id, conn, server, proof, descriptors, retryWith)
        return NegotiatedPut(retryReply, retryWith, asksForScreen(id, retryWith))
    }

    // One pair round-trip at the version we'd speak, retried once when the 409
    // echoes a version this client also speaks. Callers keep their reply-shape
    // handling; a surviving 409 maps through protocolRejectMessage.
    suspend fun pair(
        id: String,
        server: DiscoveredServer,
        pin: String,
        clientPin: String = "",
    ): HttpReply? {
        val speak = versionToSpeak(id) ?: DISH_PROTOCOL_MIN
        val first =
            replyOrNull {
                discoveryRepo.pair(
                    server.ip,
                    server.pairPort,
                    identity.deviceId,
                    identity.deviceName,
                    pin,
                    clientPin,
                    protocolVersion = speak,
                )
            }
        if (first == null || first.status != HTTP_CONFLICT) return first
        val retryWith = protocolRetryVersion(first.body, speak) ?: return first
        noteNegotiated(id, retryWith)
        return replyOrNull {
            discoveryRepo.pair(
                server.ip,
                server.pairPort,
                identity.deviceId,
                identity.deviceName,
                pin,
                clientPin,
                protocolVersion = retryWith,
            )
        }
    }

    // The version to offer [id] on the next request, or null when the satellite is
    // verifiably older than anything this client still speaks. Seeded from the
    // advertisement documents; settled by the 409 echo; remembered per satellite.
    private fun versionToSpeak(id: String): Int? {
        negotiatedProtocol[id]?.let { return it }
        val advertised =
            hostFacts.features
                .featuresFor(id)
                ?.protocolVersion
                ?.takeIf { it > 0 }
        return dishProtocolSpeakFor(advertised)
    }

    // A 409's `supported` echo strictly lower than what we just offered (and within our
    // supported floor) means one downgrade retry settles it; an echo >= what we already
    // offered or outside our range terminates immediately without a redundant retry.
    internal fun protocolRetryVersion(
        body: String,
        speak: Int,
    ): Int? {
        val supported = supportedVersionFrom(body) ?: return null
        return supported.takeIf { it in DISH_PROTOCOL_MIN until speak && it <= DISH_PROTOCOL_CURRENT }
    }

    private fun supportedVersionFrom(body: String): Int? =
        runCatching { json.decodeFromString(SessionResponse.serializer(), body) }
            .getOrNull()
            ?.supported
            ?.takeIf { it > 0 }

    fun asksForScreen(
        id: String,
        version: Int,
    ): Boolean = asksForTheScreen(hostFacts.features.featuresFor(id), version, hostFacts.screen.gate)

    private suspend fun putSessionAt(
        id: String,
        conn: SatelliteConnection,
        server: DiscoveredServer,
        proof: String,
        descriptors: List<ControllerDescriptor>,
        version: Int,
    ): HttpReply? =
        replyOrNull {
            discoveryRepo.putSession(
                server.ip,
                server.httpPort,
                identity.deviceId,
                identity.deviceName,
                proof,
                controllersArrayJson(descriptors),
                conn.wantsMouseControl(version),
                version,
                asksForScreen(id, version),
            )
        }

    internal sealed interface PutReply {
        data class Ready(
            val response: SessionResponse,
        ) : PutReply

        data class Failed(
            val error: ConnectionError,
            val retry: Boolean,
        ) : PutReply
    }

    fun parseSessionPutReply(put: NegotiatedPut): PutReply {
        val reply = put.reply ?: return PutReply.Failed(ConnectionError.ServerUnreachable, retry = true)
        return when {
            reply.status == HTTP_SERVICE_UNAVAILABLE -> PutReply.Failed(ConnectionError.ServerBusy, retry = true)
            reply.status == HTTP_CONFLICT -> PutReply.Failed(protocolRejectMessage(reply.body), retry = false)
            reply.pinMismatch -> PutReply.Failed(ConnectionError.IdentityChanged, retry = false)
            reply.unreachable -> PutReply.Failed(ConnectionError.ServerUnreachable, retry = true)
            else -> decodeSessionPutResponse(reply.body)
        }
    }

    private fun decodeSessionPutResponse(body: String): PutReply {
        val decoded = runCatching { json.decodeFromString(SessionResponse.serializer(), body) }.getOrNull()
        return if (decoded == null) {
            PutReply.Failed(ConnectionError.ServerUnreachable, retry = true)
        } else {
            PutReply.Ready(decoded)
        }
    }

    internal companion object {
        const val HTTP_CONFLICT = 409
        const val HTTP_SERVICE_UNAVAILABLE = 503
    }
}
