// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import java.net.URI
import java.util.Locale

/**
 * Normalizes a MAC address to uppercase colon-separated `AA:BB:CC:DD:EE:FF`, or returns null if
 * the text is not a valid 6-octet IEEE 802 MAC address (also rejects all-zero / broadcast).
 */
fun normalizeMacAddress(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val hex = raw.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.uppercase(Locale.ROOT)
    if (hex.length != MAC_HEX_LENGTH) return null
    if (hex == ALL_ZERO_MAC_HEX || hex == BROADCAST_MAC_HEX) return null
    return hex.chunked(2).joinToString(":")
}

/**
 * One discovered or remembered endpoint for a PC across any protocol (`_satellite._udp`,
 * `_nvstream._tcp`, `_punktfunk._udp`).
 */
data class ProtocolHostCandidate(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val protocol: HostProtocolKind,
    val vendor: MoonlightVendor? = null,
    val macAddress: String? = null,
    val paired: Boolean = false,
)

/**
 * Deduplicated PC entry (D-98): one card per physical PC on the LAN, with its highest-priority
 * active protocol selected automatically and every alternate protocol available under
 * `Connection Detail › Advanced › Protocol`.
 */
data class DeduplicatedPcHost(
    val primary: ProtocolHostCandidate,
    val availableProtocols: List<ProtocolHostCandidate>,
    val macAddress: String?,
)

/**
 * Merges discovered/remembered records that share a normalized MAC address or LAN IPv4 address
 * into ONE PC card. Priority order (D-98):
 * 1. Already paired on this device
 * 2. Satellite
 * 3. Punktfunk
 * 4. Apollo / Vibepollo
 * 5. Sunshine / Wolf / generic Moonlight host
 *
 * A user's explicit per-PC protocol override ([preferredProtocolByHostKey]) takes precedence when
 * that protocol is present for the PC.
 */
fun deduplicateHostCandidates(
    candidates: List<ProtocolHostCandidate>,
    preferredProtocolByHostKey: Map<String, HostProtocolKind> = emptyMap(),
): List<DeduplicatedPcHost> {
    if (candidates.isEmpty()) return emptyList()
    val groups = ArrayList<MutableList<ProtocolHostCandidate>>()
    for (candidate in candidates) {
        val normMac = normalizeMacAddress(candidate.macAddress)
        val normIp = candidate.address.trim().lowercase(Locale.ROOT)
        val match =
            groups.firstOrNull { group ->
                group.any { existing ->
                    val existingMac = normalizeMacAddress(existing.macAddress)
                    val sameMac = normMac != null && existingMac != null && normMac == existingMac
                    val sameIp = normIp.isNotEmpty() && normIp == existing.address.trim().lowercase(Locale.ROOT)
                    sameMac || sameIp
                }
            }
        if (match != null) {
            // Keep one entry per protocol per PC, preferring the paired one.
            val existingIdx = match.indexOfFirst { it.protocol == candidate.protocol }
            if (existingIdx < 0) {
                match.add(candidate)
            } else if (candidate.paired && !match[existingIdx].paired) {
                match[existingIdx] = candidate
            }
        } else {
            groups.add(mutableListOf(candidate))
        }
    }
    return groups.map { group ->
        val mac = group.firstNotNullOfOrNull { normalizeMacAddress(it.macAddress) }
        val ip =
            group
                .first()
                .address
                .trim()
                .lowercase(Locale.ROOT)
        val preferred = preferredProtocolByHostKey[mac] ?: preferredProtocolByHostKey[ip]
        val sorted = group.sortedWith(CandidatePriorityComparator)
        val chosen =
            preferred
                ?.takeIf { it != HostProtocolKind.AUTO }
                ?.let { want -> sorted.firstOrNull { it.protocol == want } }
                ?: sorted.first()
        DeduplicatedPcHost(
            primary = chosen,
            availableProtocols = sorted,
            macAddress = mac,
        )
    }
}

private object CandidatePriorityComparator : Comparator<ProtocolHostCandidate> {
    override fun compare(
        a: ProtocolHostCandidate,
        b: ProtocolHostCandidate,
    ): Int {
        val pairedDiff = b.paired.compareTo(a.paired)
        if (pairedDiff != 0) return pairedDiff
        return candidatePriorityRank(a).compareTo(candidatePriorityRank(b))
    }
}

private fun candidatePriorityRank(c: ProtocolHostCandidate): Int =
    when (c.protocol) {
        HostProtocolKind.SATELLITE -> 0
        HostProtocolKind.PUNKTFUNK -> 1
        HostProtocolKind.SUNSHINE_APOLLO, HostProtocolKind.AUTO ->
            when (c.vendor) {
                MoonlightVendor.APOLLO, MoonlightVendor.VIBEPOLLO -> 2
                else -> 3
            }
    }

/** Parses a single `host[:port]` input (including bracketed or bare IPv6). */
data class ParsedHostInput(
    val host: String,
    val explicitPort: Int?,
    val isIpv6: Boolean = false,
)

enum class AuthorityParseError {
    HOST_MISSING,
    HOST_INVALID,
    PORT_INVALID,
}

sealed interface AuthorityParseResult {
    data class Accepted(
        val value: ParsedHostInput,
    ) : AuthorityParseResult

    data class Rejected(
        val error: AuthorityParseError,
    ) : AuthorityParseResult
}

/**
 * Canonical `host[:port]` parser using [java.net.URI] plus a bare-IPv6 pre-check.
 * Accepts IPv4 literals, hostnames, bracketed IPv6 (`[fe80::1]`, `[fd00::1]:9443`), and bare IPv6.
 */
