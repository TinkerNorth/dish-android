// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free bounded Vyukov MPSC command ring for [MoonlightControlSession]. Multiple input threads
 * (UI touch, physical gamepad, sensor IMU, virtual mouse) enqueue commands into pre-allocated slots
 * with ZERO locks and ZERO per-event allocations; the single-owner ENet pump drains slots in FIFO
 * order, seals them, and transmits them on the UDP channel.
 */
internal class MoonlightOutboundRing {
    enum class Kind {
        CONTROLLER_STATE,
        CONTROLLER_ARRIVAL,
        CONTROLLER_REPLUG,
        MOUSE_MOVE_REL,
        MOUSE_MOVE_ABS,
        MOUSE_BUTTON,
        MOUSE_SCROLL,
        MOUSE_HSCROLL,
        KEY_EVENT,
        TOUCH_EVENT,
        PEN_EVENT,
        CONTROLLER_TOUCH,
        CONTROLLER_MOTION,
        CONTROLLER_BATTERY,
        RFI,
        IDR,
        RAW_PLAINTEXT,
    }

    class Slot(
        initialSeq: Long,
    ) {
        val sequence = AtomicLong(initialSeq)
        var kind: Kind = Kind.IDR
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
    }

    private val slots = Array(CAPACITY) { Slot(it.toLong()) }
    private val enqueuePos = AtomicLong(0L)
    private var dequeuePos = 0L
    private val pendingCount = AtomicInteger(0)

    fun isEmpty(): Boolean = pendingCount.get() <= 0

    // Lock-free multi-producer slot reservation; returns null only if the 128-slot ring is full.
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
        pendingCount.incrementAndGet()
        slot.sequence.set(claimedPos + 1L)
    }

    // Single-consumer peek; returns null if the next slot has not been published yet.
    fun peekNext(): Slot? {
        val pos = dequeuePos
        val slot = slots[(pos and MASK).toInt()]
        val seq = slot.sequence.get()
        return if (seq == pos + 1L) slot else null
    }

    fun releaseNext(slot: Slot) {
        val pos = dequeuePos
        slot.payload = null
        dequeuePos = pos + 1L
        pendingCount.decrementAndGet()
        slot.sequence.set(pos + CAPACITY)
    }

    private companion object {
        const val CAPACITY = 128
        const val MASK = (CAPACITY - 1).toLong()
    }
}
