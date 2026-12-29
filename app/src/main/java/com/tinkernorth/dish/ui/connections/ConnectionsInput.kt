// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.AuthorityParseError
import com.tinkernorth.dish.core.net.AuthorityParseResult
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.parseAuthorityHostPort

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
    val parsedHost = parseAuthorityHostPort(host)
    val https = parsePort(httpsPort)
    val udp = parsePort(udpPort)
    val hostMissing = host?.trim().isNullOrEmpty()
    val rejected = parsedHost as? AuthorityParseResult.Rejected
    if (rejected != null || https == null || udp == null) {
        return TypedSatelliteResult.Rejected(
            hostMissing = hostMissing || rejected?.error == AuthorityParseError.HOST_MISSING,
            httpsPortInvalid = https == null || rejected?.error == AuthorityParseError.PORT_INVALID,
            udpPortInvalid = udp == null,
            hostIsIpv6 = false,
        )
    }
    val accepted = (parsedHost as AuthorityParseResult.Accepted).value
    val effectiveHttps = accepted.explicitPort ?: https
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

internal fun parsePort(text: String?): Int? {
    val port = text?.trim()?.toIntOrNull() ?: return null
    return if (port in MIN_PORT..MAX_PORT) port else null
}

internal fun isValidPin(text: CharSequence?): Boolean = !text.isNullOrEmpty()
