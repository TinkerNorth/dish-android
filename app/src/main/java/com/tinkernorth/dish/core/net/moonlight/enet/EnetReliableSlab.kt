// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight.enet

/**
 * Preallocated fixed-capacity reliable-command slab and per-turn coalescing UDP flush buffer for
 * [EnetClient]. Single-owner (serialized under `MoonlightTurnQueue`'s `taken` token in
 * `MoonlightControlSession`).
 *
 * Eliminates all per-packet heap allocations (`EnetWriter`, `ByteBuffer`, `Outgoing`, boxed `Long`
 * keys, `LinkedHashMap.Entry`) on the steady-state hot input send path while supporting coalescing
 * up to `peer.mtu` bytes into a single UDP datagram per turn.
 */
internal class EnetReliableSlab {
    val storage = ByteArray(SLOT_CAPACITY * MAX_COMMAND_BYTES)
    val flushBuffer = ByteArray(FLUSH_BUFFER_BYTES)
    val retransmitScratch = ByteArray(EnetProtocol.FULL_HEADER_LEN + MAX_COMMAND_BYTES)

    val slotChannel = IntArray(SLOT_CAPACITY)
    val slotSeq = IntArray(SLOT_CAPACITY)
    val slotLen = IntArray(SLOT_CAPACITY)
    val slotSentAtMs = LongArray(SLOT_CAPACITY)
    val slotAttempts = IntArray(SLOT_CAPACITY)
    val slotRtoMs = LongArray(SLOT_CAPACITY)
    val activeIndices = IntArray(SLOT_CAPACITY)

    private val slotActive = BooleanArray(SLOT_CAPACITY)
    private val freeStack = IntArray(SLOT_CAPACITY) { SLOT_CAPACITY - 1 - it }

    var freeCount: Int = SLOT_CAPACITY
        private set
    var activeCount: Int = 0
        private set
    var flushLength: Int = 0
    var flushTimeMs: Long = 0L
    var fallbackCount: Int = 0

    fun slotOffset(slotIndex: Int): Int = slotIndex * MAX_COMMAND_BYTES

    fun allocateSlot(
        channelId: Int,
        reliableSeq: Int,
        commandLength: Int,
        sentAtMs: Long,
        roundTripTimeout: Long,
    ): Int {
        if (commandLength > MAX_COMMAND_BYTES || freeCount <= 0) return NO_SLOT
        freeCount -= 1
        val slotIndex = freeStack[freeCount]
        slotActive[slotIndex] = true
        slotChannel[slotIndex] = channelId
        slotSeq[slotIndex] = reliableSeq and EnetProtocol.U16_MASK
        slotLen[slotIndex] = commandLength
        slotSentAtMs[slotIndex] = sentAtMs
        slotAttempts[slotIndex] = 1
        slotRtoMs[slotIndex] = roundTripTimeout
        activeIndices[activeCount] = slotIndex
        activeCount += 1
        return slotIndex
    }

    /**
     * Acknowledges and frees the matching pending command, returning its original `sentAtMs` or
     * [NOT_FOUND_TIME] if no active slab slot matches `(channelId, reliableSeq)`.
     */
    fun acknowledge(
        channelId: Int,
        reliableSeq: Int,
    ): Long {
        val maskedSeq = reliableSeq and EnetProtocol.U16_MASK
        var idx = 0
        while (idx < activeCount) {
            val slotIndex = activeIndices[idx]
            if (slotChannel[slotIndex] == channelId && slotSeq[slotIndex] == maskedSeq) {
                val sentAt = slotSentAtMs[slotIndex]
                slotActive[slotIndex] = false
                freeStack[freeCount] = slotIndex
                freeCount += 1
                activeCount -= 1
                if (idx < activeCount) {
                    activeIndices[idx] = activeIndices[activeCount]
                }
                return sentAt
            }
            idx += 1
        }
        return NOT_FOUND_TIME
    }

