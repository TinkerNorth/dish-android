// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel

/**
 * Verifies the JVM unit-test hermetic guard installed by `app/build.gradle.kts` blocks every
 * off-machine network path (wildcard binds, LAN/internet TCP connects, UDP broadcasts, multicast
 * joins, external DNS/reverse-DNS lookups, and ProxySelector requests) and isolates `user.home`
 * and `java.io.tmpdir` inside `app/build/test-sandbox/`, while still allowing explicit loopback
 * sockets and numeric IP-literal parsing.
 */
class HermeticNetworkGuardTest {
    @Test
    fun `user home and temp directory live inside the Gradle build sandbox`() {
        assertEquals("true", System.getProperty("dish.hermeticTestGuard"))
        val home = File(checkNotNull(System.getProperty("user.home"))).canonicalFile
        val tmp = File(checkNotNull(System.getProperty("java.io.tmpdir"))).canonicalFile
        val normalizedHome = home.path.replace(File.separatorChar, '/')
        val normalizedTmp = tmp.path.replace(File.separatorChar, '/')
        assertTrue("user.home must live under build/test-sandbox: $normalizedHome", normalizedHome.contains("/build/test-sandbox/"))
        assertTrue("java.io.tmpdir must live under build/test-sandbox: $normalizedTmp", normalizedTmp.contains("/build/test-sandbox/"))
        assertTrue("sandbox user.home must exist: $home", home.isDirectory)
        assertTrue("sandbox java.io.tmpdir must exist: $tmp", tmp.isDirectory)
    }

    @Test
    fun `blocks wildcard ServerSocket and DatagramSocket binds`() {
        assertHermeticBlocked("wildcard ServerSocket(0)") {
            ServerSocket(0).use {}
        }
        assertHermeticBlocked("wildcard DatagramSocket()") {
            DatagramSocket().use {}
        }
    }

    @Test
    fun `blocks non-loopback TCP connect via Socket and SocketChannel`() {
        val lanHost = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 68, 98))
        assertHermeticBlocked("Socket.connect to LAN") {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(lanHost, 9877), 100)
            }
        }
        assertHermeticBlocked("SocketChannel.connect to LAN") {
            SocketChannel.open().use { channel ->
                channel.connect(InetSocketAddress(lanHost, 9877))
            }
        }
    }

    @Test
    fun `blocks UDP broadcast and LAN datagrams via DatagramSocket and DatagramChannel`() {
        val loopback = InetAddress.getLoopbackAddress()
        val broadcast = InetAddress.getByAddress(byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 255.toByte()))
        val lanHost = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 68, 98))
        val payload = byteArrayOf(1, 2, 3)

        DatagramSocket(0, loopback).use { socket ->
            assertHermeticBlocked("DatagramSocket.send to 255.255.255.255") {
                socket.send(DatagramPacket(payload, payload.size, broadcast, 9879))
            }
            assertHermeticBlocked("DatagramSocket.send to LAN IP") {
                socket.send(DatagramPacket(payload, payload.size, lanHost, 9876))
            }
        }
        DatagramChannel.open().use { channel ->
            channel.bind(InetSocketAddress(loopback, 0))
            assertHermeticBlocked("DatagramChannel.send to LAN IP") {
                channel.send(ByteBuffer.wrap(payload), InetSocketAddress(lanHost, 9876))
            }
        }
    }

    @Test
    fun `blocks multicast group joins`() {
        val mdnsGroup = InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte()))
        val loopbackIf = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        MulticastSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { socket ->
            assertHermeticBlocked("MulticastSocket.joinGroup(mDNS)") {
                socket.joinGroup(InetSocketAddress(mdnsGroup, 5353), loopbackIf)
            }
        }
    }

    @Test
    fun `blocks external DNS and reverse DNS lookups while allowing localhost and numeric IP literals`() {
        val localhost = InetAddress.getByName("localhost")
        assertTrue("localhost should resolve to loopback, got $localhost", localhost.isLoopbackAddress)
        val numericLan = InetAddress.getByName("192.168.1.50")
        assertEquals("192.168.1.50", numericLan.hostAddress)

        assertHermeticBlocked("external DNS lookup") {
            InetAddress.getByName("dish.tinkernorth.com")
        }
        assertHermeticBlocked("mDNS hostname lookup") {
            InetAddress.getByName("gaming-pc.local")
        }
        assertHermeticBlocked("reverse DNS lookup on non-loopback IP") {
            numericLan.canonicalHostName
        }
    }

    @Test
    fun `blocks non-loopback URIs in ProxySelector while allowing loopback`() {
        val selector = checkNotNull(ProxySelector.getDefault())
        assertTrue(selector.select(URI("https://127.0.0.1:9443/api/ping")).isNotEmpty())
        assertTrue(selector.select(URI("https://localhost:9443/api/ping")).isNotEmpty())
        assertHermeticBlocked("ProxySelector for external HTTPS host") {
            selector.select(URI("https://dish.tinkernorth.com/controllers/v1/controllers.json"))
        }
        assertHermeticBlocked("ProxySelector for LAN host") {
            selector.select(URI("https://192.168.68.98:9877/api/ping"))
        }
    }

    @Test
    fun `allows explicit loopback TCP and UDP sockets`() {
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { server ->
            Socket().use { client ->
                client.connect(InetSocketAddress(loopback, server.localPort), 1_000)
                server.accept().use { accepted ->
                    assertTrue(accepted.inetAddress.isLoopbackAddress)
                }
            }
        }
        DatagramSocket(0, loopback).use { rx ->
            DatagramSocket(0, loopback).use { tx ->
                val msg = "ok".toByteArray()
                tx.send(DatagramPacket(msg, msg.size, loopback, rx.localPort))
                val recv = DatagramPacket(ByteArray(16), 16)
                rx.soTimeout = 1_000
                rx.receive(recv)
                assertEquals("ok", String(recv.data, 0, recv.length))
            }
        }
    }

    private fun assertHermeticBlocked(
        description: String,
        action: () -> Unit,
    ) {
        try {
            action()
            fail("Expected hermetic guard to block $description, but it succeeded")
        } catch (err: AssertionError) {
            assertEquals(
                "Expected HermeticNetworkViolationError for $description, got ${err.javaClass.name}: ${err.message}",
                "HermeticNetworkViolationError",
                err.javaClass.simpleName,
            )
        }
    }
}
