// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.enet.EnetClient
import com.tinkernorth.dish.core.net.moonlight.enet.EnetProtocol
import com.tinkernorth.dish.core.net.moonlight.enet.EnetWriter
import com.tinkernorth.dish.core.net.moonlight.enet.commandHeader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Real loopback UDP ENet peer implementing the Moonlight host half of the ENet control stream
 * (`CONNECT` -> `VERIFY_CONNECT`, coalesced multi-command `SEND_RELIABLE` parsing, `ACKNOWLEDGE`
 * replies, AES-128-GCM decryption, `DISCONNECT`, and optional host->client `EVENT_RUMBLE_DATA`
 * injection). Runs strictly on `127.0.0.1` so it passes the JVM hermetic network guard.
 */
internal class MoonlightLoopbackPeer(
    rikey: ByteArray,
    private val useV2Iv: Boolean = false,
    private val rumbleIntervalMs: Long = 0L,
    private val onControllerMulti: ((controllerNumber: Int, seqTag: Int, recvNs: Long) -> Unit)? = null,
    private val onPlaintext: ((controlSeq: Int, plaintext: ByteArray, recvNs: Long) -> Unit)? = null,
) : AutoCloseable {
    private val socket = DatagramSocket(0, InetAddress.getByName(LOOPBACK))
    private val recvSealer = MoonlightHotSealer(rikey, useV2Iv = useV2Iv)
    private val sendSealer = MoonlightHotSealer(rikey, useV2Iv = useV2Iv)
    private val running = AtomicBoolean(true)
    private val thread = Thread(::serveLoop, "test-moonlight-loopback-peer")

    val port: Int = socket.localPort

    private var clientAddress: InetSocketAddress? = null
    private var clientPeerId: Int = 0
    private var hostEnetSeq: Int = 1
    private var expectedClientEnetSeq: Int = 1
    private val heldClientReliable = HashMap<Int, Pair<ByteArray, Long>>()
    private var expectedControlSeq: Int = 0

    val connectedCount = AtomicInteger(0)
    val receivedDatagrams = AtomicInteger(0)
    val receivedCommands = AtomicInteger(0)
    val receivedReliableCount = AtomicInteger(0)
    val duplicateEnetRetransmits = AtomicInteger(0)
    val receivedTerminationCount = AtomicInteger(0)
    val receivedDisconnectCount = AtomicInteger(0)
    val seqErrors = AtomicInteger(0)
    val decryptErrors = AtomicInteger(0)
    val rumblesSent = AtomicInteger(0)
    val maxCommandsInOneDatagram = AtomicInteger(0)
    val lastControlSeq = AtomicInteger(-1)
    val recordedPlaintexts = CopyOnWriteArrayList<ByteArray>()
    val recordPlaintexts = AtomicBoolean(false)

    private val pendingHostEvents = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
    private val nextRumbleAtNs = AtomicLong(0L)

    init {
        socket.soTimeout = SOCKET_POLL_MS
        thread.isDaemon = true
        thread.start()
    }

    fun enqueueHostRumble(
        controllerNumber: Int = 0,
        lowFreq: Int = 0x1234,
        highFreq: Int = 0x5678,
    ) {
        val body =
            ByteBuffer
                .allocate(CONTROL_HEADER_LEN + RUMBLE_BODY_LEN)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(EVENT_RUMBLE_DATA.toShort())
                .putShort(RUMBLE_BODY_LEN.toShort())
                .putInt(0)
                .putShort(controllerNumber.toShort())
                .putShort(lowFreq.toShort())
                .putShort(highFreq.toShort())
                .array()
        pendingHostEvents.add(body)
    }

    private fun serveLoop() {
        val buf = ByteArray(MAX_DATAGRAM)
        val packet = DatagramPacket(buf, buf.size)
        while (running.get()) {
            flushPendingHostEvents()
            maybeScheduleRumble()
            packet.setData(buf, 0, buf.size)
            val received =
                try {
                    socket.receive(packet)
                    true
                } catch (_: SocketTimeoutException) {
                    false
                } catch (_: Exception) {
                    return
                }
            if (received) {
                val recvNs = System.nanoTime()
                receivedDatagrams.incrementAndGet()
                val sender = InetSocketAddress(packet.address, packet.port)
                handleDatagram(sender, buf, packet.length, recvNs)
            }
        }
    }

    private fun maybeScheduleRumble() {
        if (rumbleIntervalMs <= 0L || clientAddress == null) return
        val now = System.nanoTime()
        val due = nextRumbleAtNs.get()
        if (due == 0L) {
            nextRumbleAtNs.set(now + rumbleIntervalMs * NS_PER_MS)
            return
        }
        if (now >= due) {
            nextRumbleAtNs.set(due + rumbleIntervalMs * NS_PER_MS)
            sendHostRumble(rumblesSent.get())
        }
    }

    private fun flushPendingHostEvents() {
        val target = clientAddress ?: return
        while (true) {
            val plaintext = pendingHostEvents.poll() ?: return
            sendHostPlaintext(target, plaintext)
        }
    }

    private fun sendHostRumble(index: Int) {
        val target = clientAddress ?: return
        val low = (0x1000 + (index and 0x0FFF))
        val high = (0x2000 + (index and 0x0FFF))
        val plaintext =
            ByteBuffer
                .allocate(CONTROL_HEADER_LEN + RUMBLE_BODY_LEN)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(EVENT_RUMBLE_DATA.toShort())
                .putShort(RUMBLE_BODY_LEN.toShort())
                .putInt(0)
                .putShort((index and 1).toShort())
                .putShort(low.toShort())
                .putShort(high.toShort())
                .array()
        sendHostPlaintext(target, plaintext)
        rumblesSent.incrementAndGet()
    }

    private fun sendHostPlaintext(
        target: InetSocketAddress,
        plaintext: ByteArray,
    ) {
        val sealed = sendSealer.seal(plaintext)
        val seq = hostEnetSeq++
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN + sealed.size)
        writeHostHeader(w, sentTime = (System.currentTimeMillis() and 0xFFFF).toInt())
        commandHeader(
            w,
            EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE,
            EnetClient.DATA_CHANNEL,
            seq,
        )
        w.u16(sealed.size)
        w.bytes(sealed)
        val bytes = w.toByteArray()
        bestEffort { socket.send(DatagramPacket(bytes, bytes.size, target)) }
    }

    private data class InboundDatagramMeta(
        val sender: InetSocketAddress,
        val hasSentTime: Boolean,
        val sentTime: Int,
        val recvNs: Long,
    )

    private fun handleDatagram(
        sender: InetSocketAddress,
        data: ByteArray,
        length: Int,
        recvNs: Long,
    ) {
        if (length < EnetProtocol.NO_SENT_TIME_HEADER_LEN) return
        val buf = ByteBuffer.wrap(data, 0, length).order(ByteOrder.BIG_ENDIAN)
        val peerField = buf.short.toInt() and EnetProtocol.U16_MASK
        val hasSentTime = (peerField and EnetProtocol.HEADER_FLAG_SENT_TIME) != 0
        val sentTime = if (hasSentTime && buf.remaining() >= 2) buf.short.toInt() and EnetProtocol.U16_MASK else 0
        val meta = InboundDatagramMeta(sender, hasSentTime, sentTime, recvNs)
        var commandsInDatagram = 0
        var keepReading = true

        while (keepReading && buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
            commandsInDatagram++
            receivedCommands.incrementAndGet()
            keepReading = handleOneCommand(meta, buf)
        }
        updateMaxCommands(commandsInDatagram)
    }

    private fun handleOneCommand(
        meta: InboundDatagramMeta,
        buf: ByteBuffer,
    ): Boolean {
        val command = buf.get().toInt() and EnetProtocol.U8_MASK
        val channelId = buf.get().toInt() and EnetProtocol.U8_MASK
        val reliableSeq = buf.short.toInt() and EnetProtocol.U16_MASK
        val cmdNum = command and EnetProtocol.COMMAND_MASK
        val wantsAck = (command and EnetProtocol.FLAG_ACKNOWLEDGE) != 0
        return when (cmdNum) {
            EnetProtocol.COMMAND_CONNECT -> handleConnectCommand(meta.sender, buf)
            EnetProtocol.COMMAND_SEND_RELIABLE -> handleReliableCommand(meta, channelId, reliableSeq, wantsAck, buf)
            EnetProtocol.COMMAND_PING -> {
                if (wantsAck && meta.hasSentTime) sendAck(meta.sender, channelId, reliableSeq, meta.sentTime)
                true
            }
            EnetProtocol.COMMAND_ACKNOWLEDGE -> handleAckCommand(buf)
            EnetProtocol.COMMAND_DISCONNECT -> handleDisconnectCommand(buf)
            else -> false
        }
    }

    private fun handleConnectCommand(
        sender: InetSocketAddress,
        buf: ByteBuffer,
    ): Boolean {
        if (buf.remaining() < EnetProtocol.CONNECT_LEN - EnetProtocol.COMMAND_HEADER_LEN) return false
        clientPeerId = buf.short.toInt() and EnetProtocol.U16_MASK
        buf.get() // incomingSessionId
        buf.get() // outgoingSessionId
        val mtu = buf.int
        val window = buf.int
        val channels = buf.int
        buf.int // inBw
        buf.int // outBw
        val throttleInt = buf.int
        val throttleAcc = buf.int
        val throttleDec = buf.int
        val connectId = buf.int
        buf.int // connectData
        clientAddress = sender
        expectedClientEnetSeq = 1
        heldClientReliable.clear()
        expectedControlSeq = 0
        connectedCount.incrementAndGet()
        sendVerifyConnect(sender, connectId, mtu, window, channels, throttleInt, throttleAcc, throttleDec)
        return true
    }

    private fun handleReliableCommand(
        meta: InboundDatagramMeta,
        channelId: Int,
        reliableSeq: Int,
        wantsAck: Boolean,
        buf: ByteBuffer,
    ): Boolean {
        if (buf.remaining() < 2) return false
        val payloadLen = buf.short.toInt() and EnetProtocol.U16_MASK
        if (buf.remaining() < payloadLen) return false
        val payload = ByteArray(payloadLen)
        buf.get(payload)
        if (wantsAck && meta.hasSentTime) {
            sendAck(meta.sender, channelId, reliableSeq, meta.sentTime)
        }
        deliverClientReliable(reliableSeq, payload, meta.recvNs)
        return true
    }

    private fun handleAckCommand(buf: ByteBuffer): Boolean {
        if (buf.remaining() < EnetProtocol.ACKNOWLEDGE_LEN - EnetProtocol.COMMAND_HEADER_LEN) return false
        buf.short
        buf.short
        return true
    }

    private fun handleDisconnectCommand(buf: ByteBuffer): Boolean {
        if (buf.remaining() >= 4) buf.int
        receivedDisconnectCount.incrementAndGet()
        return true
    }

    private fun deliverClientReliable(
        reliableSeq: Int,
        payload: ByteArray,
        recvNs: Long,
    ) {
        val diff = (reliableSeq - expectedClientEnetSeq) and EnetProtocol.U16_MASK
        if (diff == 0) {
            expectedClientEnetSeq = (expectedClientEnetSeq + 1) and EnetProtocol.U16_MASK
            handleEncryptedControl(payload, recvNs)
            while (true) {
                val held = heldClientReliable.remove(expectedClientEnetSeq) ?: break
                expectedClientEnetSeq = (expectedClientEnetSeq + 1) and EnetProtocol.U16_MASK
                handleEncryptedControl(held.first, held.second)
            }
        } else if (diff < HALF_U16_WINDOW) {
            if (!heldClientReliable.containsKey(reliableSeq)) {
                heldClientReliable[reliableSeq] = payload to recvNs
            } else {
                duplicateEnetRetransmits.incrementAndGet()
            }
        } else {
            duplicateEnetRetransmits.incrementAndGet()
        }
    }

    private fun updateMaxCommands(count: Int) {
        while (true) {
            val prev = maxCommandsInOneDatagram.get()
            if (count <= prev || maxCommandsInOneDatagram.compareAndSet(prev, count)) return
        }
    }

    private fun handleEncryptedControl(
        sealed: ByteArray,
        recvNs: Long,
    ) {
        receivedReliableCount.incrementAndGet()
        if (sealed.size < FRAME_HEADER_LEN + SEQ_LEN + GCM_TAG_LEN) {
            decryptErrors.incrementAndGet()
            return
        }
        val controlSeq =
            ByteBuffer
                .wrap(sealed, FRAME_HEADER_LEN, SEQ_LEN)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
        if (controlSeq != expectedControlSeq) {
            seqErrors.incrementAndGet()
        }
        expectedControlSeq = controlSeq + 1
        lastControlSeq.set(controlSeq)

        val plaintext =
            try {
                recvSealer.open(sealed)
            } catch (_: Exception) {
                decryptErrors.incrementAndGet()
                return
            }
        if (plaintext == null) {
            decryptErrors.incrementAndGet()
            return
        }
        if (recordPlaintexts.get()) {
            recordedPlaintexts.add(plaintext)
        }
        onPlaintext?.invoke(controlSeq, plaintext, recvNs)
        if (plaintext.size >= CONTROL_HEADER_LEN) {
            val pbuf = ByteBuffer.wrap(plaintext).order(ByteOrder.LITTLE_ENDIAN)
            val ptype = pbuf.short.toInt() and 0xFFFF
            if (ptype == CTRL_TERMINATION || ptype == CTRL_TERMINATION_LEGACY) {
                receivedTerminationCount.incrementAndGet()
            } else if (ptype == CTRL_INPUT_DATA && plaintext.size >= CONTROLLER_MULTI_LEN) {
                pbuf.position(8)
                val inputType = pbuf.int
                if (inputType == INPUT_CONTROLLER_MULTI) {
                    pbuf.position(14)
                    val ctrlNum = pbuf.short.toInt() and 0xFFFF
                    // leftStickX (offset 24) and leftStickY (offset 26) carry the 32-bit sequence tag in benchmarks.
                    pbuf.position(24)
                    val lo = pbuf.short.toInt() and 0xFFFF
                    val hi = pbuf.short.toInt() and 0xFFFF
                    val tag = lo or (hi shl 16)
                    onControllerMulti?.invoke(ctrlNum, tag, recvNs)
                }
            }
        }
    }

    private fun sendVerifyConnect(
        target: InetSocketAddress,
        connectId: Int,
        mtu: Int,
        window: Int,
        channels: Int,
        throttleInt: Int,
        throttleAcc: Int,
        throttleDec: Int,
    ) {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.VERIFY_CONNECT_LEN)
        writeHostHeader(w, sentTime = (System.currentTimeMillis() and 0xFFFF).toInt())
        commandHeader(
            w,
            EnetProtocol.COMMAND_VERIFY_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE,
            EnetProtocol.SYSTEM_CHANNEL,
            1,
        )
        w.u16(HOST_PEER_ID)
        w.u8(HOST_SESSION_ID)
        w.u8(CLIENT_SESSION_ID)
        w.u32(mtu)
        w.u32(window)
        w.u32(channels)
        w.u32(0)
        w.u32(0)
        w.u32(throttleInt)
        w.u32(throttleAcc)
        w.u32(throttleDec)
        w.u32(connectId)
        val bytes = w.toByteArray()
        bestEffort { socket.send(DatagramPacket(bytes, bytes.size, target)) }
    }

    private fun sendAck(
        target: InetSocketAddress,
        channelId: Int,
        reliableSeq: Int,
        sentTime: Int,
    ) {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.ACKNOWLEDGE_LEN)
        writeHostHeader(w, sentTime = (System.currentTimeMillis() and 0xFFFF).toInt())
        commandHeader(w, EnetProtocol.COMMAND_ACKNOWLEDGE, channelId, reliableSeq)
        w.u16(reliableSeq)
        w.u16(sentTime)
        val bytes = w.toByteArray()
        bestEffort { socket.send(DatagramPacket(bytes, bytes.size, target)) }
    }

    private fun writeHostHeader(
        w: EnetWriter,
        sentTime: Int,
    ) {
        val field =
            EnetProtocol.HEADER_FLAG_SENT_TIME or
                (HOST_SESSION_ID shl EnetProtocol.HEADER_SESSION_SHIFT) or
                (clientPeerId and EnetProtocol.MAXIMUM_PEER_ID)
        w.u16(field)
        w.u16(sentTime)
    }

    override fun close() {
        running.set(false)
        bestEffort { socket.close() }
        thread.join(JOIN_TIMEOUT_MS)
        bestEffort(recvSealer::close)
        bestEffort(sendSealer::close)
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val SOCKET_POLL_MS = 2
        const val MAX_DATAGRAM = 4096
        const val HOST_PEER_ID = 0x0042
        const val HOST_SESSION_ID = 1
        const val CLIENT_SESSION_ID = 2
        const val FRAME_HEADER_LEN = 4
        const val SEQ_LEN = 4
        const val RUMBLE_BODY_LEN = 10
        const val NS_PER_MS = 1_000_000L
        const val JOIN_TIMEOUT_MS = 2_000L
        const val HALF_U16_WINDOW = 0x8000
    }
}
