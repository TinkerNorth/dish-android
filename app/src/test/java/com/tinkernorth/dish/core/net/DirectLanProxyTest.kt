// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.NoOpCoreLogSink
import com.tinkernorth.dish.source.connection.moonlight.MoonlightHttp11Client
import com.tinkernorth.dish.source.connection.moonlight.MoonlightRtspClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.URI
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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

    @Test
    fun `closing DirectLanSslSocketFactory socket during stalled TCP connect aborts immediately and throws SocketException`() {
        val delegate = SSLContext.getDefault().socketFactory
        val blockingRaw = BlockingConnectSocket()
        val factory = directLanSslSocketFactory(delegate) { blockingRaw }
        val socket = factory.createSocket() as SSLSocket

        // Pre-connect supported/enabled protocols must reflect delegate, not emptyArray().
        assertTrue("supportedProtocols must be populated before connect", socket.supportedProtocols.isNotEmpty())
        assertTrue("enabledProtocols must be populated before connect", socket.enabledProtocols.isNotEmpty())

        val connectError = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val dialer =
            Thread(
                {
                    try {
                        socket.connect(InetSocketAddress("127.0.0.1", 47_990), 30_000)
                    } catch (e: Throwable) {
                        connectError.set(e)
                    } finally {
                        done.countDown()
                    }
                },
                "stalled-connect-test",
            ).apply {
                isDaemon = true
                start()
            }

        assertTrue("connect entered raw.connect()", blockingRaw.connectEntered.await(5, TimeUnit.SECONDS))
        socket.close()
        assertTrue("close() must unblock stalled connect immediately", done.await(5, TimeUnit.SECONDS))
        assertTrue("raw socket must be closed by close()", blockingRaw.rawClosed.get())
        assertTrue("connect() must fail with SocketException on close()", connectError.get() is SocketException)
        dialer.join(1_000L)
    }

    @Test
    fun `closing socket after raw connect finishes but before upgrade completes still throws SocketException and closes raw`() {
        val base = SSLContext.getDefault().socketFactory
        val closedDuringUpgrade = AtomicBoolean(false)
        val targetSocketRef = AtomicReference<SSLSocket?>()
        val raw = Socket(Proxy.NO_PROXY)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        try {
            val racingDelegate =
                ClosingDuringUpgradeSocketFactory(base) {
                    // Simulate close() racing right after createSocket() before connect() returns.
                    targetSocketRef.get()?.close()
                    closedDuringUpgrade.set(true)
                }
            val factory = directLanSslSocketFactory(racingDelegate) { raw }
            val sslSocket = factory.createSocket() as SSLSocket
            targetSocketRef.set(sslSocket)

            var caught: Throwable? = null
            try {
                sslSocket.connect(InetSocketAddress("127.0.0.1", server.localPort), 2_000)
            } catch (e: SocketException) {
                caught = e
            }
            assertTrue(closedDuringUpgrade.get())
            assertNotNull("connect() must throw SocketException rather than returning normally after close()", caught)
            assertTrue("raw socket must be closed on post-connect close abort", raw.isClosed)
            assertTrue(sslSocket.isClosed)
        } finally {
            server.close()
        }
    }

    @Test
    fun `DirectLanSslSocketFactory delegates Socket options, endpoints, and TLS option order across connect`() {
        val delegate = SSLContext.getDefault().socketFactory
        val factory = directLanSslSocketFactory(delegate)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val socket = factory.createSocket() as SSLSocket
        try {
            // Apply SSLParameters first, then override enabledProtocols — order must be preserved on upgrade.
            val params = SSLParameters().apply { protocols = arrayOf("TLSv1.2") }
            val chosenProtocols = arrayOf("TLSv1.3")
            socket.sslParameters = params
            socket.enabledProtocols = chosenProtocols
            socket.soTimeout = 1_234
            socket.tcpNoDelay = true
            socket.keepAlive = true
            assertEquals(1_234, socket.soTimeout)
            assertTrue(socket.tcpNoDelay)
            assertTrue(socket.keepAlive)

            socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), 2_000)

            assertTrue(socket.isConnected)
            assertTrue(socket.isBound)
            assertEquals(server.localPort, socket.port)
            assertEquals(InetAddress.getLoopbackAddress(), socket.inetAddress)
            assertTrue(socket.localPort > 0)
            assertNotNull(socket.localSocketAddress)
            assertNotNull(socket.remoteSocketAddress)
            assertEquals(1_234, socket.soTimeout)
            assertTrue(socket.tcpNoDelay)
            assertTrue(socket.keepAlive)
            assertArrayEquals(chosenProtocols, socket.enabledProtocols)
            assertFalse(socket.isInputShutdown)
            assertFalse(socket.isOutputShutdown)
        } finally {
            socket.close()
            server.close()
        }
    }

    @Test
    fun `DirectLanSslSocketFactory supports all direct createSocket overloads`() {
        val delegate = SSLContext.getDefault().socketFactory
        val factory = directLanSslSocketFactory(delegate)
        assertTrue(factory.defaultCipherSuites.isNotEmpty())
        assertTrue(factory.supportedCipherSuites.isNotEmpty())

        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val loopback = InetAddress.getLoopbackAddress()
        val opened = mutableListOf<Socket>()
        try {
            opened += factory.createSocket("127.0.0.1", server.localPort)
            opened += factory.createSocket("127.0.0.1", server.localPort, loopback, 0)
            opened += factory.createSocket(loopback, server.localPort)
            opened += factory.createSocket(loopback, server.localPort, loopback, 0)
            val rawForWrap = openDirectLanSocket()
            rawForWrap.connect(InetSocketAddress(loopback, server.localPort), 2_000)
            opened += factory.createSocket(rawForWrap, "127.0.0.1", server.localPort, true)
            assertEquals(5, opened.size)
        } finally {
            opened.forEach(::closeSocketQuietly)
            server.close()
        }
    }

    @Test
    fun `DirectConnectingSslSocket preserves unconnected defaults and pre- and post-connect SSL config`() {
        val delegate = SSLContext.getDefault().socketFactory
        val factory = directLanSslSocketFactory(delegate)
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val loopback = InetAddress.getLoopbackAddress()
        val sock = factory.createSocket() as SSLSocket
        try {
            assertUnconnectedSslDefaults(sock)
            val listener = RecordingHandshakeListener()
            sock.addHandshakeCompletedListener(listener)
            sock.removeHandshakeCompletedListener(listener)
            sock.addHandshakeCompletedListener(listener)
            val suites = arrayOf(delegate.defaultCipherSuites.first())
            sock.enabledCipherSuites = suites
            sock.useClientMode = true
            sock.needClientAuth = false
            sock.wantClientAuth = true
            sock.enableSessionCreation = true

            sock.connect(InetSocketAddress(loopback, server.localPort))
            assertTrue(sock.isConnected)
            assertArrayEquals(suites, sock.enabledCipherSuites)
            assertTrue(sock.wantClientAuth)
            assertNotNull(sock.inputStream)
            assertNotNull(sock.outputStream)
            sock.soTimeout = 777
            sock.tcpNoDelay = false
            sock.keepAlive = false
            sock.enabledCipherSuites = suites
            sock.enabledProtocols = arrayOf("TLSv1.3")
            sock.sslParameters = SSLParameters()
            sock.useClientMode = true
            sock.needClientAuth = false
            sock.wantClientAuth = false
            sock.enableSessionCreation = true
            sock.removeHandshakeCompletedListener(listener)
            assertEquals(777, sock.soTimeout)
        } finally {
            closeSocketQuietly(sock)
            server.close()
        }
    }
}

