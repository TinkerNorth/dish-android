// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.ServerCapabilitiesDto
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.ProbedHostResult
import com.tinkernorth.dish.core.net.ProtocolHostCandidate
import com.tinkernorth.dish.core.net.ProtocolProbeGateway
import com.tinkernorth.dish.core.net.UniversalHostProber
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.core.net.moonlight.parseServerInfo
import com.tinkernorth.dish.core.net.moonlight.serverInfoHttp
import com.tinkernorth.dish.core.net.normalizeMacAddress
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.connection.moonlight.MoonlightHttpGateway
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production Android implementation of [ProtocolProbeGateway] (D-98), wiring Satellite
 * (`/api/server/capabilities`), Moonlight/Sunshine/Apollo/Wolf (`/serverinfo`), and Punktfunk
 * (`47990 /serverinfo`) probes into [UniversalHostProber].
 */
@Singleton
class AndroidProtocolProbeGateway
    @Inject
    constructor(
        private val discoveryGateway: DiscoveryGateway,
        private val moonlightGateway: MoonlightHttpGateway,
        private val json: Json,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ProtocolProbeGateway {
        override suspend fun probeSatellite(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate? =
            withContext(ioDispatcher) {
                val reply = runCatching { discoveryGateway.probeServerCapabilities(host, port) }.getOrNull() ?: return@withContext null
                if (reply.status !in 200..299 || reply.body.isBlank()) return@withContext null
                val caps = runCatching { json.decodeFromString(ServerCapabilitiesDto.serializer(), reply.body) }.getOrNull()
                if (caps == null || caps.protocolVersion <= 0) return@withContext null
                ProtocolHostCandidate(
                    id = "${SatelliteConnection.ID_PREFIX}$host:$port",
                    name = host,
                    address = host,
                    port = port,
                    protocol = HostProtocolKind.SATELLITE,
                )
            }

        override suspend fun probeMoonlight(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate? =
            probeGameStreamHost(
                host = host,
                port = port,
                timeoutMs = timeoutMs,
                protocol = HostProtocolKind.SUNSHINE_APOLLO,
                overrideVendor = null,
            )

        override suspend fun probePunktfunk(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate? =
            probeGameStreamHost(
                host = host,
                port = port,
                timeoutMs = timeoutMs,
                protocol = HostProtocolKind.PUNKTFUNK,
                overrideVendor = MoonlightVendor.PUNKTFUNK,
            )

        private suspend fun probeGameStreamHost(
            host: String,
            port: Int,
            timeoutMs: Int,
            protocol: HostProtocolKind,
            overrideVendor: MoonlightVendor?,
        ): ProtocolHostCandidate? =
            withContext(ioDispatcher) {
                val url = serverInfoHttp(host, port, PROBE_UNIQUE_ID)
                val reply = runCatching { moonlightGateway.getHttp(url, readTimeoutMs = timeoutMs) }.getOrNull()
                if (reply == null || !reply.ok || reply.body.isBlank()) return@withContext null
                val info = parseServerInfo(reply.body) ?: return@withContext null
                ProtocolHostCandidate(
                    id = moonlightHostIdFor(host, port),
                    name = info.hostname.ifBlank { host },
                    address = host,
                    port = port,
                    protocol = protocol,
                    vendor = overrideVendor ?: info.vendor,
                    macAddress = normalizeMacAddress(info.mac),
                )
            }

        private companion object {
            const val PROBE_UNIQUE_ID = "0123456789ABCDEF"
        }
    }

/**
 * Process-scoped service running [UniversalHostProber] and auto-learning discovered MAC addresses
 * into [RememberedMacStore] for Wake-on-LAN (D-98 / D-101).
 */
@Singleton
class UniversalHostProbeService
    @Inject
    constructor(
        gateway: AndroidProtocolProbeGateway,
        private val rememberedMacs: RememberedMacStore,
    ) {
        private val prober = UniversalHostProber(gateway)

        suspend fun probe(
            rawInput: String,
            explicitProtocol: HostProtocolKind = HostProtocolKind.AUTO,
        ): ProbedHostResult? {
            val result = prober.probe(rawInput, explicitProtocol) ?: return null
            val mac = result.macAddress
            if (!mac.isNullOrBlank()) {
                for (candidate in result.allDetected) {
                    rememberedMacs.learnMac(candidate.id, mac)
                }
            }
            return result
        }
    }
