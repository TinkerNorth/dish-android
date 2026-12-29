// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Drives [MoonlightRtspClient] against a loopback host that behaves the way a
 * real Moonlight host does: it answers exactly ONE message per TCP connection
 * and then hangs up, and it frames the DESCRIBE body by that hang-up rather than
 * with a Content-length.
 *
 * That is the whole point of the fixture. A client that keeps the socket for a
 * second message gets end-of-stream instead of a reply, which is exactly what
 * broke stream setup against a live Sunshine host: it answered OPTIONS, closed,
 * and never saw the DESCRIBE we wrote into the dead socket.
 */
class MoonlightRtspClientTest {
    private lateinit var host: RtspHost

    @After
    fun tearDown() {
        if (::host.isInitialized) host.close()
    }

    @Test
    fun `completes the handshake, one connection per message`() {
        host = RtspHost()

        val ports = MoonlightRtspClient("127.0.0.1", host.port).handshake(1280, 720, 30)

        assertEquals(MoonlightRtspClient.StreamPorts(47999, 47998, 48000, 4270471497L.toInt(), RtspHost.PING), ports)
        // Seven messages, seven connections, and the host read one request on
        // each. Reusing a connection would have stalled at the second message.
        assertEquals(
            listOf("OPTIONS", "DESCRIBE", "SETUP", "SETUP", "SETUP", "ANNOUNCE", "PLAY"),
            host.awaitCommands(EXPECTED_MESSAGES),
        )
        assertEquals(EXPECTED_MESSAGES, host.connections)
    }

    @Test
    fun `numbers CSeq across connections rather than restarting it`() {
        host = RtspHost()

        MoonlightRtspClient("127.0.0.1", host.port).handshake(1280, 720, 30)

        assertEquals((1..EXPECTED_MESSAGES).toList(), host.awaitCseqs(EXPECTED_MESSAGES))
    }

    @Test
    fun `gives up when the host refuses a step`() {
        host = RtspHost(refuse = "SETUP")

        assertNull(MoonlightRtspClient("127.0.0.1", host.port).handshake(1280, 720, 30))
        // Stopped at the refusal instead of carrying on with the rest.
        assertEquals(listOf("OPTIONS", "DESCRIBE", "SETUP"), host.awaitCommands(3))
    }

    @Test
    fun `gives up when the host hangs up without answering`() {
        host = RtspHost(silent = true)

        assertNull(MoonlightRtspClient("127.0.0.1", host.port).handshake(1280, 720, 30))
    }

    @Test
    fun `rejects oversized RTSP headers and unbounded bodies over 64 KiB`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val t =
                Thread {
                    server.accept().use { s ->
                        s.getOutputStream().write(("RTSP/1.0 200 OK\r\nX-Pad: " + "a".repeat(20_000) + "\r\n\r\n").toByteArray())
                    }
                }.apply { start() }
            assertNull(MoonlightRtspClient("127.0.0.1", server.localPort).handshake(1280, 720, 30))
            t.join(2_000)
        }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val t =
                Thread {
                    server.accept().use { s ->
                        s.getOutputStream().write(("RTSP/1.0 200 OK\r\nCSeq: 1\r\n\r\n" + "b".repeat(70_000)).toByteArray())
                    }
                }.apply { start() }
            assertNull(MoonlightRtspClient("127.0.0.1", server.localPort).handshake(1280, 720, 30))
            t.join(2_000)
        }
    }

    private companion object {
        const val EXPECTED_MESSAGES = 7
    }
}
