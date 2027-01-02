// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free bounded Vyukov MPSC command ring for [MoonlightControlSession]. Multiple input threads
 * (UI touch, physical gamepad bridge, sensor IMU, virtual mouse) enqueue commands into pre-allocated
 * slots with ZERO locks and ZERO per-event allocations; whichever thread wins [MoonlightTurnQueue]'s
 * turn drains slots in strict FIFO order, seals them, and flushes them in a coalesced UDP datagram.
 *
 * [isEmpty] checks the oldest unconsumed slot's volatile `sequence` against `dequeuePos + 1`
 * (never an enqueue-vs-dequeue count), preventing spin/livelock when a producer is preempted
 * between [claimSlot] and [publishSlot] (Trap 2).
 */
internal class MoonlightOutboundRing : TurnRing<MoonlightOutboundRing.Slot> {
    class Slot(
        initialSeq: Long,
    ) {
        val sequence = AtomicLong(initialSeq)
        var sessionEpoch: Int = 0
        var kind: Int = KIND_IDR
        var i0: Int = 0
        var i1: Int = 0
        var i2: Int = 0
        var i3: Int = 0
        var i4: Int = 0
        var i5: Int = 0
        var i6: Int = 0
        var i7: Int = 0
        var i8: Int = 0
        var l0: Long = 0L
        var l1: Long = 0L
        var f0: Float = 0f
        var f1: Float = 0f
        var f2: Float = 0f
        var flag: Boolean = false
        var payload: ByteArray? = null

        fun clearSensitiveFields() {
            sessionEpoch = 0
            i0 = 0
            i1 = 0
            i2 = 0
            i3 = 0
            i4 = 0
            i5 = 0
            i6 = 0
            i7 = 0
            i8 = 0
            l0 = 0L
            l1 = 0L
            f0 = 0f
            f1 = 0f
            f2 = 0f
            flag = false
            payload?.fill(0)
            payload = null
        }
    }

    private val slots = Array(CAPACITY) { Slot(it.toLong()) }
    private val enqueuePos = AtomicLong(0L)
    private val dequeuePos = AtomicLong(0L)

    override val capacity: Int = CAPACITY

    override fun isEmpty(): Boolean {
        val pos = dequeuePos.get()
        val slot = slots[(pos and MASK).toInt()]
        return slot.sequence.get() != pos + 1L
    }

    // Lock-free multi-producer slot reservation; returns null only if the 256-slot ring is full.
    fun claimSlot(): Slot? {
        while (true) {
            val pos = enqueuePos.get()
            val slot = slots[(pos and MASK).toInt()]
            val seq = slot.sequence.get()
            val diff = seq - pos
            when {
                diff == 0L -> {
                    if (enqueuePos.compareAndSet(pos, pos + 1L)) return slot
                }
                diff < 0L -> return null
                else -> Unit
            }
        }
    }

    fun publishSlot(slot: Slot) {
        val claimedPos = slot.sequence.get()
        slot.sequence.set(claimedPos + 1L)
    }

    // Single-consumer (under TurnQueue's `taken`) peek; returns null if next slot is not yet published.
    override fun peekNext(): Slot? {
        val pos = dequeuePos.get()
        val slot = slots[(pos and MASK).toInt()]
        val seq = slot.sequence.get()
        return if (seq == pos + 1L) slot else null
    }

    override fun releaseNext(slot: Slot) {
        val pos = dequeuePos.get()
        slot.payload?.fill(0)
        slot.payload = null
        slot.sessionEpoch = 0
        dequeuePos.set(pos + 1L)
        slot.sequence.set(pos + CAPACITY)
    }

    /** Discards all currently published slots (called exclusively inside `TurnQueue.alone`). */
    fun discardAll() {
        var count = 0
        while (count < CAPACITY) {
            val slot = peekNext() ?: return
            slot.clearSensitiveFields()
            releaseNext(slot)
            count += 1
        }
    }

    /**
     * Zeroes and drains every published slot on teardown (called inside `aloneExclusive` after
     * admission is closed). Previously released slots are already scrubbed inside [releaseNext], so
     * unclaimed or mid-claim producer slots are deliberately not scanned to avoid racing a producer
     * stalled between [claimSlot] and [publishSlot].
     */
    fun wipeAllSlots() {
        discardAll()
    }

    companion object {
        const val CAPACITY = 256
        private const val MASK = (CAPACITY - 1).toLong()

        const val KIND_CONTROLLER_STATE = 0
        const val KIND_CONTROLLER_ARRIVAL = 1
        const val KIND_CONTROLLER_REPLUG = 2
        const val KIND_MOUSE_MOVE_REL = 3
        const val KIND_MOUSE_MOVE_ABS = 4
        const val KIND_MOUSE_BUTTON = 5
        const val KIND_MOUSE_SCROLL = 6
        const val KIND_MOUSE_HSCROLL = 7
        const val KIND_KEY_EVENT = 8
        const val KIND_TOUCH_EVENT = 9
        const val KIND_PEN_EVENT = 10
        const val KIND_CONTROLLER_TOUCH = 11
        const val KIND_CONTROLLER_MOTION = 12
        const val KIND_CONTROLLER_BATTERY = 13
        const val KIND_RFI = 14
        const val KIND_IDR = 15
        const val KIND_RAW_PLAINTEXT = 16
    }
}
