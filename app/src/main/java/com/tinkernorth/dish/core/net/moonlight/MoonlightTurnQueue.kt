// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Consumer-side ring contract driven by [MoonlightTurnQueue].
 *
 * [isEmpty] MUST inspect the oldest unconsumed slot's publication sequence (not a producer-vs-consumer
 * counter) so a producer stalled mid-write between slot reservation and publication never causes a
 * turn holder to spin (Trap 2).
 */
internal interface TurnRing<T> {
    val capacity: Int

    fun isEmpty(): Boolean

    fun peekNext(): T?

    fun releaseNext(slot: T)
}

/**
 * Fleet-canonical lock-free turn serializer for the Moonlight ENet control path (`X-19`).
 *
 * Multiple producer threads enqueue items into [ring] and attempt [takeTurn]:
 * - If `taken` is free, the calling thread directly seals, frames, and flushes up to [most]
 *   weighted items into the UDP socket in a single coalesced turn without waking or waiting on the
 *   pump thread.
 * - If `taken` is already held (by another producer or the pump thread), the caller returns
 *   immediately with zero wait and zero syscalls; the current holder re-checks [TurnRing.isEmpty]
 *   after releasing `taken` and drains the newly published item (or hands off to the pump thread
 *   if its per-call budget [most] is exhausted).
 * - Cold lifecycle operations (`connect`, `onDatagram`, `tick`, `stop`) serialize exclusively via
 *   [alone], which enforces a post-release drain when items arrived while `change` ran.
 *
 * Memory-ordering law: [taken] is ONLY ever modified via `getAndSet(...)` (atomic exchange), never
 * `set(...)` or `lazySet(...)`, preserving a total happens-before release-sequence chain across
 * x86-64, ARM64 (`SWPAL` / `LDAXR`+`STLXR`), and ARMv7.
 */
internal class MoonlightTurnQueue<T, R : TurnRing<T>>(
    @PublishedApi internal val ring: R,
) {
    @PublishedApi internal val taken = AtomicBoolean(false)

    /**
     * Drains up to [most] weighted units from [ring] if the turn is free, invoking [finish] once
     * at the end of each acquired turn that consumed at least one item strictly BEFORE releasing
     * [taken]. Returns `false` only when [most] was reached with ready items still left in [ring].
     */
    inline fun takeTurn(
        most: Int,
        takeOut: (T) -> Int,
        finish: () -> Unit,
    ): Boolean {
        var out = 0
        while (!taken.getAndSet(true)) {
            val before = out
            try {
                out = drainUpTo(out, most, takeOut)
                if (out > before) finish()
            } finally {
                taken.getAndSet(false)
            }
            if (ring.isEmpty()) return true
            if (out >= most) return false
        }
        return true
    }

    @PublishedApi
    internal inline fun drainUpTo(
        initialOut: Int,
        most: Int,
        takeOut: (T) -> Int,
    ): Int {
        var out = initialOut
        while (out < most) {
            val slot = ring.peekNext() ?: break
            val weight =
                try {
                    takeOut(slot)
                } finally {
                    ring.releaseNext(slot)
                }
            out += if (weight <= 0) 1 else weight
        }
        return out
    }

    /**
     * Waits for exclusive ownership of [taken], executes [change], releases [taken], and drains up
     * to [most] ready items that arrived meanwhile (returning `false` if items remain after [most]
     * or when `most <= 0` and [ring] is non-empty).
     */
    inline fun alone(
        change: (R) -> Unit,
        most: Int,
        takeOut: (T) -> Int,
        finish: () -> Unit,
    ): Boolean {
        while (taken.getAndSet(true)) {
            Thread.yield()
        }
        try {
            change(ring)
        } finally {
            taken.getAndSet(false)
        }
        if (ring.isEmpty()) return true
        if (most <= 0) return false
        return takeTurn(most, takeOut, finish)
    }

    /**
     * Waits for exclusive ownership of [taken], executes [change], and releases [taken] without
     * draining outbound items. Used only when outbound admission is closed (handshake / teardown).
     */
    inline fun aloneExclusive(change: (R) -> Unit) {
        while (taken.getAndSet(true)) {
            Thread.yield()
        }
        try {
            change(ring)
        } finally {
            taken.getAndSet(false)
        }
    }
}
