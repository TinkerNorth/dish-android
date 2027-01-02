// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking [DatagramChannel] + [Selector] [MoonlightControlSession.Transport] connected to
 * the host's negotiated control port. Supports zero-allocation slice [send], zero-copy
 * [receiveInto] (blocking on positive timeout, non-blocking drain on `timeoutMs <= 0`), race-free
 * [wakeup] backed by [Selector.wakeup], and leak-free idempotent [close].
 */
class UdpControlTransport(
    address: String,
    port: Int,
) : MoonlightControlSession.Transport {
    private val channel = DatagramChannel.open()
    private val selector = Selector.open()
    private val closed = AtomicBoolean(false)
    private val legacyRecv = ByteArray(MAX_DATAGRAM)
    private var lastDst: ByteArray? = null
    private var lastDstBuf: ByteBuffer? = null
    private var lastSend: ByteArray? = null
    private var lastSendBuf: ByteBuffer? = null

    init {
        var opened = false
        try {
            channel.configureBlocking(false)
            bestEffort { channel.socket().trafficClass = DSCP_EF_TOS }
            val remote = InetSocketAddress(address, port)
            if (remote.address?.isLoopbackAddress == true) {
                channel.bind(InetSocketAddress(remote.address, 0))
            }
            channel.connect(remote)
            channel.register(selector, SelectionKey.OP_READ)
            opened = true
        } finally {
            if (!opened) close()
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
        val buf = sendBufferFor(datagram)
        buf.clear()
        buf.limit(length)
        try {
            channel.write(buf)
        } catch (_: ClosedChannelException) {
            if (!closed.get()) throw ClosedChannelException()
        }
    }

    override fun receiveInto(
        dst: ByteArray,
        timeoutMs: Int,
    ): Int {
        if (closed.get()) return 0
        val buf = bufferFor(dst)
        buf.clear()
        val immediate = readNonBlocking(buf)
        if (immediate > 0 || timeoutMs <= 0) return immediate
        val ready = selectSafe(timeoutMs.toLong())
        if (ready <= 0 || closed.get()) return 0
        selector.selectedKeys().clear()
        buf.clear()
        return readNonBlocking(buf)
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val n = receiveInto(legacyRecv, timeoutMs)
        return if (n > 0) legacyRecv.copyOf(n) else null
    }

    override fun wakeup() {
        if (!closed.get()) {
            bestEffort { selector.wakeup() }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        bestEffort { selector.wakeup() }
        bestEffort { selector.close() }
        bestEffort { channel.close() }
    }

    private fun readNonBlocking(buf: ByteBuffer): Int =
        try {
            val n = channel.read(buf)
            if (n > 0) n else 0
        } catch (_: ClosedChannelException) {
            0
        }

    private fun selectSafe(timeoutMs: Long): Int =
        try {
            selector.select(timeoutMs)
        } catch (_: ClosedSelectorException) {
            0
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
        val cached = lastSendBuf
        if (lastSend === src && cached != null) return cached
        val wrapped = ByteBuffer.wrap(src)
        lastSend = src
        lastSendBuf = wrapped
        return wrapped
    }

    private companion object {
        const val MAX_DATAGRAM = 2048
        const val DSCP_EF_TOS = 0xB8
    }
}
