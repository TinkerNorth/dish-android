// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.isIpv6Literal

private const val DEFAULT_SATELLITE_HTTPS_PORT = 9443
private const val DEFAULT_SATELLITE_UDP_PORT = 9876
private const val MIN_VALID_PORT = 1
private const val MAX_VALID_PORT = 65535

enum class HostPortProblem {
    HOST_MISSING,
    HOST_INVALID,
    PORT_INVALID,
}

data class ParsedHostPort(
    val host: String,
    val port: Int,
    val isIpv6: Boolean,
) {
    /** URL-safe host formatting (bracketed when IPv6). */
    val urlHost: String get() = if (isIpv6) "[$host]" else host
}

sealed interface HostPortResult {
    data class Accepted(
        val value: ParsedHostPort,
    ) : HostPortResult

    data class Rejected(
        val problem: HostPortProblem,
    ) : HostPortResult
}

data class ParsedSatelliteAddress(
    val host: String,
    val httpsPort: Int,
    val udpPort: Int,
    val isIpv6: Boolean,
)

sealed interface SatelliteAddressResult {
    data class Accepted(
        val value: ParsedSatelliteAddress,
    ) : SatelliteAddressResult

    data class Rejected(
        val hostProblem: HostPortProblem? = null,
        val udpPortInvalid: Boolean = false,
    ) : SatelliteAddressResult
}

/**
 * Unified single-field `host[:port]` parser (D-68).
 *
 * Accepts IPv4 literals, hostnames, bracketed IPv6 (`[fe80::1]`, `[fd00::1]:9443`), and bare IPv6
 * literals (`fd00::1`).
 */
fun parseHostPort(
    raw: String?,
    defaultPort: Int,
): HostPortResult {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return HostPortResult.Rejected(HostPortProblem.HOST_MISSING)
    return when {
        trimmed.startsWith('[') -> parseBracketedIpv6(trimmed, defaultPort)
        trimmed.count { it == ':' } > 1 -> parseBareIpv6(trimmed, defaultPort)
        ':' in trimmed -> parseHostColonPort(trimmed)
        else -> HostPortResult.Accepted(ParsedHostPort(trimmed, defaultPort, isIpv6 = false))
    }
}

fun parseSatelliteAddress(
    hostPortRaw: String?,
    udpPortRaw: String?,
    defaultHttpsPort: Int = DEFAULT_SATELLITE_HTTPS_PORT,
    defaultUdpPort: Int = DEFAULT_SATELLITE_UDP_PORT,
): SatelliteAddressResult {
    val hostResult = parseHostPort(hostPortRaw, defaultHttpsPort)
    val udpTrimmed = udpPortRaw?.trim().orEmpty()
    val udpPort = if (udpTrimmed.isEmpty()) defaultUdpPort else parseValidPort(udpTrimmed)
    val udpInvalid = udpPort == null
    if (hostResult is HostPortResult.Rejected || udpInvalid) {
        return SatelliteAddressResult.Rejected(
            hostProblem = (hostResult as? HostPortResult.Rejected)?.problem,
            udpPortInvalid = udpInvalid,
        )
    }
    val accepted = (hostResult as HostPortResult.Accepted).value
    return SatelliteAddressResult.Accepted(
        ParsedSatelliteAddress(
            host = accepted.host,
            httpsPort = accepted.port,
            udpPort = udpPort,
            isIpv6 = accepted.isIpv6,
        ),
    )
}

private fun parseBracketedIpv6(
    trimmed: String,
    defaultPort: Int,
): HostPortResult {
    val closeIdx = trimmed.indexOf(']')
    if (closeIdx <= 1) return HostPortResult.Rejected(HostPortProblem.HOST_INVALID)
    val inner = trimmed.substring(1, closeIdx).trim()
    if (!isIpv6Literal(inner)) return HostPortResult.Rejected(HostPortProblem.HOST_INVALID)
    val tail = trimmed.substring(closeIdx + 1).trim()
    return parseBracketTail(inner, tail, defaultPort)
}

private fun parseBracketTail(
    host: String,
    tail: String,
    defaultPort: Int,
): HostPortResult {
    if (tail.isEmpty()) return HostPortResult.Accepted(ParsedHostPort(host, defaultPort, isIpv6 = true))
    if (!tail.startsWith(':')) return HostPortResult.Rejected(HostPortProblem.HOST_INVALID)
    val port = parseValidPort(tail.substring(1))
    return if (port == null) {
        HostPortResult.Rejected(HostPortProblem.PORT_INVALID)
    } else {
        HostPortResult.Accepted(ParsedHostPort(host, port, isIpv6 = true))
    }
}

private fun parseBareIpv6(
    trimmed: String,
    defaultPort: Int,
): HostPortResult =
    if (isIpv6Literal(trimmed)) {
        HostPortResult.Accepted(ParsedHostPort(trimmed, defaultPort, isIpv6 = true))
    } else {
        HostPortResult.Rejected(HostPortProblem.HOST_INVALID)
    }

private fun parseHostColonPort(trimmed: String): HostPortResult {
    val host = trimmed.substringBefore(':').trim()
    val port = parseValidPort(trimmed.substringAfter(':'))
    return when {
        host.isEmpty() -> HostPortResult.Rejected(HostPortProblem.HOST_MISSING)
        port == null -> HostPortResult.Rejected(HostPortProblem.PORT_INVALID)
        else -> HostPortResult.Accepted(ParsedHostPort(host, port, isIpv6 = false))
    }
}

private fun parseValidPort(raw: String?): Int? {
    val parsed = raw?.trim()?.toIntOrNull() ?: return null
    return if (parsed in MIN_VALID_PORT..MAX_VALID_PORT) parsed else null
}
