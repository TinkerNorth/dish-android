// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost

private const val MIN_PORT = 1
private const val MAX_PORT = 65535

internal data class TypedSatellite(
    val host: String,
    val httpsPort: Int,
    val udpPort: Int,
)

// Every field is judged in the same pass rather than stopping at the first, so one attempt
// marks everything still to fix.
internal sealed interface TypedSatelliteResult {
    data class Accepted(
        val typed: TypedSatellite,
    ) : TypedSatelliteResult

    data class Rejected(
        val hostMissing: Boolean,
        val httpsPortInvalid: Boolean,
        val udpPortInvalid: Boolean,
        val hostIsIpv6: Boolean,
    ) : TypedSatelliteResult
}

internal fun parseTypedSatellite(
    host: String?,
    httpsPort: String?,
    udpPort: String?,
): TypedSatelliteResult {
    val parsedHost = parseHostPort(host, parsePort(httpsPort) ?: DEFAULT_HTTPS_PORT_FALLBACK)
    val https = parsePort(httpsPort)
    val udp = parsePort(udpPort)
    val hostMissing = host?.trim().isNullOrEmpty()
    val hostInvalid = parsedHost is HostPortResult.Rejected
    val portsInvalid = https == null || udp == null
    if (hostInvalid || portsInvalid) {
        return TypedSatelliteResult.Rejected(
            hostMissing = hostMissing || (parsedHost as? HostPortResult.Rejected)?.problem == HostPortProblem.HOST_MISSING,
            httpsPortInvalid = https == null || (parsedHost as? HostPortResult.Rejected)?.problem == HostPortProblem.PORT_INVALID,
            udpPortInvalid = udp == null,
            hostIsIpv6 = false,
        )
    }
    val accepted = (parsedHost as HostPortResult.Accepted).value
    val effectiveHttps = if (hostHasExplicitPort(host.orEmpty())) accepted.port else https
    return TypedSatelliteResult.Accepted(TypedSatellite(accepted.host, effectiveHttps, udp))
}

internal data class TypedMoonlightHost(
    val address: String,
    val httpPort: Int,
)

internal enum class MoonlightAddressProblem { HOST_MISSING, PORT_INVALID, IPV6 }

internal sealed interface TypedMoonlightResult {
    data class Accepted(
        val typed: TypedMoonlightHost,
    ) : TypedMoonlightResult

    data class Rejected(
        val problem: MoonlightAddressProblem,
    ) : TypedMoonlightResult
}

internal fun parseTypedMoonlightHost(text: String?): TypedMoonlightResult =
    when (val parsed = parseHostPort(text, MoonlightHost.DEFAULT_HTTP_PORT)) {
        is HostPortResult.Accepted ->
            TypedMoonlightResult.Accepted(TypedMoonlightHost(parsed.value.host, parsed.value.port))
        is HostPortResult.Rejected ->
            TypedMoonlightResult.Rejected(
                when (parsed.problem) {
                    HostPortProblem.HOST_MISSING -> MoonlightAddressProblem.HOST_MISSING
                    HostPortProblem.PORT_INVALID -> MoonlightAddressProblem.PORT_INVALID
                    HostPortProblem.HOST_INVALID -> MoonlightAddressProblem.IPV6
                },
            )
    }

private fun hostHasExplicitPort(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.startsWith('[')) {
        val close = trimmed.indexOf(']')
        return close > 0 && trimmed.substring(close + 1).trim().startsWith(':')
    }
    return trimmed.count { it == ':' } == 1
}

private const val DEFAULT_HTTPS_PORT_FALLBACK = 9443

internal fun parsePort(text: String?): Int? {
    val port = text?.trim()?.toIntOrNull() ?: return null
    return if (port in MIN_PORT..MAX_PORT) port else null
}

internal fun isValidPin(text: CharSequence?): Boolean = !text.isNullOrEmpty()
