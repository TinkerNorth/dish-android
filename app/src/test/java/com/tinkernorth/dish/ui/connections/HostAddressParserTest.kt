// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.isPrivateLanHost
import com.tinkernorth.dish.core.net.parseHostPortInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAddressParserTest {
    @Test
    fun `parses IPv4 hostnames and explicit ports`() {
        assertEquals(
            HostPortResult.Accepted(ParsedHostPort("192.168.1.20", 9443, isIpv6 = false)),
            parseHostPort(" 192.168.1.20 ", defaultPort = 9443),
        )
        assertEquals(
            HostPortResult.Accepted(ParsedHostPort("gaming.local", 8443, isIpv6 = false)),
            parseHostPort("gaming.local:8443", defaultPort = 9443),
        )
    }

    @Test
    fun `accepts bracketed IPv6 with and without port and bare IPv6 literals`() {
        val bracketedOnly = parseHostPort("[fe80::1]", defaultPort = 9443) as HostPortResult.Accepted
        assertEquals("fe80::1", bracketedOnly.value.host)
        assertEquals(9443, bracketedOnly.value.port)
        assertTrue(bracketedOnly.value.isIpv6)
        assertEquals("[fe80::1]", bracketedOnly.value.urlHost)

        val bracketedWithPort = parseHostPort("[fd00::42]:10443", defaultPort = 9443) as HostPortResult.Accepted
        assertEquals("fd00::42", bracketedWithPort.value.host)
        assertEquals(10443, bracketedWithPort.value.port)

        val bare = parseHostPort("fd00::99", defaultPort = 9443) as HostPortResult.Accepted
        assertEquals("fd00::99", bare.value.host)
        assertEquals(9443, bare.value.port)
    }

    @Test
    fun `rejects missing host malformed brackets and out-of-range ports`() {
        assertEquals(HostPortResult.Rejected(HostPortProblem.HOST_MISSING), parseHostPort("  ", 9443))
        assertEquals(HostPortResult.Rejected(HostPortProblem.HOST_INVALID), parseHostPort("[fe80::1", 9443))
        assertEquals(HostPortResult.Rejected(HostPortProblem.PORT_INVALID), parseHostPort("[fe80::1]:0", 9443))
        assertEquals(HostPortResult.Rejected(HostPortProblem.PORT_INVALID), parseHostPort("pc:70000", 9443))
    }

    @Test
    fun `either end of the port range is a port, and spaces around the colon belong to neither side`() {
        for ((typed, port) in listOf("pc:1" to 1, "pc:65535" to 65535, " pc : 48000 " to 48000)) {
            assertEquals(typed, HostPortResult.Accepted(ParsedHostPort("pc", port, isIpv6 = false)), parseHostPort(typed, 9443))
        }
    }

    @Test
    fun `a typed address is rejected for the part that is wrong`() {
        val problems =
            listOf(
                null to HostPortProblem.HOST_MISSING,
                ":48000" to HostPortProblem.HOST_MISSING,
                "fe80::1::47989" to HostPortProblem.HOST_INVALID,
                "pc:" to HostPortProblem.PORT_INVALID,
                "pc:sunshine" to HostPortProblem.PORT_INVALID,
                "pc:0" to HostPortProblem.PORT_INVALID,
                "pc:65536" to HostPortProblem.PORT_INVALID,
            )
        for ((typed, problem) in problems) assertEquals(typed, HostPortResult.Rejected(problem), parseHostPort(typed, 9443))
    }

    @Test
    fun `satellite parser supports optional custom UDP port`() {
        val defaultUdp = parseSatelliteAddress("[fd00::1]:9555", udpPortRaw = "") as SatelliteAddressResult.Accepted
        assertEquals("fd00::1", defaultUdp.value.host)
        assertEquals(9555, defaultUdp.value.httpsPort)
        assertEquals(9876, defaultUdp.value.udpPort)
        assertTrue(defaultUdp.value.isIpv6)

        val customUdp = parseSatelliteAddress("10.0.0.5", udpPortRaw = "9999") as SatelliteAddressResult.Accepted
        assertFalse(customUdp.value.isIpv6)
        assertEquals(9443, customUdp.value.httpsPort)
        assertEquals(9999, customUdp.value.udpPort)

        val badUdp = parseSatelliteAddress("10.0.0.5", udpPortRaw = "0") as SatelliteAddressResult.Rejected
        assertTrue(badUdp.udpPortInvalid)

        assertEquals(
            SatelliteAddressResult.Rejected(hostProblem = HostPortProblem.HOST_MISSING, udpPortInvalid = true),
            parseSatelliteAddress("", udpPortRaw = "nine"),
        )
    }

    @Test
    fun `unified host-port and LAN helpers reject malformed IPv4 octets and bracket garbage`() {
        assertFalse(isPrivateLanHost("10.0.999.999"))
        assertTrue(isPrivateLanHost("fd00::1"))
        assertTrue(isPrivateLanHost("192.168.1.5"))
        assertNull(parseHostPortInput("[::1]garbage"))
        assertNull(parseHostPortInput("evil.com@192.168.1.5:9443"))
        assertNull(parseHostPortInput("user@192.168.1.5"))
        assertNull(parseHostPortInput("foo bar"))
        assertEquals(HostPortResult.Rejected(HostPortProblem.HOST_INVALID), parseHostPort("evil.com@192.168.1.5:9443", 9443))
        assertEquals(HostPortResult.Rejected(HostPortProblem.HOST_INVALID), parseHostPort("foo bar", 9443))
        assertEquals("fd00::1", parseHostPortInput("fd00::1")?.host)
        assertEquals(9443, parseHostPortInput("[::1]:9443")?.explicitPort)
    }
}
