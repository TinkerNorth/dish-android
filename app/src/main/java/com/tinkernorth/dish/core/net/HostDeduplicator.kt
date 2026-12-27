// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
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

/** Parses a single `host[:port]` input (including bracketed IPv6 `[::1]:9443`). */
data class ParsedHostInput(
    val host: String,
    val explicitPort: Int?,
)

fun parseHostPortInput(raw: String): ParsedHostInput? {
    val cleaned =
        raw
            .trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .trim()
    return when {
        cleaned.isEmpty() -> null
        cleaned.startsWith("[") -> parseBracketedIpv6HostPort(cleaned)
        cleaned.count { it == ':' } == 1 -> parseSingleColonHostPort(cleaned)
        else -> ParsedHostInput(cleaned, null)
    }
}

private fun parseBracketedIpv6HostPort(cleaned: String): ParsedHostInput? {
    val close = cleaned.indexOf(']')
    val host = if (close > 1) cleaned.substring(1, close).trim() else ""
    val after = if (close > 1) cleaned.substring(close + 1) else ""
    val portValid = !after.startsWith(":") || after.substring(1).toIntOrNull()?.let { it in 1..65535 } == true
    val port = if (after.startsWith(":")) after.substring(1).toIntOrNull() else null
    return if (host.isNotEmpty() && portValid) ParsedHostInput(host, port) else null
}

private fun parseSingleColonHostPort(cleaned: String): ParsedHostInput? {
    val idx = cleaned.indexOf(':')
    val host = cleaned.substring(0, idx).trim()
    val port = cleaned.substring(idx + 1).toIntOrNull()?.takeIf { it in 1..65535 }
    return if (host.isNotEmpty() && port != null) ParsedHostInput(host, port) else null
}

/** True for RFC 1918 / link-local / loopback / CGNAT addresses that get the 800 ms LAN probe budget. */
fun isPrivateLanHost(host: String): Boolean {
    val h = host.trim().lowercase(Locale.ROOT)
    if (h == "localhost" || h.endsWith(".local")) return true
    val parts = h.split('.')
    val a = parts.getOrNull(0)?.toIntOrNull()
    val b = parts.getOrNull(1)?.toIntOrNull()
    return parts.size == 4 && a != null && b != null && isPrivateIpv4Prefix(a, b)
}

private fun isPrivateIpv4Prefix(
    a: Int,
    b: Int,
): Boolean =
    when (a) {
        10, 127 -> true
        172 -> b in 16..31
        192 -> b == 168
        169 -> b == 254
        100 -> b in 64..127
        else -> false
    }

private const val MAC_HEX_LENGTH = 12
private const val ALL_ZERO_MAC_HEX = "000000000000"
private const val BROADCAST_MAC_HEX = "FFFFFFFFFFFF"
