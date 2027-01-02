// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight.enet

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What one link did, for the session log. */
data class EnetLinkStats(
    val acksSent: Int,
    val retransmits: Int,
    val unknownCommands: Int,
    /** Reliable commands that arrived ahead of their turn and waited for the gap to fill. */
    val heldOutOfOrder: Int,
)

/** Primitive millisecond clock so ENet and Moonlight ticks never box `Long`. */
fun interface MillisClock {
    fun nowMs(): Long
}

/**
 * A minimal ENet client: the connect handshake, reliable send/receive on
 * channel 0, acknowledgements, ping and disconnect. Ported to pure Kotlin from
 * the MIT-licensed cgutman/enet C source (host.c, peer.c, protocol.c; the fork
 * Wolf pins). Fragmentation and unsequenced delivery are not *produced* by this
 * client, because the Moonlight control payloads are all small single-fragment
 * reliable messages. They are still parsed on receive, along with every other
 * command number, for the reason spelled out in [onDatagram].
 *
 * The class is a PURE state machine so it unit-tests against handcrafted
 * protocol bytes with no socket. [connect], [sendReliable], [onDatagram] and
 * [tick] return the datagrams the transport must send; delivered host payloads
 * queue in [received]. A monotonic clock is injected so retransmit and ping
 * timing are deterministic in tests.
 *
 * NOT THREAD SAFE. One session's calls must be serialized by its owner; see
 * [com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession].
 */
