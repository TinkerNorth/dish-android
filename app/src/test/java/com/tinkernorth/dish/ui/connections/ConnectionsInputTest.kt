// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsInputTest {
    @Test
    fun `a typed IPv6 host is rejected as one before anything dials it`() {
        val result = parseTypedSatellite(host = " fd00::5 ", httpsPort = "9443", udpPort = "9876")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = false,
                httpsPortInvalid = false,
                udpPortInvalid = false,
                hostIsIpv6 = true,
            ),
            result,
        )
    }

    @Test
    fun `a typed bracketed IPv6 host with a bad port is rejected on both counts`() {
        val result = parseTypedSatellite(host = "[fe80::1]", httpsPort = "0", udpPort = "9876")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = false,
                httpsPortInvalid = true,
                udpPortInvalid = false,
                hostIsIpv6 = true,
            ),
            result,
        )
    }

    @Test
    fun `a typed host with two valid ports is accepted with its host trimmed`() {
        val result = parseTypedSatellite(host = " 10.0.0.9 ", httpsPort = "9443", udpPort = "9876")
        assertEquals(TypedSatelliteResult.Accepted(TypedSatellite("10.0.0.9", 9443, 9876)), result)
    }

    @Test
    fun `a blank host is rejected`() {
        val result = parseTypedSatellite(host = "   ", httpsPort = "9443", udpPort = "9876")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = true,
                httpsPortInvalid = false,
                udpPortInvalid = false,
                hostIsIpv6 = false,
            ),
            result,
        )
    }

    @Test
    fun `a missing host is rejected the same way`() {
        val result = parseTypedSatellite(host = null, httpsPort = "9443", udpPort = "9876")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = true,
                httpsPortInvalid = false,
                udpPortInvalid = false,
                hostIsIpv6 = false,
            ),
            result,
        )
    }

    @Test
    fun `a port that is not a number is rejected`() {
        val result = parseTypedSatellite(host = "pc", httpsPort = "nine", udpPort = "9876")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = false,
                httpsPortInvalid = true,
                udpPortInvalid = false,
                hostIsIpv6 = false,
            ),
            result,
        )
    }

    @Test
    fun `a port outside the range is rejected`() {
        val result = parseTypedSatellite(host = "pc", httpsPort = "9443", udpPort = "65536")
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = false,
                httpsPortInvalid = false,
                udpPortInvalid = true,
                hostIsIpv6 = false,
            ),
            result,
        )
    }

    @Test
    fun `every field is marked in the same pass`() {
        val result = parseTypedSatellite(host = "", httpsPort = "0", udpPort = null)
        assertEquals(
            TypedSatelliteResult.Rejected(
                hostMissing = true,
                httpsPortInvalid = true,
                udpPortInvalid = true,
                hostIsIpv6 = false,
            ),
            result,
        )
    }

    @Test
    fun `both ends of the port range are accepted`() {
        assertEquals(1, parsePort("1"))
        assertEquals(65535, parsePort(" 65535 "))
    }

    @Test
    fun `a port of zero or above the range is refused`() {
        assertNull(parsePort("0"))
        assertNull(parsePort("65536"))
    }

    @Test
    fun `a missing or unparseable port is refused`() {
        assertNull(parsePort(null))
        assertNull(parsePort(""))
        assertNull(parsePort("9443a"))
    }

    @Test
    fun `a typed Moonlight host with no port is on the default port, trimmed`() {
        val result = parseTypedMoonlightHost(" 192.168.1.100 ")
        assertEquals(TypedMoonlightResult.Accepted(TypedMoonlightHost("192.168.1.100", DEFAULT_PORT)), result)
    }

    @Test
    fun `a typed Moonlight host with a port is on that port`() {
        val result = parseTypedMoonlightHost("192.168.1.100:48000")
        assertEquals(TypedMoonlightResult.Accepted(TypedMoonlightHost("192.168.1.100", OTHER_PORT)), result)
    }

    @Test
    fun `a host name keeps its name beside its port`() {
        val result = parseTypedMoonlightHost("gaming-pc.local:48010")
        assertEquals(TypedMoonlightResult.Accepted(TypedMoonlightHost("gaming-pc.local", NAMED_HOST_PORT)), result)
    }

    @Test
    fun `spaces around the colon are not part of the host or the port`() {
        val result = parseTypedMoonlightHost(" pc : 48000 ")
        assertEquals(TypedMoonlightResult.Accepted(TypedMoonlightHost("pc", OTHER_PORT)), result)
    }

    @Test
    fun `both ends of the port range are accepted after a host`() {
        assertEquals(
            TypedMoonlightResult.Accepted(TypedMoonlightHost("pc", 1)),
            parseTypedMoonlightHost("pc:1"),
        )
        assertEquals(
            TypedMoonlightResult.Accepted(TypedMoonlightHost("pc", MAX_PORT)),
            parseTypedMoonlightHost("pc:65535"),
        )
    }

    @Test
    fun `a blank or missing Moonlight host is rejected as missing`() {
        val missing = TypedMoonlightResult.Rejected(MoonlightAddressProblem.HOST_MISSING)
        assertEquals(missing, parseTypedMoonlightHost("   "))
        assertEquals(missing, parseTypedMoonlightHost(null))
    }

    @Test
    fun `a port with nothing before the colon is rejected as a missing host`() {
        val result = parseTypedMoonlightHost(":48000")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.HOST_MISSING), result)
    }

    @Test
    fun `a colon with no port after it is rejected as a bad port`() {
        val result = parseTypedMoonlightHost("pc:")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.PORT_INVALID), result)
    }

    @Test
    fun `a port that is not a number is rejected as a bad port`() {
        val result = parseTypedMoonlightHost("pc:sunshine")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.PORT_INVALID), result)
    }

    @Test
    fun `a port of zero or above the range is rejected as a bad port`() {
        val badPort = TypedMoonlightResult.Rejected(MoonlightAddressProblem.PORT_INVALID)
        assertEquals(badPort, parseTypedMoonlightHost("pc:0"))
        assertEquals(badPort, parseTypedMoonlightHost("pc:65536"))
    }

    @Test
    fun `an IPv6 Moonlight host is rejected as one`() {
        val result = parseTypedMoonlightHost(" fd00::5 ")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.IPV6), result)
    }

    @Test
    fun `a bracketed IPv6 Moonlight host with a port is rejected as IPv6`() {
        val result = parseTypedMoonlightHost("[fe80::1]:47989")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.IPV6), result)
    }

    // Only an IPv6 address has more than one colon, so one that is not a valid address is still
    // an attempt at one, and a port tacked on without brackets is the usual way it goes wrong.
    @Test
    fun `an address with more than one colon is rejected as IPv6`() {
        val result = parseTypedMoonlightHost("fe80::1:47989")
        assertEquals(TypedMoonlightResult.Rejected(MoonlightAddressProblem.IPV6), result)
    }

    @Test
    fun `an empty pin is refused`() {
        assertFalse(isValidPin(""))
        assertFalse(isValidPin(null))
    }

    @Test
    fun `a typed pin is accepted`() {
        assertTrue(isValidPin("1234"))
    }

    private companion object {
        const val DEFAULT_PORT = 47989
        const val OTHER_PORT = 48000
        const val NAMED_HOST_PORT = 48010
        const val MAX_PORT = 65535
    }
}
