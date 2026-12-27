// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * A UDP-socket [MoonlightControlSession.Transport] connected to the host's
 * negotiated control port. Reuses per-thread send [DatagramPacket] instances and a
 * dedicated receive [DatagramPacket] so hot-path sends and receives avoid allocating
 * packet wrappers per datagram.
 */
class UdpControlTransport(
    address: String,
    port: Int,
) : MoonlightControlSession.Transport {
    private val socket = DatagramSocket()
    private val host = InetAddress.getByName(address)
    private val hostPort = port
    private val recvBuffer = ByteArray(MAX_DATAGRAM)
    private val recvPacket = DatagramPacket(recvBuffer, recvBuffer.size)
    private val sendPacket = ThreadLocal.withInitial { DatagramPacket(EMPTY_BYTES, 0, host, hostPort) }

    init {
        socket.connect(host, port)
    }

    override fun send(datagram: ByteArray) {
        val packet = sendPacket.get() ?: DatagramPacket(datagram, datagram.size, host, hostPort)
        packet.setData(datagram, 0, datagram.size)
        socket.send(packet)
    }

    // A read timeout is the normal "no datagram this tick" signal, not an error to propagate.
    override fun receive(timeoutMs: Int): ByteArray? {
        socket.soTimeout = timeoutMs.coerceAtLeast(1)
        recvPacket.setData(recvBuffer, 0, recvBuffer.size)
        return try {
            socket.receive(recvPacket)
            recvBuffer.copyOf(recvPacket.length)
        } catch (expectedTimeout: SocketTimeoutException) {
            null
        }
    }

    override fun close() {
        bestEffort { socket.close() }
    }

    private companion object {
        const val MAX_DATAGRAM = 2048
        val EMPTY_BYTES = ByteArray(0)
    }
}
