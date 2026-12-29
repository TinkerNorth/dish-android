// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.AuthorityParseError
import com.tinkernorth.dish.core.net.AuthorityParseResult
import com.tinkernorth.dish.core.net.parseAuthorityHostPort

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
 * Unified single-field `host[:port]` parser (D-68), delegating to [parseAuthorityHostPort].
 */
fun parseHostPort(
    raw: String?,
    defaultPort: Int,
): HostPortResult =
    when (val parsed = parseAuthorityHostPort(raw)) {
        is AuthorityParseResult.Accepted ->
            HostPortResult.Accepted(
                ParsedHostPort(
                    host = parsed.value.host,
                    port = parsed.value.explicitPort ?: defaultPort,
                    isIpv6 = parsed.value.isIpv6,
                ),
            )
        is AuthorityParseResult.Rejected ->
            HostPortResult.Rejected(
                when (parsed.error) {
                    AuthorityParseError.HOST_MISSING -> HostPortProblem.HOST_MISSING
                    AuthorityParseError.HOST_INVALID -> HostPortProblem.HOST_INVALID
                    AuthorityParseError.PORT_INVALID -> HostPortProblem.PORT_INVALID
                },
            )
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

private fun parseValidPort(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it in MIN_VALID_PORT..MAX_VALID_PORT }
