// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.CatalogDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.ServerCapabilitiesDto
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.core.net.isPrivateHostLiteral
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedSatellite
import com.tinkernorth.dish.repository.SatelliteAddressUpdateResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

internal sealed interface ManualServerResolution {
    data class Ready(
        val server: DiscoveredServer,
    ) : ManualServerResolution

    data class Failed(
        val error: ConnectionError,
    ) : ManualServerResolution
}

internal class SatelliteManualConnector(
    private val ioDispatcher: CoroutineDispatcher,
    private val store: ConnectionStore,
    private val gate: SatelliteTransitionGate,
    private val pairing: SatellitePairingCoordinator,
    private val isLive: (String) -> Boolean,
    private val findOrCreate: (String, DiscoveredServer) -> SatelliteConnection,
    private val openSession: suspend (SatelliteConnection, DiscoveredServer, Int) -> ConnectionError?,
) {
    suspend fun connectManual(server: DiscoveredServer): ManualSatelliteConnectResult {
        val resolved = withContext(ioDispatcher) { resolveManualSatelliteServer(server) }
        if (resolved is ManualServerResolution.Failed) return ManualSatelliteConnectResult.Failed(resolved.error)
        val target = (resolved as ManualServerResolution.Ready).server
        val remembered = store.remembered().firstOrNull { it.ip == target.ip && it.udpPort == target.udpPort }
        val effective =
            if (remembered != null) {
                target.copy(name = remembered.name.ifBlank { target.name }, machineId = remembered.machineId)
            } else {
                target
            }
        val id = satelliteConnectionIdFor(effective)
        if (store.satelliteSharedKey(id) != null) return connectKeyedManual(id, effective)
        return when (val probe = withContext(ioDispatcher) { pairing.probeManualPair(id, effective) }) {
            is SatellitePairingCoordinator.ManualProbeOutcome.Failed -> ManualSatelliteConnectResult.Failed(probe.error)
            SatellitePairingCoordinator.ManualProbeOutcome.NeedsPin -> ManualSatelliteConnectResult.PairingRequired(effective)
            is SatellitePairingCoordinator.ManualProbeOutcome.Keyed -> {
                store.setSatelliteSharedKey(id, probe.sharedKey)
                connectKeyedManual(id, effective)
            }
        }
    }

    private suspend fun connectKeyedManual(
        id: String,
        server: DiscoveredServer,
    ): ManualSatelliteConnectResult {
        if (isLive(id)) return ManualSatelliteConnectResult.Connected(id)
        gate.noteUserAttempt(id)
        val conn = findOrCreate(id, server)
        val generation =
            gate.beginHandshakeIfIdle(conn, server, ConnectIntent.USER_INITIATED)
                ?: return if (conn.state.value == SatelliteSessionState.Live) {
                    ManualSatelliteConnectResult.Connected(id)
                } else {
                    ManualSatelliteConnectResult.Failed(ConnectionError.ServerBusy)
                }
        val err =
            try {
                openSession(conn, server, generation)
            } catch (ce: CancellationException) {
                if (conn.state.value != SatelliteSessionState.Live) {
                    gate.markDisconnectedIfCurrent(conn, generation)
                }
                throw ce
            }
        return when {
            err == null && conn.state.value == SatelliteSessionState.Live -> ManualSatelliteConnectResult.Connected(id)
            err == ConnectionError.RepairNeeded -> ManualSatelliteConnectResult.PairingRequired(server)
            else -> ManualSatelliteConnectResult.Failed(err ?: ConnectionError.ServerUnreachable)
        }
    }
}

internal fun resolveManualSatelliteServer(server: DiscoveredServer): ManualServerResolution {
    val host = server.ip.trim()
    if (isIpv6Literal(host)) return ManualServerResolution.Failed(ConnectionError.Ipv6Unsupported)
    if (isPrivateHostLiteral(host)) return ManualServerResolution.Ready(server.copy(ip = host))
    if (isNumericIpv4Literal(host)) return ManualServerResolution.Failed(ConnectionError.ServerUnreachable)
    val resolved = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
    val ipv4 = resolved.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
    return when {
        ipv4 != null && isPrivateHostLiteral(ipv4) -> ManualServerResolution.Ready(server.copy(ip = ipv4))
        ipv4 == null && resolved.any { it is Inet6Address } -> ManualServerResolution.Failed(ConnectionError.Ipv6Unsupported)
        else -> ManualServerResolution.Failed(ConnectionError.ServerUnreachable)
    }
}

private fun isNumericIpv4Literal(host: String): Boolean =
    host.split('.').let { parts -> parts.size == IPV4_PART_COUNT && parts.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } } }

private const val IPV4_PART_COUNT = 4

private val SATELLITE_CAPABILITY_KEYS =
    setOf(
        "protocolVersion",
        "serverVersion",
        "maxControllers",
        "backend",
        "backends",
        "host",
        "motion",
        "controllerAudio",
    )