fun parseAuthorityHostPort(raw: String?): AuthorityParseResult {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return AuthorityParseResult.Rejected(AuthorityParseError.HOST_MISSING)
    return when {
        trimmed.startsWith('[') -> parseBracketedAuthority(trimmed)
        isIpv6Literal(trimmed) -> AuthorityParseResult.Accepted(ParsedHostInput(trimmed, explicitPort = null, isIpv6 = true))
        trimmed.count { it == ':' } > 1 -> AuthorityParseResult.Rejected(AuthorityParseError.HOST_INVALID)
        ':' in trimmed -> parseHostColonPortAuthority(trimmed)
        else -> validateWithUri(trimmed, trimmed, port = null, isIpv6 = false)
    }
}

private fun parseBracketedAuthority(trimmed: String): AuthorityParseResult {
    val closeIdx = trimmed.indexOf(']')
    val host = if (closeIdx > 1) trimmed.substring(1, closeIdx).trim() else ""
    val tail = if (closeIdx > 1) trimmed.substring(closeIdx + 1).trim() else ""
    val pct = host.indexOf('%')
    val zoneOk =
        pct < 0 ||
            host.substring(pct + 1).let { z ->
                z.isNotEmpty() && z.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-' }
            }
    return when {
        closeIdx <= 1 || !isIpv6Literal(host) || !zoneOk -> AuthorityParseResult.Rejected(AuthorityParseError.HOST_INVALID)
        tail.isEmpty() -> AuthorityParseResult.Accepted(ParsedHostInput(host, explicitPort = null, isIpv6 = true))
        !tail.startsWith(':') -> AuthorityParseResult.Rejected(AuthorityParseError.HOST_INVALID)
        else -> {
            val portText = tail.substring(1).trim()
            val port = portText.toIntOrNull()?.takeIf { it in 1..MAX_TCP_PORT }
            if (port == null) {
                AuthorityParseResult.Rejected(AuthorityParseError.PORT_INVALID)
            } else {
                val bareIpv6 = host.substringBefore('%')
                val validated = validateWithUri("[$bareIpv6]:$port", bareIpv6, port, isIpv6 = true)
                if (validated is AuthorityParseResult.Accepted) {
                    AuthorityParseResult.Accepted(ParsedHostInput(host, explicitPort = port, isIpv6 = true))
                } else {
                    validated
                }
            }
        }
    }
}

private fun parseHostColonPortAuthority(trimmed: String): AuthorityParseResult {
    val host = trimmed.substringBefore(':').trim()
    val portText = trimmed.substringAfter(':').trim()
    val port = portText.toIntOrNull()?.takeIf { it in 1..MAX_TCP_PORT }
    return when {
        host.isEmpty() -> AuthorityParseResult.Rejected(AuthorityParseError.HOST_MISSING)
        port == null -> AuthorityParseResult.Rejected(AuthorityParseError.PORT_INVALID)
        else -> validateWithUri("$host:$port", host, port, isIpv6 = false)
    }
}

private fun validateWithUri(
    authority: String,
    host: String,
    port: Int?,
    isIpv6: Boolean,
): AuthorityParseResult {
    if (!isIpv6 && isDisallowedNonCanonicalHost(host)) {
        return AuthorityParseResult.Rejected(AuthorityParseError.HOST_INVALID)
    }
    val uri = runCatching { URI("http://$authority") }.getOrNull()
    val expectedHost = if (isIpv6) "[$host]" else host
    val cleanComponents =
        uri != null &&
            uri.rawPath.isNullOrEmpty() &&
            listOf(uri.rawUserInfo, uri.rawQuery, uri.rawFragment).all { it == null }
    val matchesAuthority = uri?.host == expectedHost && uri.port == (port ?: -1)
    return if (cleanComponents && matchesAuthority) {
        AuthorityParseResult.Accepted(ParsedHostInput(host, explicitPort = port, isIpv6 = isIpv6))
    } else {
        AuthorityParseResult.Rejected(AuthorityParseError.HOST_INVALID)
    }
}

private fun isDisallowedNonCanonicalHost(host: String): Boolean {
    if (host.endsWith('.')) return true
    if (isIpv4Literal(host)) return false
    val labels = host.split('.')
    val allNumericOrHex =
        labels.all { label ->
            label.isNotEmpty() &&
                (
                    label.all(Char::isDigit) ||
                        (
                            (label.startsWith("0x", ignoreCase = true)) &&
                                label.length > 2 &&
                                label.substring(2).all { it.isHexDigit() }
                        )
                )
        }
    return allNumericOrHex
}

fun parseHostPortInput(raw: String): ParsedHostInput? {
    val cleaned =
        raw
            .trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .trim()
    return (parseAuthorityHostPort(cleaned) as? AuthorityParseResult.Accepted)?.value
}

/** True for RFC 1918 / link-local / loopback / CGNAT / ULA addresses or local hostnames (800 ms LAN probe budget). */
fun isPrivateLanHost(host: String): Boolean {
    val h = host.trim().lowercase(Locale.ROOT)
    return h == "localhost" || h.endsWith(".local") || isPrivateHostLiteral(h)
}

private const val MAX_TCP_PORT = 65535
private const val MAC_HEX_LENGTH = 12
private const val ALL_ZERO_MAC_HEX = "000000000000"
private const val BROADCAST_MAC_HEX = "FFFFFFFFFFFF"
