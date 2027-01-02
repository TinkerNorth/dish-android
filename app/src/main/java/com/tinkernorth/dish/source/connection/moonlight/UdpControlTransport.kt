// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.jni.MoonlightControlSocket
import com.tinkernorth.dish.core.jni.isNativeMoonlightControlSocketAvailable
import com.tinkernorth.dish.core.jni.openNativeMoonlightControlSocket
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.atomic.AtomicBoolean

private const val MAX_DATAGRAM = 2048
private const val DSCP_EF_TOS = 0xB8

/**
 * Non-blocking UDP [MoonlightControlSession.Transport] connected to the host's negotiated control
 * port.
 *
 * On Android devices where `libsatellite.so` is loaded, routes datagrams through
 * [MoonlightControlSocket] (non-blocking POSIX `::send(..., MSG_DONTWAIT)` + `::poll()` +
 * `eventfd`), bypassing AOSP's Java `DatagramDispatcher` / `BlockGuard` check so UI-thread inputs
 * send directly without triggering `NetworkOnMainThreadException` or `StrictMode` violations.
 *
 * On host JVM tests (or when [preferNative] is `false`), uses a hardened non-blocking
 * [DatagramChannel] + [Selector] with a 2-entry [ByteBuffer] cache, leak-free construction,
 * race-safe close, and transient `PortUnreachableException`/`IOException` suppression.
 */
class UdpControlTransport
    internal constructor(
        address: String,
        port: Int,
        preferNative: Boolean,
    ) : MoonlightControlSession.Transport {
        constructor(
            address: String,
            port: Int,
        ) : this(address = address, port = port, preferNative = true)

        private val closed = AtomicBoolean(false)
        private val legacyRecv = ByteArray(MAX_DATAGRAM)
        private val nativeSocket: MoonlightControlSocket?
        private val nioChannel: NioUdpChannel?

        internal val isUsingNativeSocket: Boolean get() = nativeSocket != null

        init {
            val remote = InetAddress.getByName(address)
            val scopeId = if (remote is Inet6Address) remote.scopeId else 0
            if (preferNative && isNativeMoonlightControlSocketAvailable()) {
                nativeSocket =
                    openNativeMoonlightControlSocket(remote.address, scopeId, port)
                        ?: throw IOException("Failed to open native Moonlight control socket to $address:$port")
                nioChannel = null
            } else {
                nativeSocket = null
                nioChannel = openNioUdpChannel(remote, port)
            }
        }

        override fun send(datagram: ByteArray) {
            send(datagram, datagram.size)
        }

        override fun send(
            datagram: ByteArray,
            length: Int,
        ) {
            if (closed.get() || length <= 0) return
            val native = nativeSocket
            if (native != null) {
                native.send(datagram, length)
            } else {
                nioChannel?.send(datagram, length)
            }
        }

        override fun receiveInto(
            dst: ByteArray,
            timeoutMs: Int,
        ): Int {
            if (closed.get()) return 0
            val native = nativeSocket
            return if (native != null) {
                native.receiveInto(dst, timeoutMs)
            } else {
                nioChannel?.receiveInto(dst, timeoutMs) ?: 0
            }
        }

        override fun receive(timeoutMs: Int): ByteArray? {
            val n = receiveInto(legacyRecv, timeoutMs)
            return if (n > 0) legacyRecv.copyOf(n) else null
        }

        override fun wakeup() {
            if (closed.get()) return
            val native = nativeSocket
            if (native != null) {
                native.wakeup()
            } else {
                nioChannel?.wakeup()
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            bestEffort { nativeSocket?.close() }
            bestEffort { nioChannel?.close() }
        }
    }

private fun openNioUdpChannel(
    remote: InetAddress,
    port: Int,
): NioUdpChannel {
    val channel = DatagramChannel.open()
    var selector: Selector? = null
    var opened = false
    try {
        selector = Selector.open()
        channel.configureBlocking(false)
        bestEffort { channel.socket().trafficClass = DSCP_EF_TOS }
        if (remote.isLoopbackAddress) {
            channel.bind(InetSocketAddress(remote, 0))
        }
        channel.connect(InetSocketAddress(remote, port))
        channel.register(selector, SelectionKey.OP_READ)
        opened = true
        return NioUdpChannel(channel, selector)
    } finally {
        if (!opened) {
            bestEffort { selector?.close() }
            bestEffort { channel.close() }
        }
    }
}

private class NioUdpChannel(
    private val channel: DatagramChannel,
    private val selector: Selector,
) {
    private val closed = AtomicBoolean(false)
    private var lastDst: ByteArray? = null
    private var lastDstBuf: ByteBuffer? = null

    // 2-entry send wrapper cache so 100 Hz inbound-rumble ACK replies never evict slab.flushBuffer.
    private var sendArr0: ByteArray? = null
    private var sendBuf0: ByteBuffer? = null
    private var sendArr1: ByteArray? = null
    private var sendBuf1: ByteBuffer? = null

    fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        if (closed.get() || length <= 0) return
        val buf = sendBufferFor(datagram)
        buf.clear()
        buf.limit(length)
        try {
            val written = channel.write(buf)
            if (written < 0) return
        } catch (_: IOException) {
            // Transient ICMP Port Unreachable, route change, or concurrent close; ENet owns liveness.
        }
    }

    fun receiveInto(
        dst: ByteArray,
        timeoutMs: Int,
    ): Int {
        if (closed.get()) return 0
        val buf = bufferFor(dst)
        buf.clear()
        val immediate = readNonBlocking(buf)
        if (immediate > 0 || timeoutMs <= 0) return immediate
        val ready = selectSafe(timeoutMs.toLong())
        if (ready <= 0 || closed.get() || !clearSelectedKeysSafe()) return 0
        buf.clear()
        return readNonBlocking(buf)
    }

    fun wakeup() {
        if (!closed.get()) {
            bestEffort { selector.wakeup() }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        bestEffort { selector.wakeup() }
        bestEffort { selector.close() }
        bestEffort { channel.close() }
    }

    private fun readNonBlocking(buf: ByteBuffer): Int =
        try {
            val n = channel.read(buf)
            if (n > 0) n else 0
        } catch (_: IOException) {
            // Transient ICMP Port Unreachable during host startup or concurrent channel close.
            0
        }

    private fun selectSafe(timeoutMs: Long): Int =
        try {
            selector.select(timeoutMs)
        } catch (_: ClosedSelectorException) {
            0
        } catch (_: CancelledKeyException) {
            0
        } catch (_: IOException) {
            0
        }

    private fun clearSelectedKeysSafe(): Boolean =
        try {
            selector.selectedKeys().clear()
            true
        } catch (_: ClosedSelectorException) {
            false
        }

    private fun bufferFor(dst: ByteArray): ByteBuffer {
        val cached = lastDstBuf
        if (lastDst === dst && cached != null) return cached
        val wrapped = ByteBuffer.wrap(dst)
        lastDst = dst
        lastDstBuf = wrapped
        return wrapped
    }

    private fun sendBufferFor(src: ByteArray): ByteBuffer {
        val cached0 = sendBuf0
        if (sendArr0 === src && cached0 != null) return cached0
        val cached1 = sendBuf1
        if (sendArr1 === src && cached1 != null) return cached1
        val wrapped = ByteBuffer.wrap(src)
        sendArr1 = sendArr0
        sendBuf1 = sendBuf0
        sendArr0 = src
        sendBuf0 = wrapped
        return wrapped
    }
}
