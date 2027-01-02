// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector

/**
 * Non-blocking [DatagramChannel] + [Selector] [MoonlightControlSession.Transport] connected to
 * the host's negotiated control port. Supports zero-copy [receiveInto] (eliminating per-datagram
 * `copyOf` allocations) and instant [wakeup] from lock-free input producers.
 */
class UdpControlTransport(
    address: String,
    port: Int,
) : MoonlightControlSession.Transport {
    private val channel = DatagramChannel.open()
    private val selector = Selector.open()
    private val legacyRecv = ByteArray(MAX_DATAGRAM)
    private var lastDst: ByteArray? = null
    private var lastDstBuf: ByteBuffer? = null

    init {
        channel.configureBlocking(false)
        val remote = InetSocketAddress(address, port)
        if (remote.address?.isLoopbackAddress == true) {
            channel.bind(InetSocketAddress(remote.address, 0))
        }
        channel.connect(remote)
        channel.register(selector, SelectionKey.OP_READ)
    }

    override fun send(datagram: ByteArray) {
        channel.write(ByteBuffer.wrap(datagram))
    }

    override fun receiveInto(
        dst: ByteArray,
        timeoutMs: Int,
    ): Int {
        val buf = bufferFor(dst)
        buf.clear()
        val immediate = channel.read(buf)
        if (immediate > 0) return immediate
        val ready = selector.select(timeoutMs.coerceAtLeast(1).toLong())
        if (ready <= 0) return 0
        selector.selectedKeys().clear()
        buf.clear()
        val n = channel.read(buf)
        return if (n > 0) n else 0
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val n = receiveInto(legacyRecv, timeoutMs)
        return if (n > 0) legacyRecv.copyOf(n) else null
    }

    override fun wakeup() {
        selector.wakeup()
    }

    override fun close() {
        bestEffort { selector.wakeup() }
        bestEffort { selector.close() }
        bestEffort { channel.close() }
    }

    private fun bufferFor(dst: ByteArray): ByteBuffer {
        val cached = lastDstBuf
        if (lastDst === dst && cached != null) return cached
        val wrapped = ByteBuffer.wrap(dst)
        lastDst = dst
        lastDstBuf = wrapped
        return wrapped
    }

    private companion object {
        const val MAX_DATAGRAM = 2048
    }
}
