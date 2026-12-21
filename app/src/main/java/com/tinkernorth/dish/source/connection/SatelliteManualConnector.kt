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

internal suspend fun probeSatelliteAddressChange(
    existing: RememberedSatellite,
    target: DiscoveredServer,
    discoveryRepo: DiscoveryGateway,
    store: ConnectionStore,
    json: Json,
): ConnectionError? {
    val targetIpChanged = target.ip != existing.ip
    val pinAtTargetBefore = store.satellitePins.pinnedFingerprint(target.ip)
    val otherUsesTargetIp = store.remembered().any { it.id != existing.id && it.ip == target.ip }
    val capReply = replyOrNull { discoveryRepo.serverCapabilities(target.ip, target.httpPort) }
    val validReply =
        when {
            capReply?.pinMismatch == true -> return ConnectionError.IdentityChanged
            isValidSatelliteCapabilitiesReply(capReply, json) -> true
            capReply?.status == HttpURLConnection.HTTP_NOT_FOUND -> {
                val catReply = replyOrNull { discoveryRepo.catalog(target.ip, target.httpPort, "en", etag = null) }
                if (catReply?.pinMismatch == true) return ConnectionError.IdentityChanged
                isValidSatelliteCatalogReply(catReply, json)
            }
            else -> false
        }
    val shouldForgetFreshProbePin = targetIpChanged && pinAtTargetBefore == null && !otherUsesTargetIp
    if (!validReply && shouldForgetFreshProbePin) {
        store.satellitePins.forget(target.ip)
    }
    return if (validReply) null else ConnectionError.ServerUnreachable
}
