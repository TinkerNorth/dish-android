// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.isIpv6Literal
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
    val trimmedHost = host?.trim().orEmpty()
    val https = parsePort(httpsPort)
    val udp = parsePort(udpPort)
    val hostMissing = trimmedHost.isEmpty()
    val hostIsIpv6 = isIpv6Literal(trimmedHost)
    val hostInvalid = hostMissing || hostIsIpv6
    val portsInvalid = https == null || udp == null
    if (hostInvalid || portsInvalid) {
        return TypedSatelliteResult.Rejected(
            hostMissing = hostMissing,
            httpsPortInvalid = https == null,
            udpPortInvalid = udp == null,
            hostIsIpv6 = hostIsIpv6,
        )
    }
    return TypedSatelliteResult.Accepted(TypedSatellite(trimmedHost, https, udp))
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

// A host alone, or a host and the port it listens on after one colon: the form every Moonlight client
// takes. Only an IPv6 address has more colons than that, and the URLs the host is asked through
// carry no brackets, so any of those is refused as one.
internal fun parseTypedMoonlightHost(text: String?): TypedMoonlightResult {
    val typed = text?.trim().orEmpty()
    val colons = typed.count { it == ':' }
    val isAnIpv6Attempt = typed.startsWith('[') || isIpv6Literal(typed) || colons > 1
    return when {
        typed.isEmpty() -> TypedMoonlightResult.Rejected(MoonlightAddressProblem.HOST_MISSING)
        isAnIpv6Attempt -> TypedMoonlightResult.Rejected(MoonlightAddressProblem.IPV6)
        colons == 0 -> TypedMoonlightResult.Accepted(TypedMoonlightHost(typed, MoonlightHost.DEFAULT_HTTP_PORT))
        else -> parseHostAndPort(typed)
    }
}

private fun parseHostAndPort(typed: String): TypedMoonlightResult {
    val host = typed.substringBefore(':').trim()
    val port = parsePort(typed.substringAfter(':'))
    return when {
        host.isEmpty() -> TypedMoonlightResult.Rejected(MoonlightAddressProblem.HOST_MISSING)
        port == null -> TypedMoonlightResult.Rejected(MoonlightAddressProblem.PORT_INVALID)
        else -> TypedMoonlightResult.Accepted(TypedMoonlightHost(host, port))
    }
}

internal fun parsePort(text: String?): Int? {
    val port = text?.trim()?.toIntOrNull() ?: return null
    return if (port in MIN_PORT..MAX_PORT) port else null
}

internal fun isValidPin(text: CharSequence?): Boolean = !text.isNullOrEmpty()
