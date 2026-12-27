// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Result of a `< 800 ms` LAN (`2500 ms` WAN) parallel protocol auto-probe against a single
 * `host[:port]` input (D-98).
 */
data class ProbedHostResult(
    val host: String,
    val protocol: HostProtocolKind,
    val port: Int,
    val name: String,
    val vendor: MoonlightVendor? = null,
    val macAddress: String? = null,
    val allDetected: List<ProtocolHostCandidate> = emptyList(),
)

/** Pluggable probe endpoints so [UniversalHostProber] unit-tests deterministically with zero sockets. */
interface ProtocolProbeGateway {
    suspend fun probeSatellite(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate?

    suspend fun probeMoonlight(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate?

    suspend fun probePunktfunk(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate?
}

/**
 * Fires Satellite (9443 `/api/host`), GameStream/Sunshine/Apollo/Wolf (47989 `/serverinfo`), and
 * Punktfunk (47990) probes in parallel within an 800 ms LAN (2500 ms WAN) deadline.
 *
 * When the caller supplies an explicit port (e.g. `192.168.1.42:47989`) or an explicit protocol
 * override from `Advanced`, probes only that target without guessing.
 */
class UniversalHostProber(
    private val gateway: ProtocolProbeGateway,
) {
    suspend fun probe(
        rawInput: String,
        explicitProtocol: HostProtocolKind = HostProtocolKind.AUTO,
    ): ProbedHostResult? {
        val parsed = parseHostPortInput(rawInput) ?: return null
        val timeoutMs = if (isPrivateLanHost(parsed.host)) LAN_PROBE_TIMEOUT_MS else WAN_PROBE_TIMEOUT_MS
        val explicitPort = parsed.explicitPort
        return when {
            explicitProtocol != HostProtocolKind.AUTO ->
                probeSingle(parsed.host, explicitPort, explicitProtocol, timeoutMs)
                    ?.let { toResult(parsed.host, listOf(it)) }
            explicitPort != null -> probeExplicitPort(parsed.host, explicitPort, timeoutMs)
            else -> probeAllParallel(parsed.host, timeoutMs)
        }
    }

    private suspend fun probeAllParallel(
        host: String,
        timeoutMs: Int,
    ): ProbedHostResult? {
        val detected =
            coroutineScope {
                val satJob =
                    async {
                        withTimeoutOrNull(timeoutMs.toLong()) {
                            gateway.probeSatellite(host, DEFAULT_SATELLITE_PORT, timeoutMs)
                        }
                    }
                val mlJob =
                    async {
                        withTimeoutOrNull(timeoutMs.toLong()) {
                            gateway.probeMoonlight(host, DEFAULT_GAMESTREAM_PORT, timeoutMs)
                        }
                    }
                val pfJob =
                    async {
                        withTimeoutOrNull(timeoutMs.toLong()) {
                            gateway.probePunktfunk(host, DEFAULT_PUNKTFUNK_PORT, timeoutMs)
                        }
                    }
                listOfNotNull(satJob.await(), mlJob.await(), pfJob.await())
            }
        return toResult(host, detected)
    }

    private suspend fun probeExplicitPort(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProbedHostResult? {
        val inferred =
            when (port) {
                DEFAULT_SATELLITE_PORT -> HostProtocolKind.SATELLITE
                DEFAULT_GAMESTREAM_PORT -> HostProtocolKind.SUNSHINE_APOLLO
                DEFAULT_PUNKTFUNK_PORT -> HostProtocolKind.PUNKTFUNK
                else -> null
            }
        if (inferred != null) {
            val hit = probeSingle(host, port, inferred, timeoutMs)
            if (hit != null) return toResult(host, listOf(hit))
        }
        val detected =
            coroutineScope {
                val sat = async { withTimeoutOrNull(timeoutMs.toLong()) { gateway.probeSatellite(host, port, timeoutMs) } }
                val ml = async { withTimeoutOrNull(timeoutMs.toLong()) { gateway.probeMoonlight(host, port, timeoutMs) } }
                listOfNotNull(sat.await(), ml.await())
            }
        return toResult(host, detected)
    }

    private suspend fun probeSingle(
        host: String,
        explicitPort: Int?,
        protocol: HostProtocolKind,
        timeoutMs: Int,
    ): ProtocolHostCandidate? =
        withTimeoutOrNull(timeoutMs.toLong()) {
            when (protocol) {
                HostProtocolKind.SATELLITE -> gateway.probeSatellite(host, explicitPort ?: DEFAULT_SATELLITE_PORT, timeoutMs)
                HostProtocolKind.SUNSHINE_APOLLO, HostProtocolKind.AUTO ->
                    gateway.probeMoonlight(host, explicitPort ?: DEFAULT_GAMESTREAM_PORT, timeoutMs)
                HostProtocolKind.PUNKTFUNK -> gateway.probePunktfunk(host, explicitPort ?: DEFAULT_PUNKTFUNK_PORT, timeoutMs)
            }
        }

    private fun toResult(
        host: String,
        detected: List<ProtocolHostCandidate>,
    ): ProbedHostResult? {
        if (detected.isEmpty()) return null
        val merged = deduplicateHostCandidates(detected).firstOrNull() ?: return null
        val primary = merged.primary
        return ProbedHostResult(
            host = host,
            protocol = primary.protocol,
            port = primary.port,
            name = primary.name.ifBlank { host },
            vendor = primary.vendor,
            macAddress = merged.macAddress,
            allDetected = merged.availableProtocols,
        )
    }

    companion object {
        const val LAN_PROBE_TIMEOUT_MS = 800
        const val WAN_PROBE_TIMEOUT_MS = 2_500
        const val DEFAULT_SATELLITE_PORT = 9443
        const val DEFAULT_GAMESTREAM_PORT = 47989
        const val DEFAULT_PUNKTFUNK_PORT = 47990
    }
}