class EnetClient(
    private val connectData: Int,
    private val clock: MillisClock,
    private val random: () -> Int = DEFAULT_RANDOM,
) {
    enum class State { CONNECTING, CONNECTED, DISCONNECTED }

    /** Zero-allocation datagram output sink for coalesced turns and slab retransmits. */
    fun interface DatagramSink {
        fun send(
            datagram: ByteArray,
            length: Int,
        )
    }

    var state: State = State.DISCONNECTED
        private set

    /** Why the client gave up, for the session log. Null while healthy. */
    var disconnectReason: String? = null
        private set

    /** Reliable payloads delivered by the host (the encrypted control events). */
    val received: ArrayDeque<ByteArray> = ArrayDeque()

    private var acksSent = 0
    private var retransmits = 0
    private var unknownCommands = 0
    private var heldOutOfOrder = 0

    /** The counters the session logs, so a live run says what the link actually did. */
    val stats: EnetLinkStats get() = EnetLinkStats(acksSent, retransmits, unknownCommands, heldOutOfOrder)

    val acksSentCount: Int get() = acksSent
    val retransmitsCount: Int get() = retransmits
    val unknownCommandsCount: Int get() = unknownCommands

    // Our peer identity. incomingPeerId is our slot (0); outgoingPeerId is the
    // host's id for us, learned from VERIFY_CONNECT.
    private val incomingPeerId = 0
    private var outgoingPeerId = EnetProtocol.MAXIMUM_PEER_ID
    private var incomingSessionId = EnetProtocol.SESSION_ID_UNSET
    private var outgoingSessionId = EnetProtocol.SESSION_ID_UNSET
    private var connectId = 0
    private var mtu = EnetProtocol.DEFAULT_MTU
    private var windowSize = EnetProtocol.MAXIMUM_WINDOW_SIZE

    // Channel-0 outgoing reliable sequence (the connect uses the system channel 0xFF).
    private var channelReliableSeq = 0
    private var systemReliableSeq = 0

    // The highest channel-0 reliable seq delivered so far. A retransmitted host
    // command is acked again but not delivered twice; one ahead of its turn waits
    // in heldReliable until the gap fills, as the fork's reliable windows gate it.
    private var incomingReliableSeq = 0
    private val heldReliable = HashMap<Int, ByteArray>()

    private var lastReceiveMs = 0L
    private var lastPingMs = 0L

    // Round-trip bookkeeping, mirroring enet_protocol_handle_acknowledge. The
    // retransmission timeout is derived from these, not from a fixed constant.
    private var roundTripTimeMs = EnetProtocol.DEFAULT_ROUND_TRIP_TIME_MS.toLong()
    private var roundTripTimeVarianceMs = 0L
    private var sampledRtt = false

    val roundTripMs: Long? get() = if (sampledRtt) roundTripTimeMs else null
    val hasSampledRtt: Boolean get() = sampledRtt
    val sampledRoundTripMs: Long get() = roundTripTimeMs

    /**
     * The send time of the oldest reliable command still waiting for its
     * acknowledgement, or 0 when nothing is overdue. Reset by ANY acknowledgement,
     * exactly as protocol.c does: it is the clock the give-up rule runs on.
     */
    private var earliestTimeoutMs = 0L

    private class Outgoing(
        val channelId: Int,
        val reliableSeq: Int,
        val command: ByteArray,
        var sentAtMs: Long,
        var sendAttempts: Int,
        var roundTripTimeout: Long,
    )

    // Preallocated hot-path retransmit slab and per-turn coalescing flush buffer.
    private val slab = EnetReliableSlab()

    // Fallback reliable commands awaiting acknowledgement (CONNECT, PING, or slab overflow).
    private val sentReliable = LinkedHashMap<Long, Outgoing>()

    internal val slabFallbackCount: Int get() = slab.fallbackCount

    internal val lastChannelReliableSeq: Int get() = channelReliableSeq and EnetProtocol.U16_MASK

    internal fun hasPendingReliable(
        channelId: Int,
        reliableSeq: Int,
    ): Boolean = slab.hasPending(channelId, reliableSeq) || sentReliable.containsKey(key(channelId, reliableSeq))

    /** Begin the handshake: returns the CONNECT datagram to send. */
    fun connect(): ByteArray {
        slab.wipe()
        state = State.CONNECTING
        disconnectReason = null
        connectId = random()
        systemReliableSeq = 1
        val now = clock.nowMs()
        lastReceiveMs = now
        lastPingMs = now
        return trackAndWrap(EnetProtocol.SYSTEM_CHANNEL, systemReliableSeq, buildConnect(), now)
    }

    /**
     * Queue a reliable payload on channel 0 and return the datagram to send.
     * Returns null when not connected, so the caller drops input for a dead
     * session rather than framing into the void.
     */
    fun sendReliable(payload: ByteArray): ByteArray? {
        if (state != State.CONNECTED) return null
        channelReliableSeq = (channelReliableSeq + 1) and EnetProtocol.U16_MASK
        val seq = channelReliableSeq
        return trackAndWrap(DATA_CHANNEL, seq, buildSendReliable(seq, payload), clock.nowMs())
    }

    /**
     * Zero-allocation hot path: queues one reliable payload slice on channel 0 into the
     * preallocated retransmit slab and coalescing datagram buffer. Flushes early via [sink] only
     * when appending would exceed the negotiated peer MTU or on slab overflow fallback.
     */
    internal fun queueReliable(
        payload: ByteArray,
        offset: Int,
        length: Int,
        sink: DatagramSink,
    ): Boolean {
        if (state != State.CONNECTED) return false
        val commandLength = EnetProtocol.SEND_RELIABLE_HEADER_LEN + length
        val mtuLimit = minOf(mtu, EnetReliableSlab.FLUSH_BUFFER_BYTES)
        if (slab.flushLength > EnetProtocol.FULL_HEADER_LEN && slab.flushLength + commandLength > mtuLimit) {
            flushPending(sink)
        }
        channelReliableSeq = (channelReliableSeq + 1) and EnetProtocol.U16_MASK
        val seq = channelReliableSeq
        val now = if (slab.flushLength > 0) slab.flushTimeMs else clock.nowMs()
        val slotIdx = slab.allocateSlot(DATA_CHANNEL, seq, commandLength, now, peerRoundTripTimeout())
        if (slotIdx >= 0) {
            slab.writeReliableCommand(slotIdx, seq, payload, offset, length)
            appendSlabCommandToFlush(slotIdx, commandLength, now, mtuLimit, sink)
            return true
        }
        return queueReliableFallback(seq, payload, offset, length, now, sink)
    }

    /**
     * Flushes any buffered slab commands if appending [bytesNeeded] would exceed the peer MTU, so
     * multi-command atomic sequences (e.g. controller replug) land in one coalesced UDP datagram.
     */
    internal fun reserveFlushRoom(
        bytesNeeded: Int,
        sink: DatagramSink,
    ) {
        val mtuLimit = minOf(mtu, EnetReliableSlab.FLUSH_BUFFER_BYTES)
        if (slab.flushLength > EnetProtocol.FULL_HEADER_LEN && slab.flushLength + bytesNeeded > mtuLimit) {
            flushPending(sink)
        }
    }

    /**
     * Queues two reliable payloads atomically (e.g. Moonlight controller replug: unplug + arrival)
     * in consecutive ENet sequences and in one coalesced UDP datagram whenever both fit in MTU.
     */
    internal fun queueReliablePair(
        first: ByteArray,
        firstLen: Int,
        second: ByteArray,
        secondLen: Int,
        sink: DatagramSink,
    ): Boolean {
        if (state != State.CONNECTED) return false
        val pairLength = EnetProtocol.SEND_RELIABLE_HEADER_LEN * 2 + firstLen + secondLen
        reserveFlushRoom(pairLength, sink)
        return queueReliable(first, 0, firstLen, sink) && queueReliable(second, 0, secondLen, sink)
    }

    /** Emits any coalesced commands accumulated during the current turn in one datagram send. */
    internal fun flushPending(sink: DatagramSink) {
        val length = slab.flushLength
        if (length > EnetProtocol.FULL_HEADER_LEN) {
            slab.flushLength = 0
            sink.send(slab.flushBuffer, length)
        }
    }

    /** Zeroes all cached outbound/inbound ciphertext buffers and clears pending reliable state. */
    internal fun wipeBuffers() {
        slab.wipe()
        for (cmd in sentReliable.values) cmd.command.fill(0)
        sentReliable.clear()
        for (bytes in heldReliable.values) bytes.fill(0)
        heldReliable.clear()
        while (received.isNotEmpty()) received.removeFirst().fill(0)
    }

    private fun beginFlushHeader(nowMs: Long) {
        slab.writeHeaderTo(slab.flushBuffer, outgoingPeerId, outgoingSessionId, nowMs)
        slab.flushLength = EnetProtocol.FULL_HEADER_LEN
        slab.flushTimeMs = nowMs
    }

    private fun appendSlabCommandToFlush(
        slotIdx: Int,
        commandLength: Int,
        nowMs: Long,
        mtuLimit: Int,
        sink: DatagramSink,
    ) {
        if (slab.flushLength == 0) {
            beginFlushHeader(nowMs)
        } else if (slab.flushLength + commandLength > mtuLimit && slab.flushLength > EnetProtocol.FULL_HEADER_LEN) {
            flushPending(sink)
            beginFlushHeader(nowMs)
        }
        if (slab.flushLength + commandLength <= EnetReliableSlab.FLUSH_BUFFER_BYTES) {
            System.arraycopy(slab.storage, slab.slotOffset(slotIdx), slab.flushBuffer, slab.flushLength, commandLength)
            slab.flushLength += commandLength
        }
    }

    private fun queueReliableFallback(
        seq: Int,
        payload: ByteArray,
        offset: Int,
        length: Int,
        nowMs: Long,
        sink: DatagramSink,
    ): Boolean {
        slab.fallbackCount += 1
        val copy = if (offset == 0 && length == payload.size) payload else payload.copyOfRange(offset, offset + length)
        val datagram = trackAndWrap(DATA_CHANNEL, seq, buildSendReliable(seq, copy), nowMs)
        // Flush any slab-buffered commands ahead of this fallback datagram to preserve wire order.
        flushPending(sink)
        sink.send(datagram, datagram.size)
        return true
    }

    /** Graceful DISCONNECT (unsequenced, matches enet_peer_disconnect_now). */
    fun disconnect(): ByteArray? {
        if (state == State.DISCONNECTED) return null
        state = State.DISCONNECTED
        disconnectReason = disconnectReason ?: "local teardown"
        val command =
            EnetWriter(EnetProtocol.DISCONNECT_LEN)
                .also {
                    commandHeader(
                        it,
                        EnetProtocol.COMMAND_DISCONNECT or EnetProtocol.FLAG_UNSEQUENCED,
                        EnetProtocol.SYSTEM_CHANNEL,
                        0,
                    )
                    it.u32(0) // disconnect data
                }.toByteArray()
        return wrapRaw(command, clock.nowMs())
    }

    private class DatagramHeader(
        val peerId: Int,
        val sessionId: Int,
        val sentTime: Int,
        val hasSentTime: Boolean,
    )

    // Null means this client cannot read the datagram: it announces compression, which this
    // client never negotiates, or it is truncated where the sent-time field should be. The buffer
    // is left positioned on the first command either way.
    private fun readDatagramHeader(buf: ByteBuffer): DatagramHeader? {
        val peerField = buf.short.toInt() and EnetProtocol.U16_MASK
        val compressed = peerField and EnetProtocol.HEADER_FLAG_COMPRESSED != 0
        if (compressed) return null
        val peerId = peerField and EnetProtocol.MAXIMUM_PEER_ID
        val sessionId = (peerField and EnetProtocol.HEADER_SESSION_MASK) ushr EnetProtocol.HEADER_SESSION_SHIFT
        val hasSentTime = peerField and EnetProtocol.HEADER_FLAG_SENT_TIME != 0
        if (!hasSentTime) return DatagramHeader(peerId, sessionId, 0, false)
        if (buf.remaining() < Short.SIZE_BYTES) return null
        return DatagramHeader(peerId, sessionId, buf.short.toInt() and EnetProtocol.U16_MASK, true)
    }

    /**
     * The host addresses us as the peer we named in CONNECT, or as no peer at all; once
     * VERIFY_CONNECT has assigned the session ids, its datagrams also have to carry our incoming
     * session, and anything else is a stale datagram from an earlier session on this port
     * (protocol.c enet_protocol_handle_incoming_commands).
     */
    private fun headerIsOurs(header: DatagramHeader): Boolean {
        if (header.peerId != incomingPeerId && header.peerId != EnetProtocol.MAXIMUM_PEER_ID) return false
        if (outgoingPeerId >= EnetProtocol.MAXIMUM_PEER_ID) return true
        return header.sessionId == incomingSessionId
    }

    /**
     * Feed a received datagram. Returns any datagrams to send in response
     * (acknowledgements). Delivered host payloads are appended to [received].
     *
     * EVERY COMMAND IN THE DATAGRAM GETS WALKED, not just the ones this client
     * knows what to do with. A peer packs acknowledgements and control commands
     * into one datagram, so a command we cannot measure is not one command
     * skipped, it is every command behind it in that datagram dropped. This
     * cost us the whole session once already: a live Sunshine host sends a
     * reliable BANDWIDTH_LIMIT (command 10) about a second after the peer
     * connects, off enet_host_bandwidth_throttle's 1000 ms tick. An earlier
     * revision of this parser bailed on it as unsupported and so never
     * acknowledged it. The host's sent-reliable queue then never empties, which
     * both stops its pings and freezes its lastReceiveTime, and
     * enet_protocol_check_timeouts drops the peer ENET_PEER_TIMEOUT_MINIMUM
     * (5000 ms) later. It read as "CLIENT DISCONNECTED about 6.4 seconds in"
     * with controller input flowing right up to the cut.
     */
    fun onDatagram(
        datagram: ByteArray,
        length: Int = datagram.size,
    ): List<ByteArray> {
        val validLen = length >= EnetProtocol.NO_SENT_TIME_HEADER_LEN && length <= datagram.size
        if (!validLen || tryConsumeAckOnlyDatagram(datagram, length)) return emptyList()
        val buf = ByteBuffer.wrap(datagram, 0, length).order(ByteOrder.BIG_ENDIAN)
        val datagramHeader = readDatagramHeader(buf) ?: return emptyList()
        if (!headerIsOurs(datagramHeader)) return emptyList()

        val now = clock.nowMs()
        lastReceiveMs = now
        val acks = mutableListOf<ByteArray>()
        while (buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
            val command = buf.get().toInt() and EnetProtocol.U8_MASK
            val channelId = buf.get().toInt() and EnetProtocol.U8_MASK
            val reliableSeq = buf.short.toInt() and EnetProtocol.U16_MASK
            val header = EnetProtocol.CommandHeader(command, channelId, reliableSeq)
            val keepGoing =
                handleCommand(
                    header,
                    buf,
                    datagramHeader.sentTime,
                    datagramHeader.hasSentTime,
                    acks,
                    now,
                )
            if (!keepGoing) break
        }
        return acks
    }

    // Zero-allocation fast path for inbound ACK-only datagrams (the steady-state 1000+ Hz case).
    private fun tryConsumeAckOnlyDatagram(
        datagram: ByteArray,
        length: Int,
    ): Boolean {
        val peerField = readBeU16(datagram, 0)
        val hasSentTime = peerField and EnetProtocol.HEADER_FLAG_SENT_TIME != 0
        val headerLen = if (hasSentTime) EnetProtocol.FULL_HEADER_LEN else EnetProtocol.NO_SENT_TIME_HEADER_LEN
        val peerId = peerField and EnetProtocol.MAXIMUM_PEER_ID
        val sessionId = (peerField and EnetProtocol.HEADER_SESSION_MASK) ushr EnetProtocol.HEADER_SESSION_SHIFT
        val canFastPath =
            (peerField and EnetProtocol.HEADER_FLAG_COMPRESSED) == 0 &&
                length >= headerLen + EnetProtocol.ACKNOWLEDGE_LEN &&
                headerIdsAreOurs(peerId, sessionId) &&
                isAckOnlyPayload(datagram, headerLen, length)
        if (!canFastPath) return false

        val now = clock.nowMs()
        lastReceiveMs = now
        var pos = headerLen
        while (pos + EnetProtocol.ACKNOWLEDGE_LEN <= length) {
            val channelId = datagram[pos + 1].toInt() and EnetProtocol.U8_MASK
            val recvReliableSeq = readBeU16(datagram, pos + EnetProtocol.COMMAND_HEADER_LEN)
            val recvSentTime = readBeU16(datagram, pos + EnetProtocol.COMMAND_HEADER_LEN + Short.SIZE_BYTES)
            consumeAckFields(channelId, recvReliableSeq, recvSentTime, now)
            pos += EnetProtocol.ACKNOWLEDGE_LEN
        }
        return true
    }

    private fun isAckOnlyPayload(
        datagram: ByteArray,
        startOffset: Int,
        length: Int,
    ): Boolean {
        val payloadBytes = length - startOffset
        if (payloadBytes <= 0 || payloadBytes % EnetProtocol.ACKNOWLEDGE_LEN != 0) return false
        var pos = startOffset
        while (pos < length) {
            val cmd = datagram[pos].toInt() and EnetProtocol.U8_MASK
            val isPlainAck =
                (cmd and EnetProtocol.COMMAND_MASK) == EnetProtocol.COMMAND_ACKNOWLEDGE &&
                    (cmd and EnetProtocol.FLAG_ACKNOWLEDGE) == 0
            if (!isPlainAck) return false
            pos += EnetProtocol.ACKNOWLEDGE_LEN
        }
        return true
    }

    private fun headerIdsAreOurs(
        peerId: Int,
        sessionId: Int,
    ): Boolean {
        if (peerId != incomingPeerId && peerId != EnetProtocol.MAXIMUM_PEER_ID) return false
        if (outgoingPeerId >= EnetProtocol.MAXIMUM_PEER_ID) return true
        return sessionId == incomingSessionId
    }

    private fun readBeU16(
        bytes: ByteArray,
        offset: Int,
    ): Int = ((bytes[offset].toInt() and EnetProtocol.U8_MASK) shl Byte.SIZE_BITS) or (bytes[offset + 1].toInt() and EnetProtocol.U8_MASK)

    /**
     * Advance time: retransmit overdue reliable commands, give up on a peer that
     * has stopped acknowledging, and ping when the link is idle.
     */
    fun tick(): List<ByteArray> {
        val now = clock.nowMs()
        var out: ArrayList<ByteArray>? = null
        if (slab.activeCount > 0) {
            out = collectSlabRetransmits(now, out)
            if (state == State.DISCONNECTED) return out ?: emptyList()
        }
        if (sentReliable.isNotEmpty()) {
            out = collectRetransmits(now, out)
            if (state == State.DISCONNECTED) return out ?: emptyList()
        }
        if (pingIsDue(now)) {
            lastPingMs = now
            val list = out ?: ArrayList<ByteArray>().also { out = it }
            list += buildPing(now)
        }
        return out ?: emptyList()
    }

    /** Zero-allocation tick variant writing overdue slab retransmits and pings directly to [sink]. */
    internal fun tickInto(sink: DatagramSink) {
        val now = clock.nowMs()
        if (slab.activeCount > 0) {
            retransmitSlabInto(now, sink)
            if (state == State.DISCONNECTED) return
        }
        if (sentReliable.isNotEmpty()) {
            retransmitFallbackInto(now, sink)
            if (state == State.DISCONNECTED) return
        }
        if (pingIsDue(now)) {
            lastPingMs = now
            val ping = buildPing(now)
            sink.send(ping, ping.size)
        }
    }

    private fun retransmitSlabInto(
        now: Long,
        sink: DatagramSink,
    ) {
        var idx = 0
        while (idx < slab.activeCount) {
            val slotIdx = slab.activeIndices[idx]
            idx += 1
            val sentAt = slab.slotSentAtMs[slotIdx]
            if (now - sentAt < slab.slotRtoMs[slotIdx]) continue
            if (earliestTimeoutMs == 0L || sentAt < earliestTimeoutMs) earliestTimeoutMs = sentAt
            val attempts = slab.slotAttempts[slotIdx]
            if (hasTimedOutAttempts(attempts, now)) {
                giveUpOnSlot(slab.slotChannel[slotIdx], slab.slotSeq[slotIdx], attempts, now)
                return
            }
            slab.slotRtoMs[slotIdx] = retryTimeoutFor(attempts)
            slab.slotAttempts[slotIdx] = attempts + 1
            slab.slotSentAtMs[slotIdx] = now
            retransmits += 1
            val len = slab.wrapSlotIntoRetransmitScratch(slotIdx, outgoingPeerId, outgoingSessionId, now)
            sink.send(slab.retransmitScratch, len)
        }
    }

    private fun retransmitFallbackInto(
        now: Long,
        sink: DatagramSink,
    ) {
        for (cmd in sentReliable.values) {
            if (now - cmd.sentAtMs < cmd.roundTripTimeout) continue
            if (earliestTimeoutMs == 0L || cmd.sentAtMs < earliestTimeoutMs) earliestTimeoutMs = cmd.sentAtMs
            if (hasTimedOut(cmd, now)) {
                giveUpOn(cmd, now)
                return
            }
            val datagram = retransmit(cmd, now)
            sink.send(datagram, datagram.size)
        }
    }

    private fun collectSlabRetransmits(
        now: Long,
        existing: ArrayList<ByteArray>?,
    ): ArrayList<ByteArray>? {
        var out = existing
        var idx = 0
        while (idx < slab.activeCount) {
            val slotIdx = slab.activeIndices[idx]
            idx += 1
            val sentAt = slab.slotSentAtMs[slotIdx]
            if (now - sentAt < slab.slotRtoMs[slotIdx]) continue
            if (earliestTimeoutMs == 0L || sentAt < earliestTimeoutMs) earliestTimeoutMs = sentAt
            val attempts = slab.slotAttempts[slotIdx]
            if (hasTimedOutAttempts(attempts, now)) {
                giveUpOnSlot(slab.slotChannel[slotIdx], slab.slotSeq[slotIdx], attempts, now)
                return out
            }
            slab.slotRtoMs[slotIdx] = retryTimeoutFor(attempts)
            slab.slotAttempts[slotIdx] = attempts + 1
            slab.slotSentAtMs[slotIdx] = now
            retransmits += 1
            val len = slab.wrapSlotIntoRetransmitScratch(slotIdx, outgoingPeerId, outgoingSessionId, now)
            val list = out ?: ArrayList<ByteArray>().also { out = it }
            list += slab.retransmitScratch.copyOf(len)
        }
        return out
    }

    private fun collectRetransmits(
        now: Long,
        existing: ArrayList<ByteArray>?,
    ): ArrayList<ByteArray>? {
        var out = existing
        for (cmd in sentReliable.values) {
            if (now - cmd.sentAtMs < cmd.roundTripTimeout) continue
            if (earliestTimeoutMs == 0L || cmd.sentAtMs < earliestTimeoutMs) earliestTimeoutMs = cmd.sentAtMs
            if (hasTimedOut(cmd, now)) {
                giveUpOn(cmd, now)
                return out
            }
            val list = out ?: ArrayList<ByteArray>().also { out = it }
            list += retransmit(cmd, now)
        }
        return out
    }

    private fun giveUp(reason: String) {
        state = State.DISCONNECTED
        disconnectReason = reason
    }

    private fun giveUpOn(
        cmd: Outgoing,
        now: Long,
    ) = giveUpOnSlot(cmd.channelId, cmd.reliableSeq, cmd.sendAttempts, now)

    private fun giveUpOnSlot(
        channelId: Int,
        reliableSeq: Int,
        sendAttempts: Int,
        now: Long,
    ) {
        val place = "channel $channelId seq $reliableSeq"
        giveUp("peer stopped acknowledging: $place unacked for ${now - earliestTimeoutMs} ms over $sendAttempts sends")
    }

    // Re-wrapped rather than replayed: the header's sent time is what the peer echoes back to
    // measure the round trip, so a stale one poisons its RTT. The timeout scales by the attempts
    // BEFORE this resend, as the fork recomputes it before it requeues the command: the first
    // resend waits one base timeout, the second one more, the third two.
    private fun retransmit(
        cmd: Outgoing,
        now: Long,
    ): ByteArray {
        cmd.roundTripTimeout = retryTimeoutFor(cmd.sendAttempts)
        cmd.sendAttempts += 1
        cmd.sentAtMs = now
        retransmits += 1
        return wrapRaw(cmd.command, now)
    }

    // Only while connected, and only once the link has been quiet in both directions: a peer that
    // is still talking needs no keepalive.
    private fun pingIsDue(now: Long): Boolean =
        state == State.CONNECTED &&
            now - lastReceiveMs >= EnetProtocol.PING_INTERVAL_MS &&
            now - lastPingMs >= EnetProtocol.PING_INTERVAL_MS

    /**
     * protocol.c enet_protocol_check_timeouts: give up either after
     * timeoutMaximum outright, or after timeoutMinimum once the command has been
     * resent enough times that the doubling window has passed timeoutLimit.
     */
    private fun hasTimedOut(
        cmd: Outgoing,
        now: Long,
    ): Boolean = hasTimedOutAttempts(cmd.sendAttempts, now)

    private fun hasTimedOutAttempts(
        sendAttempts: Int,
        now: Long,
    ): Boolean {
        val waited = now - earliestTimeoutMs
        if (waited >= EnetProtocol.TIMEOUT_MAXIMUM_MS) return true
        val attemptWindow = 1L shl (sendAttempts - 1).coerceIn(0, MAX_ATTEMPT_SHIFT)
        return attemptWindow >= EnetProtocol.TIMEOUT_LIMIT && waited >= EnetProtocol.TIMEOUT_MINIMUM_MS
    }

    /** The peer-level retransmission timeout, scaled by how often we have resent. */
    private fun retryTimeoutFor(sendAttempts: Int): Long {
        val base = peerRoundTripTimeout()
        val scale = if (sendAttempts < EnetProtocol.TIMEOUT_LIMIT) sendAttempts else EnetProtocol.TIMEOUT_LIMIT
        return base * scale.coerceAtLeast(1)
    }

    private fun peerRoundTripTimeout(): Long {
        val variance = RTT_VARIANCE_WEIGHT * maxOf(1L, roundTripTimeVarianceMs)
        val timeout = roundTripTimeMs + minOf(roundTripTimeMs, variance)
        return timeout.coerceIn(1L, (EnetProtocol.TIMEOUT_MAXIMUM_MS / RTO_CAP_DIVISOR).toLong())
    }

    // One command: measure it, read its parts, act on the ones that matter, acknowledge it if it
    // asks. False ends the walk, as protocol.c's commandError does.
    private fun handleCommand(
        header: EnetProtocol.CommandHeader,
        buf: ByteBuffer,
        sentTime: Int,
        hasSentTime: Boolean,
        acks: MutableList<ByteArray>,
        now: Long,
    ): Boolean {
        val number = header.commandNumber
        val fixed = sizeForCommand(number)
        if (fixed == 0) {
            unknownCommands += 1
            return false
        }
        val parts = readCommand(number, fixed, buf) ?: return false
        if (!act(number, header, parts, now)) return false
        return acknowledgeIfAsked(header, sentTime, hasSentTime, acks)
    }

    private class CommandParts(
        val body: ByteArray,
        val payload: ByteArray,
    )

    // Null when the datagram is cut inside the command's fixed body or its counted payload.
    private fun readCommand(
        number: Int,
        fixed: Int,
        buf: ByteBuffer,
    ): CommandParts? {
        val bodyLen = fixed - EnetProtocol.COMMAND_HEADER_LEN
        if (buf.remaining() < bodyLen) return null
        val body = ByteArray(bodyLen).also { if (bodyLen > 0) buf.get(it) }
        val payload = readPayload(number, body, buf) ?: return null
        return CommandParts(body, payload)
    }

    // Whether the walk may go on: protocol.c abandons the datagram on a VERIFY_CONNECT it refuses
    // and on a reliable send it cannot queue.
    private fun act(
        number: Int,
        header: EnetProtocol.CommandHeader,
        parts: CommandParts,
        now: Long,
    ): Boolean =
        when (number) {
            EnetProtocol.COMMAND_VERIFY_CONNECT -> consumeVerifyConnect(parts.body)
            EnetProtocol.COMMAND_ACKNOWLEDGE -> consumeAcknowledge(header, parts.body, now)
            EnetProtocol.COMMAND_SEND_RELIABLE -> deliverReliable(header, parts.payload)
            EnetProtocol.COMMAND_DISCONNECT -> giveUp("peer sent DISCONNECT").let { true }
            // PING, the throttle/bandwidth advisories and the delivery modes this
            // client does not produce all need nothing beyond the acknowledgement,
            // which is the whole point of measuring them correctly.
            else -> true
        }

    // protocol.c refuses to acknowledge a command that arrived without a sent time and abandons
    // the rest of the datagram; keep to that so both ends agree on what was and was not acknowledged.
    private fun acknowledgeIfAsked(
        header: EnetProtocol.CommandHeader,
        sentTime: Int,
        hasSentTime: Boolean,
        acks: MutableList<ByteArray>,
    ): Boolean {
        if (!header.wantsAck) return true
        if (!hasSentTime) return false
        acks += buildAcknowledge(header, sentTime)
        acksSent += 1
        return true
    }

    /**
     * Consume the `dataLength`-counted payload the SEND_* commands carry after
     * their fixed header. Returns an empty array for the commands that carry
     * none, or null when the datagram is truncated.
     */
    private fun readPayload(
        commandNumber: Int,
        body: ByteArray,
        buf: ByteBuffer,
    ): ByteArray? {
        val offset = dataLengthOffset(commandNumber)
        if (offset < 0) return EMPTY
        val at = offset - EnetProtocol.COMMAND_HEADER_LEN
        if (at + Short.SIZE_BYTES > body.size) return null
        val highByte = body[at].toInt() and EnetProtocol.U8_MASK
        val lowByte = body[at + 1].toInt() and EnetProtocol.U8_MASK
        val dataLength = (highByte shl Byte.SIZE_BITS) or lowByte
        if (buf.remaining() < dataLength) return null
        return ByteArray(dataLength).also { if (dataLength > 0) buf.get(it) }
    }

    /**
     * The host's answer to CONNECT: its id for us, the session ids, and a smaller MTU or window
     * if it wants one. protocol.c refuses a reply whose channel count, throttle parameters or
     * connect id are not ours (enet_protocol_handle_verify_connect zombies the peer), and a
     * second copy once the link is up changes nothing, though it is still acknowledged.
     */
    private fun consumeVerifyConnect(body: ByteArray): Boolean {
        if (state != State.CONNECTING) return true
        val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
        val peerId = buf.short.toInt() and EnetProtocol.U16_MASK
        val theirIncomingSessionId = buf.get().toInt() and EnetProtocol.U8_MASK
        val theirOutgoingSessionId = buf.get().toInt() and EnetProtocol.U8_MASK
        val theirMtu = buf.int
        val theirWindow = buf.int
        val channelCount = buf.int
        buf.int // incomingBandwidth
        buf.int // outgoingBandwidth
        val throttleMatches =
            buf.int == EnetProtocol.PACKET_THROTTLE_INTERVAL &&
                buf.int == EnetProtocol.PACKET_THROTTLE_ACCELERATION &&
                buf.int == EnetProtocol.PACKET_THROTTLE_DECELERATION
        val channelsOpen = channelCount in EnetProtocol.PROTOCOL_MINIMUM_CHANNEL_COUNT..EnetProtocol.PROTOCOL_MAXIMUM_CHANNEL_COUNT
        if (!channelsOpen || !throttleMatches || buf.int != connectId) {
            giveUp("VERIFY_CONNECT names another connection")
            return false
        }
        outgoingPeerId = peerId
        incomingSessionId = theirIncomingSessionId
        outgoingSessionId = theirOutgoingSessionId
        if (theirMtu in EnetProtocol.PROTOCOL_MINIMUM_MTU..EnetProtocol.PROTOCOL_MAXIMUM_MTU && theirMtu < mtu) {
            mtu = theirMtu
        }
        if (theirWindow in EnetProtocol.MINIMUM_WINDOW_SIZE..EnetProtocol.MAXIMUM_WINDOW_SIZE && theirWindow < windowSize) {
            windowSize = theirWindow
        }
        // The host acked our CONNECT by sending VERIFY_CONNECT; clear it and go live.
        sentReliable.remove(key(EnetProtocol.SYSTEM_CHANNEL, systemReliableSeq))
        earliestTimeoutMs = 0
        state = State.CONNECTED
        return true
    }

    private fun consumeAcknowledge(
        header: EnetProtocol.CommandHeader,
        body: ByteArray,
        now: Long,
    ): Boolean {
        val recvReliableSeq = readBeU16(body, 0)
        val recvSentTime = readBeU16(body, Short.SIZE_BYTES)
        consumeAckFields(header.channelId, recvReliableSeq, recvSentTime, now)
        return true
    }

    private fun consumeAckFields(
        channelId: Int,
        recvReliableSeq: Int,
        recvSentTime: Int,
        now: Long,
    ) {
        val slabSentAt = slab.acknowledge(channelId, recvReliableSeq)
        val acked = if (slabSentAt < 0L) sentReliable.remove(key(channelId, recvReliableSeq)) else null
        // An acknowledgement is the only thing that proves the peer is still
        // there, so it clears the give-up clock outright (protocol.c does the same).
        earliestTimeoutMs = 0
        val echoedSample = ((now.toInt() - recvSentTime) and EnetProtocol.U16_MASK).toLong()
        val sample =
            when {
                slabSentAt >= 0L -> now - slabSentAt
                acked != null -> now - acked.sentAtMs
                else -> echoedSample
            }
        sampleRoundTrip(sample)
    }

    /**
     * enet_protocol_handle_acknowledge's smoothed round-trip estimate, rounded the way
     * cgutman/enet rounds it: every step rounds UP (`(diff + 7) / 8`, `(diff + 3) / 4`).
     * Upstream lsalzman/enet truncates instead; the host runs the fork.
     */
    private fun sampleRoundTrip(rawSample: Long) {
        val sample = rawSample.coerceIn(1L, EnetProtocol.TIMEOUT_MAXIMUM_MS.toLong())
        if (!sampledRtt) {
            roundTripTimeMs = sample
            roundTripTimeVarianceMs = ceilDiv(sample, INITIAL_VARIANCE_DIV)
            sampledRtt = true
            return
        }
        roundTripTimeVarianceMs -= ceilDiv(roundTripTimeVarianceMs, VARIANCE_DIV)
        if (sample >= roundTripTimeMs) {
            val diff = sample - roundTripTimeMs
            roundTripTimeVarianceMs += ceilDiv(diff, VARIANCE_DIV)
            roundTripTimeMs += ceilDiv(diff, RTT_DIV)
        } else {
            val diff = roundTripTimeMs - sample
            roundTripTimeVarianceMs += ceilDiv(diff, VARIANCE_DIV)
            roundTripTimeMs -= ceilDiv(diff, RTT_DIV)
        }
    }

    /**
     * A host reliable send. protocol.c abandons the datagram when the link is not up or the
     * channel is not one it opened; otherwise the command is delivered in order on the 16-bit
     * ring, gated as the fork's reliable windows gate it (enet_peer_queue_incoming_command): one
     * already delivered is acked by the caller but not delivered twice, one ahead of its turn
     * waits for the gap to fill, and one outside the free windows is discarded.
     */
    private fun deliverReliable(
        header: EnetProtocol.CommandHeader,
        payload: ByteArray,
    ): Boolean {
        if (state != State.CONNECTED || header.channelId != DATA_CHANNEL) return false
        val reliableSeq = header.reliableSequenceNumber
        if (insideTheFreeWindows(reliableSeq) && !alreadyHave(reliableSeq)) hold(reliableSeq, payload)
        return true
    }

    private fun insideTheFreeWindows(reliableSeq: Int): Boolean {
        val wrapped = if (reliableSeq < incomingReliableSeq) EnetProtocol.RELIABLE_WINDOWS else 0
        val window = reliableSeq / EnetProtocol.RELIABLE_WINDOW_SIZE + wrapped
        val currentWindow = incomingReliableSeq / EnetProtocol.RELIABLE_WINDOW_SIZE
        return window >= currentWindow && window < currentWindow + EnetProtocol.FREE_RELIABLE_WINDOWS - 1
    }

    private fun alreadyHave(reliableSeq: Int): Boolean = reliableSeq == incomingReliableSeq || heldReliable.containsKey(reliableSeq)

    // A command past the ceiling is dropped rather than held: a host that has skipped this many of
    // its own sends is retransmitting them anyway, and the gap's own arrival delivers the rest.
    private fun hold(
        reliableSeq: Int,
        payload: ByteArray,
    ) {
        val distance = (reliableSeq - incomingReliableSeq) and EnetProtocol.U16_MASK
        if (distance > 1) {
            if (heldReliable.size >= HELD_RELIABLE_CEILING) return
            heldOutOfOrder += 1
        }
        heldReliable[reliableSeq] = payload
        deliverHeldInOrder()
    }

    private fun deliverHeldInOrder() {
        var next = heldReliable.remove(nextReliableSeq())
        while (next != null) {
            incomingReliableSeq = nextReliableSeq()
            received.addLast(next)
            next = heldReliable.remove(nextReliableSeq())
        }
    }

    private fun nextReliableSeq(): Int = (incomingReliableSeq + 1) and EnetProtocol.U16_MASK

    private fun buildConnect(): ByteArray {
        val w = EnetWriter(EnetProtocol.CONNECT_LEN)
        commandHeader(
            w,
            EnetProtocol.COMMAND_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE,
            EnetProtocol.SYSTEM_CHANNEL,
            systemReliableSeq,
        )
        w.u16(incomingPeerId)
        w.u8(EnetProtocol.SESSION_ID_UNSET) // incomingSessionId
        w.u8(EnetProtocol.SESSION_ID_UNSET) // outgoingSessionId
        w.u32(mtu)
        w.u32(windowSize)
        w.u32(CHANNEL_COUNT)
        w.u32(0) // incomingBandwidth
        w.u32(0) // outgoingBandwidth
        w.u32(EnetProtocol.PACKET_THROTTLE_INTERVAL)
        w.u32(EnetProtocol.PACKET_THROTTLE_ACCELERATION)
        w.u32(EnetProtocol.PACKET_THROTTLE_DECELERATION)
        w.u32(connectId)
        w.u32(connectData)
        return w.toByteArray()
    }

    private fun buildSendReliable(
        seq: Int,
        payload: ByteArray,
    ): ByteArray {
        val w = EnetWriter(EnetProtocol.SEND_RELIABLE_HEADER_LEN + payload.size)
        commandHeader(w, EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE, DATA_CHANNEL, seq)
        w.u16(payload.size)
        w.bytes(payload)
        return w.toByteArray()
    }

    private fun buildAcknowledge(
        header: EnetProtocol.CommandHeader,
        sentTime: Int,
    ): ByteArray {
        val w = EnetWriter(EnetProtocol.ACKNOWLEDGE_LEN)
        commandHeader(w, EnetProtocol.COMMAND_ACKNOWLEDGE, header.channelId, header.reliableSequenceNumber)
        w.u16(header.reliableSequenceNumber)
        w.u16(sentTime)
        return wrapRaw(w.toByteArray(), clock.nowMs())
    }

    private fun buildPing(now: Long): ByteArray {
        systemReliableSeq += 1
        val w = EnetWriter(EnetProtocol.PING_LEN)
        commandHeader(
            w,
            EnetProtocol.COMMAND_PING or EnetProtocol.FLAG_ACKNOWLEDGE,
            EnetProtocol.SYSTEM_CHANNEL,
            systemReliableSeq,
        )
        return trackAndWrap(EnetProtocol.SYSTEM_CHANNEL, systemReliableSeq, w.toByteArray(), now)
    }

    // Wrap one command in a datagram with the sent-time header.
    private fun wrapRaw(
        command: ByteArray,
        now: Long,
    ): ByteArray {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + command.size)
        val sentTime = now.toInt() and EnetProtocol.U16_MASK
        writeHeader(w, outgoingPeerId, outgoingSessionId, sentTime)
        w.bytes(command)
        return w.toByteArray()
    }

    private fun trackAndWrap(
        channelId: Int,
        reliableSeq: Int,
        command: ByteArray,
        now: Long,
    ): ByteArray {
        sentReliable[key(channelId, reliableSeq)] =
            Outgoing(channelId, reliableSeq, command, now, sendAttempts = 1, roundTripTimeout = peerRoundTripTimeout())
        return wrapRaw(command, now)
    }

    private fun key(
        channelId: Int,
        reliableSeq: Int,
    ): Long = (channelId.toLong() shl Int.SIZE_BITS) or ((reliableSeq and EnetProtocol.U16_MASK).toLong() and U32_MASK)

    private fun ceilDiv(
        value: Long,
        divisor: Int,
    ): Long = (value + divisor - 1) / divisor

    companion object {
        const val DATA_CHANNEL = 0
        private const val CHANNEL_COUNT = 1
        private val EMPTY = ByteArray(0)
        private const val U32_MASK = 0xFFFFFFFFL

        /** The connect id a live client draws; a test injects its own so the host fixture can echo it. */
        val DEFAULT_RANDOM: () -> Int = { (Math.random() * Int.MAX_VALUE).toInt() }

        // Reliable commands kept waiting for a gap. The free windows would allow far more; this is
        // the most a healthy host can plausibly have in flight ahead of one lost command.
        private const val HELD_RELIABLE_CEILING = 64

        // protocol.c caps a command's retransmission timeout at a fifth of the
        // peer's maximum timeout.
        private const val RTO_CAP_DIVISOR = 5

        // Keeps the attempt-window shift inside a Long once a command has been
        // resent absurdly often; by then it has long since passed timeoutLimit.
        private const val MAX_ATTEMPT_SHIFT = 30

        // ENet's fixed-point RTT estimator (cgutman/enet enet_protocol_handle_acknowledge):
        // the retransmit timeout weights the variance by four, the first sample seeds the
        // variance at half itself, and every later sample moves the variance a quarter
        // and the estimate an eighth of the way toward itself, each rounded up.
        private const val RTT_VARIANCE_WEIGHT = 4
        private const val INITIAL_VARIANCE_DIV = 2
        private const val VARIANCE_DIV = 4
        private const val RTT_DIV = 8
    }
}
