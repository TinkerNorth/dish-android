// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.sensor

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class MotionRateLimiter(
    private val clock: Clock = Clock { System.nanoTime() / 1_000L },
) {
    fun interface Clock {
        fun nowUs(): Long
    }

    data class MotionSample(
        val gyroX: Short,
        val gyroY: Short,
        val gyroZ: Short,
        val accelX: Short,
        val accelY: Short,
        val accelZ: Short,
    )

    fun interface Emit {
        fun emit(
            sample: MotionSample,
            timestampDeltaUs: Int,
        )
    }

    // Lock-free fast path for the common single-controller case (phone gyro uses index 0; each
    // physical PadListener owns its own MotionRateLimiter for its one deviceId): zero locks,
    // zero boxing, zero map lookup.
    private val fastId = AtomicInteger(UNASSIGNED_ID)
    private val fastLastEmitUs = AtomicLong(NEVER_EMITTED)
    private val states = ConcurrentHashMap<Int, AtomicLong>()

    /**
     * Lock-free, unboxed admission check for sensor callbacks: returns [RATE_LIMITED] (`-1L`) if
     * the sample falls inside [MIN_INTERVAL_US], otherwise atomically advances the per-controller
     * clock and returns the unsigned 32-bit wire `timestampDeltaUs` in `0L..0xFFFFFFFFL`.
     */
    fun admitDeltaUs(controllerIndex: Int): Long {
        val slot = slotFor(controllerIndex)
        while (true) {
            val prev = slot.get()
            val now = clock.nowUs()
            if (prev != NEVER_EMITTED && now - prev < MIN_INTERVAL_US) {
                return RATE_LIMITED
            }
            val deltaUs =
                if (prev == NEVER_EMITTED) {
                    0L
                } else {
                    val d = now - prev
                    if (d > UINT32_MAX) UINT32_MAX else d
                }
            if (slot.compareAndSet(prev, now)) return deltaUs
        }
    }

    fun publish(
        controllerIndex: Int,
        sample: MotionSample,
        emit: Emit,
    ): Boolean {
        val deltaUs = admitDeltaUs(controllerIndex)
        if (deltaUs == RATE_LIMITED) return false
        emit.emit(sample, deltaUs.toInt())
        return true
    }

    fun clear(controllerIndex: Int) {
        if (fastId.get() == controllerIndex) {
            fastLastEmitUs.set(NEVER_EMITTED)
            return
        }
        states.remove(controllerIndex)
    }

    fun clearAll() {
        fastLastEmitUs.set(NEVER_EMITTED)
        fastId.set(UNASSIGNED_ID)
        states.clear()
    }

    private fun slotFor(controllerIndex: Int): AtomicLong {
        val currentFast = fastId.get()
        if (currentFast == controllerIndex) return fastLastEmitUs
        if (currentFast == UNASSIGNED_ID && fastId.compareAndSet(UNASSIGNED_ID, controllerIndex)) {
            return fastLastEmitUs
        }
        if (fastId.get() == controllerIndex) return fastLastEmitUs
        return states.computeIfAbsent(controllerIndex) { AtomicLong(NEVER_EMITTED) }
    }

    companion object {
        const val RATE_LIMIT_HZ = 250

        const val MIN_INTERVAL_US: Long = 1_000_000L / RATE_LIMIT_HZ

        const val RATE_LIMITED: Long = -1L

        private const val UNASSIGNED_ID = Int.MIN_VALUE
        private const val NEVER_EMITTED = Long.MIN_VALUE
        private const val UINT32_MAX: Long = 0xFFFFFFFFL
    }
}