private fun closeSocketQuietly(socket: Socket) {
    try {
        socket.close()
    } catch (_: IOException) {
        // Socket already closed.
    }
}

private fun assertUnconnectedSslDefaults(sock: SSLSocket) {
    assertEquals(0, sock.port)
    assertEquals(-1, sock.localPort)
    assertEquals(null, sock.inetAddress)
    assertEquals(null, sock.localSocketAddress)
    assertEquals(null, sock.remoteSocketAddress)
    assertNotNull(sock.localAddress)
    assertFalse(sock.isConnected)
    assertFalse(sock.isBound)
    assertEquals(0, sock.soTimeout)
    assertFalse(sock.tcpNoDelay)
    assertFalse(sock.keepAlive)
    assertTrue(sock.useClientMode)
    assertFalse(sock.needClientAuth)
    assertFalse(sock.wantClientAuth)
    assertTrue(sock.enableSessionCreation)
    assertTrue(sock.supportedCipherSuites.isNotEmpty())
    assertTrue(sock.enabledCipherSuites.isNotEmpty())
    assertNotNull(sock.sslParameters)
    assertTrue(runCatching { sock.inputStream }.exceptionOrNull() is SocketException)
}

private class RecordingHandshakeListener : javax.net.ssl.HandshakeCompletedListener {
    override fun handshakeCompleted(event: javax.net.ssl.HandshakeCompletedEvent?) = Unit
}

private class BlockingConnectSocket : Socket(Proxy.NO_PROXY) {
    val connectEntered = CountDownLatch(1)
    val rawClosed = AtomicBoolean(false)
    private val unblock = CountDownLatch(1)

    override fun connect(
        endpoint: SocketAddress?,
        timeout: Int,
    ) {
        connectEntered.countDown()
        unblock.await(10, TimeUnit.SECONDS)
        if (rawClosed.get()) throw SocketException("Socket closed")
    }

    override fun close() {
        rawClosed.set(true)
        unblock.countDown()
        super.close()
    }
}

private class ClosingDuringUpgradeSocketFactory(
    private val base: SSLSocketFactory,
    private val onUpgrade: () -> Unit,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites

    override fun createSocket(): Socket = base.createSocket()

    override fun createSocket(
        s: Socket,
        host: String,
        port: Int,
        autoClose: Boolean,
    ): Socket {
        val upgraded = base.createSocket(s, host, port, autoClose)
        onUpgrade()
        return upgraded
    }

    override fun createSocket(
        host: String,
        port: Int,
    ): Socket = base.createSocket(host, port)

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket = base.createSocket(host, port, localHost, localPort)

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ): Socket = base.createSocket(host, port)

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket = base.createSocket(address, port, localAddress, localPort)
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
