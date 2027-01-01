// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.NoOpCoreLogSink
import com.tinkernorth.dish.source.connection.moonlight.MoonlightHttp11Client
import com.tinkernorth.dish.source.connection.moonlight.MoonlightRtspClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies X-6: every LAN request (Satellite HTTPS, Moonlight HTTP/HTTPS, Moonlight RTSP) bypasses
 * the system [ProxySelector] via `Proxy.NO_PROXY`, while plain internet URL connections still honor
 * the system proxy.
 */
class DirectLanProxyTest {
    @Test
    fun `Satellite HTTPS, Moonlight HTTP and binary, and Moonlight RTSP never consult system ProxySelector`() {
        val accepted = AtomicInteger(0)
        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val worker =
            Thread(
                DirectLanTestResponder(server, accepted),
                "direct-lan-proxy-test-server",
            ).apply {
                isDaemon = true
                start()
            }
        val selector = RecordingFailingProxySelector()
        val previous = ProxySelector.getDefault()
        ProxySelector.setDefault(selector)
        try {
            val port = server.localPort

            // Satellite HTTPS client must bypass system proxy.
            val satClient = SatelliteHttpClient(EmptyHostPinStore(), NoOpCoreLogSink())
            satClient.getServerCapabilities("127.0.0.1", port)
            assertEquals("Satellite HTTPS must not consult ProxySelector", emptyList<URI>(), selector.selected.toList())

            // Moonlight HTTP/1.1 text and binary clients must bypass system proxy and reach the host directly.
            val mlClient = MoonlightHttp11Client(connectTimeoutMs = 1_500, defaultReadTimeoutMs = 1_500)
            val textReply = mlClient.get("http://127.0.0.1:$port/serverinfo")
            assertEquals("Moonlight HTTP must connect directly despite broken proxy", 200, textReply.status)
            assertEquals("Moonlight HTTP must not consult ProxySelector", emptyList<URI>(), selector.selected.toList())

            val binaryReply = mlClient.getBytes("http://127.0.0.1:$port/appasset", maxBodyBytes = 1024)
            assertEquals("Moonlight binary GET must connect directly despite broken proxy", 200, binaryReply.status)
            assertEquals("Moonlight binary GET must not consult ProxySelector", emptyList<URI>(), selector.selected.toList())

            // Moonlight RTSP client must bypass system proxy and reach the host directly.
            val rtsp = MoonlightRtspClient("127.0.0.1", port)
            rtsp.handshake(width = 1280, height = 720, fps = 60)
            assertEquals("Moonlight RTSP must not consult ProxySelector", emptyList<URI>(), selector.selected.toList())
            assertTrue("All four LAN probes must have reached the loopback host directly", accepted.get() >= 4)

            // Contrast: internet URLs (UpdateManifestGateway, HttpsControllerDbGateway) keep system proxy.
            val internetConn = URL("http", "127.0.0.1", port, "/manifest.json").openConnection()
            internetConn.connectTimeout = 500
            internetConn.readTimeout = 500
            try {
                internetConn.connect()
            } catch (_: IOException) {
                // Failing proxy is expected; we only verify ProxySelector was consulted.
            }
            assertTrue("Internet URL connections must still consult system ProxySelector", selector.selected.isNotEmpty())
        } finally {
            ProxySelector.setDefault(previous)
            try {
                server.close()
            } catch (_: IOException) {
                // Server already closed.
            }
            worker.join(1_000L)
        }
    }
}

private class DirectLanTestResponder(
    private val server: ServerSocket,
    private val accepted: AtomicInteger,
) : Runnable {
    override fun run() {
        while (!server.isClosed) {
            val socket =
                try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
            accepted.incrementAndGet()
            try {
                socket.soTimeout = 500
                val firstByte = runCatching { socket.getInputStream().read() }.getOrDefault(-1)
                if (firstByte == 'G'.code) {
                    val body = "OK"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    socket.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                    socket.getOutputStream().flush()
                }
            } catch (_: IOException) {
                // Non-HTTP/TLS probe or closed peer; accept count already recorded.
            } finally {
                try {
                    socket.close()
                } catch (_: IOException) {
                    // Socket already closed.
                }
            }
        }
    }
}

private class RecordingFailingProxySelector : ProxySelector() {
    val selected = CopyOnWriteArrayList<URI>()

    override fun select(uri: URI): List<Proxy> {
        selected.add(uri)
        val type = if (uri.scheme == "socket") Proxy.Type.SOCKS else Proxy.Type.HTTP
        return listOf(Proxy(type, InetSocketAddress("127.0.0.1", 1)))
    }

    override fun connectFailed(
        uri: URI?,
        sa: SocketAddress?,
        ioe: IOException?,
    ) = Unit
}

private class EmptyHostPinStore : HostPinStore {
    override fun pinnedFingerprint(hostId: String): String? = null

    override fun drops(hostId: String): Int = 0

    override fun settle(
        hostId: String,
        presented: String,
        unpinned: Unpinned,
        dropsAtStart: Int,
    ): TofuVerdict = TofuVerdict.MISMATCH
}
