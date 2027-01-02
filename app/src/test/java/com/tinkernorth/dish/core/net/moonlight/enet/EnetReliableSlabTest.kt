// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight.enet

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SLAB_CONNECT_ID = 0x5EED
private const val SLAB_HOST_SESSION = 1
private const val SLAB_CLIENT_SESSION = 2
private const val SLAB_HOST_PEER_ID = 0x0042

private fun buildSlabVerifyConnect(mtu: Int = EnetProtocol.DEFAULT_MTU): ByteArray {
    val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.VERIFY_CONNECT_LEN)
    w.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
    w.u16(10)
    commandHeader(w, EnetProtocol.COMMAND_VERIFY_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE, EnetProtocol.SYSTEM_CHANNEL, 1)
    w.u16(SLAB_HOST_PEER_ID)
    w.u8(SLAB_HOST_SESSION)
    w.u8(SLAB_CLIENT_SESSION)
    w.u32(mtu)
    w.u32(EnetProtocol.MINIMUM_WINDOW_SIZE)
    w.u32(1)
    w.u32(0)
    w.u32(0)
    w.u32(EnetProtocol.PACKET_THROTTLE_INTERVAL)
    w.u32(EnetProtocol.PACKET_THROTTLE_ACCELERATION)
    w.u32(EnetProtocol.PACKET_THROTTLE_DECELERATION)
    w.u32(SLAB_CONNECT_ID)
    return w.toByteArray()
}

private fun buildHostAckDatagram(
    sentTime: Int,
    seqs: IntArray,
    channelId: Int = EnetClient.DATA_CHANNEL,
): ByteArray {
    val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + seqs.size * EnetProtocol.ACKNOWLEDGE_LEN)
    w.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
    w.u16(sentTime)
    for (seq in seqs) {
        commandHeader(w, EnetProtocol.COMMAND_ACKNOWLEDGE, channelId, seq)
        w.u16(seq)
        w.u16(sentTime)
    }
    return w.toByteArray()
}

private class RecordingDatagramSink : EnetClient.DatagramSink {
    val datagrams = mutableListOf<ByteArray>()

    override fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        datagrams += datagram.copyOf(length)
    }
}

private class NoopDatagramSink : EnetClient.DatagramSink {
    var count = 0
        private set

    override fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        count += 1
    }
}

private data class ParsedReliableCmd(
    val seq: Int,
    val payload: ByteArray,
)

private fun parseReliableCommands(datagram: ByteArray): List<ParsedReliableCmd> {
    val out = mutableListOf<ParsedReliableCmd>()
    val buf = ByteBuffer.wrap(datagram).order(ByteOrder.BIG_ENDIAN)
    buf.short // peerField
    buf.short // sentTime
    while (buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
        val cmd = buf.get().toInt() and EnetProtocol.COMMAND_MASK
        buf.get() // channel
        val seq = buf.short.toInt() and EnetProtocol.U16_MASK
        if (cmd != EnetProtocol.COMMAND_SEND_RELIABLE || buf.remaining() < 2) break
        val len = buf.short.toInt() and EnetProtocol.U16_MASK
        val payload = ByteArray(len)
        buf.get(payload)
        out += ParsedReliableCmd(seq, payload)
    }
    return out
}

internal class ZeroAllocSlabCycle : Runnable {
    private var now = 1_000L
    private val client = EnetClient(0x1234, { now }, { SLAB_CONNECT_ID })
    private val sink = NoopDatagramSink()
    private val payload = ByteArray(58) { (it + 1).toByte() }
    private val ackBuf = ByteArray(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.ACKNOWLEDGE_LEN)

    init {
        check(client.connect().isNotEmpty())
        check(client.onDatagram(buildSlabVerifyConnect()).size == 1)
        // Pre-populate static ACK header once.
        val field = EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT)
        ackBuf[0] = ((field ushr 8) and 0xFF).toByte()
        ackBuf[1] = (field and 0xFF).toByte()
        ackBuf[4] = EnetProtocol.COMMAND_ACKNOWLEDGE.toByte()
        ackBuf[5] = EnetClient.DATA_CHANNEL.toByte()
    }

    override fun run() {
        repeat(ZERO_ALLOC_ITERATIONS) {
            val sentAt = now.toInt() and 0xFFFF
            check(client.queueReliable(payload, 0, payload.size, sink))
            client.flushPending(sink)
            val seq = client.lastChannelReliableSeq
            writeU16Be(ackBuf, 2, sentAt)
            writeU16Be(ackBuf, 6, seq)
            writeU16Be(ackBuf, 8, seq)
            writeU16Be(ackBuf, 10, sentAt)
            now += 1L
            check(client.onDatagram(ackBuf, ackBuf.size).isEmpty())
            client.tickInto(sink)
        }
    }

    private fun writeU16Be(
        dst: ByteArray,
        offset: Int,
        value: Int,
    ) {
        dst[offset] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 1] = (value and 0xFF).toByte()
    }

    private companion object {
        const val ZERO_ALLOC_ITERATIONS = 100
    }
}

