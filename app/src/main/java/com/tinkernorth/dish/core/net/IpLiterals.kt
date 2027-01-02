// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

private const val IPV4_OCTETS = 4
private const val OCTET_MAX_DIGITS = 3
private const val OCTET_MAX = 255
private const val IPV6_GROUPS = 8
private const val HEXTET_MAX_DIGITS = 4
private const val HEX_RADIX = 16

// RFC 1918 private blocks, RFC 6598 CGNAT (Tailscale), plus the link-local and loopback blocks a
// LAN or mesh-VPN receiver may sit on.
private const val PRIVATE_10_FIRST_OCTET = 10
private const val CGNAT_100_FIRST_OCTET = 100
private val CGNAT_100_SECOND_OCTETS = 64..127
private const val PRIVATE_172_FIRST_OCTET = 172
private val PRIVATE_172_SECOND_OCTETS = 16..31
private const val PRIVATE_192_168_FIRST_OCTET = 192
private const val PRIVATE_192_168_SECOND_OCTET = 168
private const val LINK_LOCAL_FIRST_OCTET = 169
private const val LINK_LOCAL_SECOND_OCTET = 254
private const val LOOPBACK_FIRST_OCTET = 127

// fc00::/7 unique local, fe80::/10 link-local.
private const val IPV6_ULA_MASK = 0xFE00
private const val IPV6_ULA_PREFIX = 0xFC00
private const val IPV6_LINK_LOCAL_MASK = 0xFFC0
private const val IPV6_LINK_LOCAL_PREFIX = 0xFE80

/**
 * True only for a numeric IP literal in a private/local range, parsed without
 * DNS resolution. Hostnames, public IPs, and malformed literals all return
 * false. Intended to vet mDNS/broadcast-discovered addresses before a caller
 * opens a socket to them.
 */
fun isPrivateHostLiteral(host: String): Boolean {
    // IPv6 literals may arrive bracketed (e.g. from a URL authority).
    val candidate =
        if (host.startsWith("[") && host.endsWith("]")) {
            host.substring(1, host.length - 1)
        } else {
            host
        }
    parseIpv4Octets(candidate)?.let { return isPrivateIpv4(it) }
    ipv6Groups(candidate)?.let { return isPrivateIpv6(it) }
    return false
}

/**
 * True for any IPv6 literal, bracketed or not, with or without a zone index ("fe80::1%wlan0"),
 * including an IPv4-mapped one. The satellite is reachable over IPv4 only, so this names an
 * address it can never be reached at.
 */
fun isIpv6Literal(host: String): Boolean {
    val unbracketed = if (host.startsWith("[") && host.endsWith("]")) host.substring(1, host.length - 1) else host
    val pct = unbracketed.indexOf('%')
    val addr = if (pct < 0) unbracketed else unbracketed.substring(0, pct)
    val zoneOk =
        pct < 0 ||
            unbracketed.substring(pct + 1).let { zone ->
                zone.isNotEmpty() && zone.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-' }
            }
    return zoneOk && ipv6Groups(addr) != null
}

/** True for a canonical dotted-decimal IPv4 literal (no leading zeroes, each octet 0..255). */
fun isIpv4Literal(host: String): Boolean = parseIpv4Octets(host) != null

/** Brackets bare IPv6 literals for URI/URL authority slots; leaves IPv4, hostnames, and bracketed hosts untouched. */
fun urlHost(host: String): String = if (!host.startsWith("[") && isIpv6Literal(host)) "[$host]" else host

/** Parses a canonical dotted-decimal IPv4 literal into its 4 octets (0..255), or null. */
fun parseIpv4Octets(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != IPV4_OCTETS) return null
    val octets = IntArray(IPV4_OCTETS)
    for (i in 0 until IPV4_OCTETS) {
        val p = parts[i]
        val validLength = p.isNotEmpty() && p.length <= OCTET_MAX_DIGITS
        val hasLeadingZero = p.length > 1 && p[0] == '0'
        val validSyntax = validLength && !hasLeadingZero && p.all { it in '0'..'9' }
        val v = if (validSyntax) p.toIntOrNull() else null
        if (v == null || v > OCTET_MAX) return null
        octets[i] = v
    }
    return octets
}

private fun isPrivateIpv4(o: IntArray): Boolean =
    when {
        o[0] == PRIVATE_10_FIRST_OCTET -> true
        o[0] == CGNAT_100_FIRST_OCTET && o[1] in CGNAT_100_SECOND_OCTETS -> true
        o[0] == PRIVATE_172_FIRST_OCTET && o[1] in PRIVATE_172_SECOND_OCTETS -> true
        o[0] == PRIVATE_192_168_FIRST_OCTET && o[1] == PRIVATE_192_168_SECOND_OCTET -> true
        o[0] == LINK_LOCAL_FIRST_OCTET && o[1] == LINK_LOCAL_SECOND_OCTET -> true
        o[0] == LOOPBACK_FIRST_OCTET -> true
        else -> false
    }

// "::" stands for the run of zero groups that makes the address eight long, and for at least one
// of them; null means it stood for none, which is not a legal literal.
private fun expandGroups(
    head: List<Int>,
    tail: List<Int>,
    hasDoubleColon: Boolean,
): List<Int>? {
    val groups = ArrayList<Int>(IPV6_GROUPS)
    groups.addAll(head)
    if (hasDoubleColon) {
        val missing = IPV6_GROUPS - head.size - tail.size
        if (missing < 1) return null
        repeat(missing) { groups.add(0) }
    }
    groups.addAll(tail)
    return groups
}

private fun ipv6Groups(host: String): IntArray? {
    val doubleColon = host.indexOf("::")
    val hasSecondRun = doubleColon != -1 && host.indexOf("::", doubleColon + 1) != -1
    if (host.isEmpty() || host.contains('%') || hasSecondRun) return null
    val headStr = if (doubleColon == -1) host else host.substring(0, doubleColon)
    val tailStr = if (doubleColon == -1) "" else host.substring(doubleColon + 2)
    val head = splitHextets(headStr) ?: return null
    val tail = splitHextets(tailStr) ?: return null
    val groups = expandGroups(head, tail, doubleColon != -1)
    return if (groups != null && groups.size == IPV6_GROUPS) groups.toIntArray() else null
}

private fun splitHextets(fragment: String): List<Int>? {
    if (fragment.isEmpty()) return emptyList()
    val tokens = fragment.split(':')
    val groups = ArrayList<Int>(tokens.size + 1)
    for ((index, token) in tokens.withIndex()) {
        if (token.contains('.')) {
            val v4 = if (index == tokens.size - 1) parseIpv4Octets(token) else null
            if (v4 == null) return null
            groups.add((v4[0] shl Byte.SIZE_BITS) or v4[1])
            groups.add((v4[2] shl Byte.SIZE_BITS) or v4[3])
        } else {
            if (token.isEmpty() || token.length > HEXTET_MAX_DIGITS || !token.all { it.isHexDigit() }) return null
            groups.add(token.toInt(HEX_RADIX))
        }
    }
    return groups
}

private fun isPrivateIpv6(g: IntArray): Boolean {
    val isLoopback = g[0] == 0 && g[1] == 0 && g[2] == 0 && g[3] == 0 && g[4] == 0 && g[5] == 0 && g[6] == 0 && g[7] == 1
    val isUniqueLocal = (g[0] and IPV6_ULA_MASK) == IPV6_ULA_PREFIX
    val isLinkLocal = (g[0] and IPV6_LINK_LOCAL_MASK) == IPV6_LINK_LOCAL_PREFIX
    return isLoopback || isUniqueLocal || isLinkLocal
}
