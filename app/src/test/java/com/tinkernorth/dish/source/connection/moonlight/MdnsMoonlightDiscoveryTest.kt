// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MdnsMoonlightDiscoveryTest {
    @Test
    fun `builds a host from an mDNS service with a uniqueid TXT record`() {
        val host =
            mdnsServiceToHost(
                serviceName = "living-room",
                hostAddress = "192.168.1.7",
                port = MoonlightHost.DEFAULT_HTTP_PORT,
                txt = mapOf("uniqueid" to "deadbeef".toByteArray()),
            )!!
        assertEquals("living-room", host.name)
        assertEquals("192.168.1.7", host.address)
        assertEquals("deadbeef", host.uniqueId)
    }

    @Test
    fun `falls back to the address as the name when the service name is empty`() {
        val host = mdnsServiceToHost("", "10.0.0.3", MoonlightHost.DEFAULT_HTTP_PORT, emptyMap())!!
        assertEquals("10.0.0.3", host.name)
        assertEquals("", host.uniqueId)
    }

    @Test
    fun `a service with no address resolves to null`() {
        assertNull(mdnsServiceToHost("name", null, MoonlightHost.DEFAULT_HTTP_PORT, emptyMap()))
    }

    // Sunshine advertises its HTTP server, so the service's port is the one every request starts on.
    @Test
    fun `the port a service advertises is the host's HTTP port`() {
        val host = mdnsServiceToHost("den", "192.168.1.8", MOVED_PORT, emptyMap())!!
        assertEquals(MOVED_PORT, host.httpPort)
        assertEquals("moonlight:192.168.1.8:$MOVED_PORT", host.id)
    }

    @Test
    fun `a service that resolved with no port keeps the default port`() {
        val host = mdnsServiceToHost("den", "192.168.1.8", NO_PORT, emptyMap())!!
        assertEquals(MoonlightHost.DEFAULT_HTTP_PORT, host.httpPort)
    }

    @Test
    fun `a service on a port beyond the range keeps the default port`() {
        val host = mdnsServiceToHost("den", "192.168.1.8", BEYOND_PORTS, emptyMap())!!
        assertEquals(MoonlightHost.DEFAULT_HTTP_PORT, host.httpPort)
    }

    private companion object {
        const val MOVED_PORT = 48000
        const val NO_PORT = 0
        const val BEYOND_PORTS = 65536
    }
}