class EnetReliableSlabTest {
    private var now = 1_000L

    private fun connectedClient(mtu: Int = EnetProtocol.DEFAULT_MTU): EnetClient {
        val client = EnetClient(0x1234, { now }, { SLAB_CONNECT_ID })
        assertTrue(client.connect().isNotEmpty())
        assertEquals(1, client.onDatagram(buildSlabVerifyConnect(mtu = mtu)).size)
        assertEquals(EnetClient.State.CONNECTED, client.state)
        return client
    }

    @Test
    fun `queueReliable coalesces multiple commands into one datagram and flushes early on MTU boundary`() {
        val client = connectedClient(mtu = 600)
        val sink = RecordingDatagramSink()
        val payload = ByteArray(100) { 0x5A }

        // 5 * 106 = 530 + 4 header = 534 <= 600 -> 1 coalesced datagram.
        // 6th command pushes to 640 > 600 -> triggers early flush of the first 5.
        repeat(6) {
            assertTrue(client.queueReliable(payload, 0, payload.size, sink))
        }
        assertEquals("expected early flush on 6th command", 1, sink.datagrams.size)
        assertEquals(5, parseReliableCommands(sink.datagrams[0]).size)

        client.flushPending(sink)
        assertEquals(2, sink.datagrams.size)
        assertEquals(1, parseReliableCommands(sink.datagrams[1]).size)
        assertEquals(0, client.slabFallbackCount)
    }

    @Test
    fun `queueReliablePair places both commands in one coalesced datagram with consecutive ENet seqs`() {
        val client = connectedClient(mtu = 600)
        val sink = RecordingDatagramSink()
        val filler = ByteArray(120) { 1 }

        // Fill flush buffer close to MTU so the pair would split unless reserveFlushRoom flushes first.
        repeat(4) { assertTrue(client.queueReliable(filler, 0, filler.size, sink)) }
        assertEquals(0, sink.datagrams.size)

        val first = ByteArray(58) { 0x11 }
        val second = ByteArray(48) { 0x22 }
        assertTrue(client.queueReliablePair(first, first.size, second, second.size, sink))
        client.flushPending(sink)

        assertEquals(2, sink.datagrams.size)
        val pairCmds = parseReliableCommands(sink.datagrams[1])
        assertEquals(2, pairCmds.size)
        assertEquals(5, pairCmds[0].seq)
        assertEquals(6, pairCmds[1].seq)
        assertEquals(58, pairCmds[0].payload.size)
        assertEquals(48, pairCmds[1].payload.size)
    }