    fun hasPending(
        channelId: Int,
        reliableSeq: Int,
    ): Boolean {
        val maskedSeq = reliableSeq and EnetProtocol.U16_MASK
        var idx = 0
        while (idx < activeCount) {
            val slotIndex = activeIndices[idx]
            if (slotChannel[slotIndex] == channelId && slotSeq[slotIndex] == maskedSeq) return true
            idx += 1
        }
        return false
    }

    fun writeReliableCommand(
        slotIndex: Int,
        reliableSeq: Int,
        payload: ByteArray,
        payloadOffset: Int,
        payloadLength: Int,
    ) {
        val base = slotOffset(slotIndex)
        storage[base] = (EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE).toByte()
        storage[base + 1] = EnetClient.DATA_CHANNEL.toByte()
        storage[base + 2] = ((reliableSeq ushr 8) and EnetProtocol.U8_MASK).toByte()
        storage[base + 3] = (reliableSeq and EnetProtocol.U8_MASK).toByte()
        storage[base + 4] = ((payloadLength ushr 8) and EnetProtocol.U8_MASK).toByte()
        storage[base + 5] = (payloadLength and EnetProtocol.U8_MASK).toByte()
        if (payloadLength > 0) {
            System.arraycopy(payload, payloadOffset, storage, base + EnetProtocol.SEND_RELIABLE_HEADER_LEN, payloadLength)
        }
    }

    fun writeHeaderTo(
        dst: ByteArray,
        outgoingPeerId: Int,
        outgoingSessionId: Int,
        nowMs: Long,
    ) {
        val peerBits = outgoingPeerId and EnetProtocol.MAXIMUM_PEER_ID
        val peerAssigned = outgoingPeerId < EnetProtocol.MAXIMUM_PEER_ID
        val sessionBits =
            if (peerAssigned) {
                (outgoingSessionId shl EnetProtocol.HEADER_SESSION_SHIFT) and EnetProtocol.HEADER_SESSION_MASK
            } else {
                0
            }
        val field = peerBits or sessionBits or EnetProtocol.HEADER_FLAG_SENT_TIME
        val sentTime = nowMs.toInt() and EnetProtocol.U16_MASK
        dst[0] = ((field ushr 8) and EnetProtocol.U8_MASK).toByte()
        dst[1] = (field and EnetProtocol.U8_MASK).toByte()
        dst[2] = ((sentTime ushr 8) and EnetProtocol.U8_MASK).toByte()
        dst[3] = (sentTime and EnetProtocol.U8_MASK).toByte()
    }

    fun wrapSlotIntoRetransmitScratch(
        slotIndex: Int,
        outgoingPeerId: Int,
        outgoingSessionId: Int,
        nowMs: Long,
    ): Int {
        val cmdLen = slotLen[slotIndex]
        writeHeaderTo(retransmitScratch, outgoingPeerId, outgoingSessionId, nowMs)
        System.arraycopy(storage, slotOffset(slotIndex), retransmitScratch, EnetProtocol.FULL_HEADER_LEN, cmdLen)
        return EnetProtocol.FULL_HEADER_LEN + cmdLen
    }

    fun wipe() {
        storage.fill(0)
        flushBuffer.fill(0)
        retransmitScratch.fill(0)
        flushLength = 0
        flushTimeMs = 0L
        activeCount = 0
        freeCount = SLOT_CAPACITY
        for (i in 0 until SLOT_CAPACITY) {
            slotActive[i] = false
            freeStack[i] = SLOT_CAPACITY - 1 - i
            activeIndices[i] = 0
        }
    }

    companion object {
        const val SLOT_CAPACITY = 256
        const val MAX_COMMAND_BYTES = 144
        const val FLUSH_BUFFER_BYTES = EnetProtocol.PROTOCOL_MAXIMUM_MTU
        const val NO_SLOT = -1
        const val NOT_FOUND_TIME = -1L
    }
}