private fun HttpReply?.isOkSatelliteReply(): Boolean {
    val trusted = this != null && !unreachable && !pinMismatch
    return trusted && status == HttpURLConnection.HTTP_OK
}

internal fun isValidSatelliteCapabilitiesReply(
    reply: HttpReply?,
    json: Json,
): Boolean {
    val body = reply?.takeIf { it.isOkSatelliteReply() }?.body ?: return false
    val obj = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return false
    val hasKnownKey = obj.keys.any { it in SATELLITE_CAPABILITY_KEYS }
    val decoded = if (hasKnownKey) runCatching { json.decodeFromString(ServerCapabilitiesDto.serializer(), body) }.getOrNull() else null
    return decoded != null && decoded.protocolVersion > 0
}

internal fun isValidSatelliteCatalogReply(
    reply: HttpReply?,
    json: Json,
): Boolean {
    if (!reply.isOkSatelliteReply()) return false
    val body = reply?.body ?: return false
    val decoded = runCatching { json.decodeFromString(CatalogDto.serializer(), body) }.getOrNull()
    return decoded != null && decoded.controllerTypes.isNotEmpty()
}

internal suspend fun prepareRememberedAddressUpdate(
    connectionId: String,
    host: String,
    udpPort: Int,
    httpPort: Int,
    pairPort: Int,
    discoveryRepo: DiscoveryGateway,
    store: ConnectionStore,
    json: Json,
): ManualServerResolution {
    val existing =
        store.remembered().firstOrNull { it.id == connectionId }
            ?: return ManualServerResolution.Failed(ConnectionError.ServerUnreachable)
    val candidate = existing.toDiscovered().copy(ip = host, udpPort = udpPort, httpPort = httpPort, pairPort = pairPort)
    val resolved = resolveManualSatelliteServer(candidate)
    if (resolved is ManualServerResolution.Failed) return resolved
    val target = (resolved as ManualServerResolution.Ready).server
    val newId = satelliteConnectionIdFor(target)
    val collides =
        store.remembered().any { other ->
            other.id != connectionId && (other.id == newId || (other.ip == target.ip && other.udpPort == target.udpPort))
        }
    if (collides) return ManualServerResolution.Failed(ConnectionError.AddressAlreadyInUse)
    val probeErr = probeSatelliteAddressChange(existing, target, discoveryRepo, store, json)
    return if (probeErr != null) ManualServerResolution.Failed(probeErr) else ManualServerResolution.Ready(target)
}

internal suspend fun probeSatelliteAddressChange(
    existing: RememberedSatellite,
    target: DiscoveredServer,
    discoveryRepo: DiscoveryGateway,
    store: ConnectionStore,
    json: Json,
): ConnectionError? {
    if (store.hasPinConflict(existing.ip, target.ip)) {
        return ConnectionError.IdentityChanged
    }
    val expectedPin =
        store.satellitePins.pinnedFingerprint(existing.ip)
            ?: store.satellitePins.pinnedFingerprint(target.ip)
    val capReply = replyOrNull { discoveryRepo.probeServerCapabilities(target.ip, target.httpPort, expectedPin) }
    return when {
        capReply?.pinMismatch == true -> ConnectionError.IdentityChanged
        isValidSatelliteCapabilitiesReply(capReply, json) -> null
        capReply?.status == HttpURLConnection.HTTP_NOT_FOUND ->
            probeCatalogFallback(target, discoveryRepo, expectedPin, json)
        else -> ConnectionError.ServerUnreachable
    }
}

private suspend fun probeCatalogFallback(
    target: DiscoveredServer,
    discoveryRepo: DiscoveryGateway,
    expectedPin: String?,
    json: Json,
): ConnectionError? {
    val catReply = replyOrNull { discoveryRepo.probeCatalog(target.ip, target.httpPort, "en", etag = null, expectedPin) }
    return when {
        catReply?.pinMismatch == true -> ConnectionError.IdentityChanged
        isValidSatelliteCatalogReply(catReply, json) -> null
        else -> ConnectionError.ServerUnreachable
    }
}

internal fun precheckSatelliteAddressUpdate(
    store: ConnectionStore,
    connectionId: String,
    targetIp: String,
): ConnectionError? {
    val current = store.remembered().firstOrNull { it.id == connectionId } ?: return ConnectionError.ServerUnreachable
    return if (store.hasPinConflict(current.ip, targetIp)) ConnectionError.IdentityChanged else null
}

internal fun satelliteAddressUpdateError(result: SatelliteAddressUpdateResult): ConnectionError =
    when (result) {
        SatelliteAddressUpdateResult.PinMismatch -> ConnectionError.IdentityChanged
        SatelliteAddressUpdateResult.AddressCollision -> ConnectionError.AddressAlreadyInUse
        SatelliteAddressUpdateResult.NotFound,
        is SatelliteAddressUpdateResult.Updated,
        -> ConnectionError.ServerUnreachable
    }