    @Test
    fun `ACK-only fast path frees slab slots, updates RTT, and handles multi-ACK datagrams`() {
        val client = connectedClient()
        val sink = RecordingDatagramSink()
        val payload = ByteArray(40) { 7 }

        now = 2_000L
        repeat(3) { assertTrue(client.queueReliable(payload, 0, payload.size, sink)) }
        client.flushPending(sink)
        assertTrue(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 1))
        assertTrue(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 2))
        assertTrue(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 3))

        now = 2_012L
        val acks = client.onDatagram(buildHostAckDatagram(sentTime = 2_000, seqs = intArrayOf(1, 2, 3)))
        assertTrue(acks.isEmpty())
        assertFalse(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 1))
        assertFalse(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 2))
        assertFalse(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 3))
        assertEquals(12L, client.roundTripMs)
    }

    @Test
    fun `16-bit reliable sequence wraps across 65535 without breaking pending or ACK tracking`() {
        val client = connectedClient()
        val sink = NoopDatagramSink()
        val payload = ByteArray(16) { 3 }

        for (step in 1..65_540) {
            assertTrue(client.queueReliable(payload, 0, payload.size, sink))
            client.flushPending(sink)
            val seq = client.lastChannelReliableSeq
            assertEquals(step and EnetProtocol.U16_MASK, seq)
            assertTrue(client.hasPendingReliable(EnetClient.DATA_CHANNEL, seq))
            assertTrue(client.onDatagram(buildHostAckDatagram(sentTime = now.toInt(), seqs = intArrayOf(seq))).isEmpty())
            assertFalse(client.hasPendingReliable(EnetClient.DATA_CHANNEL, seq))
        }
        assertEquals(0, client.slabFallbackCount)
    }

    @Test
    fun `tickInto retransmits overdue slab commands with fresh sentTime and disconnects on peer timeout`() {
        val client = connectedClient()
        val sink = RecordingDatagramSink()
        val payload = ByteArray(32) { 0x42 }

        now = 1_000L
        assertTrue(client.queueReliable(payload, 0, payload.size, sink))
        client.flushPending(sink)
        assertEquals(1, sink.datagrams.size)

        // Advance past default RTO (500 ms) and ping interval (500 ms) -> slab retransmit + ping.
        now = 1_600L
        client.tickInto(sink)
        assertEquals(3, sink.datagrams.size)
        assertEquals(1, client.retransmitsCount)
        assertEquals(
            EnetProtocol.COMMAND_SEND_RELIABLE,
            sink.datagrams[1][EnetProtocol.FULL_HEADER_LEN].toInt() and EnetProtocol.COMMAND_MASK,
        )
        assertEquals(
            EnetProtocol.COMMAND_PING,
            sink.datagrams[2][EnetProtocol.FULL_HEADER_LEN].toInt() and EnetProtocol.COMMAND_MASK,
        )
        val resentSentTime =
            ByteBuffer
                .wrap(sink.datagrams[1], 2, 2)
                .order(ByteOrder.BIG_ENDIAN)
                .short
                .toInt() and 0xFFFF
        assertEquals(1_600, resentSentTime)

        // Advance past TIMEOUT_MAXIMUM_MS -> peer disconnects cleanly.
        now = 40_000L
        client.tickInto(sink)
        assertEquals(EnetClient.State.DISCONNECTED, client.state)
        assertNotNull(client.disconnectReason)
    }

    @Test
    fun `Review 55 N1 fallback flushes slab buffer ahead of oversized or full-slab datagram`() {
        val client = connectedClient()
        val sink = RecordingDatagramSink()
        val small = ByteArray(32) { 0x10 }
        val oversized = ByteArray(200) { 0x20 } // > MAX_COMMAND_BYTES (144)

        assertTrue(client.queueReliable(small, 0, small.size, sink))
        assertEquals("small command buffered pending flush", 0, sink.datagrams.size)

        assertTrue(client.queueReliable(oversized, 0, oversized.size, sink))
        assertEquals("slab buffer must flush BEFORE oversized fallback datagram", 2, sink.datagrams.size)
        assertEquals(1, client.slabFallbackCount)
        assertEquals(1, parseReliableCommands(sink.datagrams[0]).single().seq)
        assertEquals(2, parseReliableCommands(sink.datagrams[1]).single().seq)

        // Also test full-slab overflow (256 slots filled, 257th triggers ordered fallback).
        val fullClient = connectedClient()
        val fullSink = RecordingDatagramSink()
        repeat(EnetReliableSlab.SLOT_CAPACITY) {
            assertTrue(fullClient.queueReliable(small, 0, small.size, fullSink))
        }
        val datagramsBeforeOverflow = fullSink.datagrams.size
        assertTrue(fullClient.queueReliable(small, 0, small.size, fullSink))
        assertEquals(1, fullClient.slabFallbackCount)
        assertTrue("pending slab flushed before 257th fallback", fullSink.datagrams.size >= datagramsBeforeOverflow + 1)
        val allSeqs = fullSink.datagrams.flatMap(::parseReliableCommands).map(ParsedReliableCmd::seq)
        assertEquals((1..EnetReliableSlab.SLOT_CAPACITY + 1).toList(), allSeqs)
    }

    @Test
    fun `wipeBuffers zeroes slab storage, flush buffer, and retransmit scratch`() {
        val slab = EnetReliableSlab()
        val payload = ByteArray(32) { 0x7F }
        val idx = slab.allocateSlot(0, 1, EnetProtocol.SEND_RELIABLE_HEADER_LEN + payload.size, 100L, 500L)
        assertTrue(idx >= 0)
        slab.writeReliableCommand(idx, 1, payload, 0, payload.size)
        slab.flushBuffer[0] = 0x55
        slab.flushLength = 10
        val scratchLen = slab.wrapSlotIntoRetransmitScratch(idx, 1, 1, 100L)
        assertTrue(scratchLen > EnetProtocol.FULL_HEADER_LEN)

        slab.wipe()

        assertEquals(0, slab.activeCount)
        assertEquals(EnetReliableSlab.SLOT_CAPACITY, slab.freeCount)
        assertEquals(0, slab.flushLength)
        assertTrue(slab.storage.all { it == 0.toByte() })
        assertTrue(slab.flushBuffer.all { it == 0.toByte() })
        assertTrue(slab.retransmitScratch.all { it == 0.toByte() })
    }

    @Test
    fun `N1 compound datagrams with ACK plus trailing reliable, ping, or disconnect never take ACK-only drop path`() {
        val client = connectedClient()
        val sink = RecordingDatagramSink()
        val payload = ByteArray(24) { 0x55 }
        now = 2_000L
        assertTrue(client.queueReliable(payload, 0, payload.size, sink))
        client.flushPending(sink)
        assertTrue(client.hasPendingReliable(EnetClient.DATA_CHANNEL, 1))

        // Compound 1: ACK(seq=1) + SEND_RELIABLE(host seq=1).
        val hostPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val wRel =
            EnetWriter(
                EnetProtocol.FULL_HEADER_LEN +
                    EnetProtocol.ACKNOWLEDGE_LEN +
                    EnetProtocol.SEND_RELIABLE_HEADER_LEN +
                    hostPayload.size,
            )
        wRel.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
        wRel.u16(2_005)
        commandHeader(wRel, EnetProtocol.COMMAND_ACKNOWLEDGE, EnetClient.DATA_CHANNEL, 1)
        wRel.u16(1)
        wRel.u16(2_000)
        commandHeader(wRel, EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE, EnetClient.DATA_CHANNEL, 1)
        wRel.u16(hostPayload.size)
        wRel.bytes(hostPayload)

        now = 2_010L
        val acksForRel = client.onDatagram(wRel.toByteArray())
        assertFalse("ACK inside compound datagram must still retire slab slot 1", client.hasPendingReliable(EnetClient.DATA_CHANNEL, 1))
        assertEquals("trailing SEND_RELIABLE must be acknowledged", 1, acksForRel.size)
        assertEquals("trailing SEND_RELIABLE payload must be delivered", 1, client.received.size)
        assertTrue(client.received.removeFirst().contentEquals(hostPayload))

        // Compound 2: ACK + PING (8B + 4B = 12B, not divisible by 8).
        val wPing = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.ACKNOWLEDGE_LEN + EnetProtocol.PING_LEN)
        wPing.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
        wPing.u16(2_015)
        commandHeader(wPing, EnetProtocol.COMMAND_ACKNOWLEDGE, EnetClient.DATA_CHANNEL, 1)
        wPing.u16(1)
        wPing.u16(2_000)
        commandHeader(wPing, EnetProtocol.COMMAND_PING or EnetProtocol.FLAG_ACKNOWLEDGE, EnetProtocol.SYSTEM_CHANNEL, 2)
        val acksForPing = client.onDatagram(wPing.toByteArray())
        assertEquals("trailing PING must be acknowledged", 1, acksForPing.size)

        // Compound 3: ACK + DISCONNECT (8B + 8B = 16B — divisible by 8, must still reject ACK-only fast path!).
        val wDisc = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.ACKNOWLEDGE_LEN + EnetProtocol.DISCONNECT_LEN)
        wDisc.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (SLAB_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
        wDisc.u16(2_020)
        commandHeader(wDisc, EnetProtocol.COMMAND_ACKNOWLEDGE, EnetClient.DATA_CHANNEL, 1)
        wDisc.u16(1)
        wDisc.u16(2_000)
        commandHeader(wDisc, EnetProtocol.COMMAND_DISCONNECT or EnetProtocol.FLAG_UNSEQUENCED, EnetProtocol.SYSTEM_CHANNEL, 0)
        wDisc.u32(0)
        assertTrue(client.onDatagram(wDisc.toByteArray()).isEmpty())
        assertEquals("trailing DISCONNECT must disconnect client", EnetClient.State.DISCONNECTED, client.state)
    }

    @Test
    fun `zero-allocation law for slab queueReliable, flushPending, ACK-only onDatagram, and idle tickInto`() {
        val cycle = freshAppInstanceOf(ZeroAllocSlabCycle::class.java) as Runnable
        repeat(5) { cycle.run() }
        val allocated = fewestAllocatedBytesDuring(5, cycle::run)
        assertEquals("expected 0 bytes allocated across 100 slab send+flush+ack+tick cycles", 0L, allocated)
    }
}
