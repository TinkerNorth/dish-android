// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.UniversalHostProber
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult

private const val DEFAULT_SATELLITE_HTTP_PORT = 9443
private const val DEFAULT_SATELLITE_UDP_PORT = 9876

/**
 * Handles manual Satellite and Moonlight host probing, creation, remembered-address editing,
 * and prefill formatting on behalf of [ConnectionsViewModel].
 */
internal class ManualHostFormCoordinator(
    private val context: Context,
    private val hub: ConnectionCoordinator,
    private val hosts: ConnectionsHostSources,
) {
    suspend fun submitManualSatellite(
        address: ParsedSatelliteAddress,
        onPairingRequired: (DiscoveredServer) -> Unit,
        onPairMoonlight: (MoonlightHost) -> Unit,
    ): CustomConnectionSubmitResult {
        val isDefaultPorts =
            address.httpsPort == UniversalHostProber.DEFAULT_SATELLITE_PORT &&
                address.udpPort == DEFAULT_SATELLITE_UDP_PORT
        if (isDefaultPorts) {
            val probed = hosts.hostProber?.probe(address.host)
            if (probed != null && probed.protocol != HostProtocolKind.SATELLITE) {
                return submitManualMoonlight(
                    ParsedHostPort(probed.host, probed.port, isIpv6 = isIpv6Literal(probed.host)),
                    onPairMoonlight,
                )
            }
        }
        val server =
            DiscoveredServer(
                name = address.host,
                ip = address.host,
                udpPort = address.udpPort,
                pairPort = address.httpsPort,
                httpPort = address.httpsPort,
                source = DiscoverySource.MANUAL,
            )
        return when (val result = hosts.satellite.connectManual(server)) {
            is ManualSatelliteConnectResult.Connected -> CustomConnectionSubmitResult.Done
            is ManualSatelliteConnectResult.PairingRequired -> {
                onPairingRequired(result.server)
                CustomConnectionSubmitResult.Done
            }
            is ManualSatelliteConnectResult.Failed ->
                CustomConnectionSubmitResult.Error(
                    connectionErrorWords(result.error, ContextStringLookup(context)).body,
                )
        }
    }

    suspend fun submitManualMoonlight(
        hostPort: ParsedHostPort,
        onPairMoonlight: (MoonlightHost) -> Unit,
    ): CustomConnectionSubmitResult =
        when (val result = hosts.moonlight.probeAndAddManualHost(hostPort.host, hostPort.port)) {
            is MoonlightManualAddResult.Added -> {
                if (!result.alreadyPaired) onPairMoonlight(result.host)
                CustomConnectionSubmitResult.Done
            }
            is MoonlightManualAddResult.Failed ->
                CustomConnectionSubmitResult.Error(
                    moonlightErrorText(result.error, ContextStringLookup(context)),
                )
        }

    suspend fun updateRememberedSatelliteAddress(
        connectionId: String,
        address: ParsedSatelliteAddress,
        onHostIdChanged: (oldId: String, newId: String) -> Unit,
        onPairingRequired: (DiscoveredServer) -> Unit,
    ): CustomConnectionSubmitResult =
        when (
            val result =
                hosts.satellite.updateRememberedAddress(
                    connectionId = connectionId,
                    host = address.host,
                    udpPort = address.udpPort,
                    httpPort = address.httpsPort,
                    pairPort = address.httpsPort,
                    beforeReconnect = hub::retargetConnectionBindings,
                )
        ) {
            is ManualSatelliteConnectResult.Connected -> {
                if (result.connectionId != connectionId) onHostIdChanged(connectionId, result.connectionId)
                CustomConnectionSubmitResult.Done
            }
            is ManualSatelliteConnectResult.PairingRequired -> {
                val nextId = satelliteConnectionIdFor(result.server)
                if (nextId != connectionId) onHostIdChanged(connectionId, nextId)
                onPairingRequired(result.server)
                CustomConnectionSubmitResult.Done
            }
            is ManualSatelliteConnectResult.Failed ->
                CustomConnectionSubmitResult.Error(
                    connectionErrorWords(result.error, ContextStringLookup(context)).body,
                )
        }

    suspend fun updateRememberedMoonlightAddress(
        connectionId: String,
        hostPort: ParsedHostPort,
        onHostIdChanged: (oldId: String, newId: String) -> Unit,
        onPairMoonlight: (MoonlightHost) -> Unit,
    ): CustomConnectionSubmitResult =
        when (
            val result =
                hosts.moonlight.updateRememberedAddress(
                    oldHostId = connectionId,
                    address = hostPort.host,
                    httpPort = hostPort.port,
                    beforeRemoveOld = hub::retargetConnectionBindings,
                )
        ) {
            is MoonlightManualAddResult.Added -> {
                if (result.host.id != connectionId) onHostIdChanged(connectionId, result.host.id)
                if (!result.alreadyPaired) onPairMoonlight(result.host)
                CustomConnectionSubmitResult.Done
            }
            is MoonlightManualAddResult.Failed ->
                CustomConnectionSubmitResult.Error(
                    moonlightErrorText(result.error, ContextStringLookup(context)),
                )
        }

    fun rememberedSatelliteAddressPrefill(connectionId: String): Pair<String, String>? {
        val remembered = hosts.store.remembered().firstOrNull { it.id == connectionId } ?: return null
        return formatSatelliteAddressPrefill(remembered.ip, remembered.httpPort, remembered.udpPort)
    }

    fun rememberedMoonlightAddressPrefill(connectionId: String): String? {
        val host = hosts.moonlight.rememberedHost(connectionId) ?: return null
        return formatMoonlightAddressPrefill(host.address, host.httpPort)
    }
}

internal fun formatSatelliteAddressPrefill(
    ip: String,
    httpPort: Int,
    udpPort: Int,
): Pair<String, String> {
    val hostPort = if (httpPort > 0 && httpPort != DEFAULT_SATELLITE_HTTP_PORT) "$ip:$httpPort" else ip
    val udp = if (udpPort > 0 && udpPort != DEFAULT_SATELLITE_UDP_PORT) udpPort.toString() else ""
    return hostPort to udp
}

internal fun formatMoonlightAddressPrefill(
    address: String,
    httpPort: Int,
): String = if (httpPort > 0 && httpPort != MoonlightHost.DEFAULT_HTTP_PORT) "$address:$httpPort" else address
