// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.sensor

import java.util.concurrent.ConcurrentHashMap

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

    // `hasEmitted` distinguishes first sample from a legitimate `lastEmitUs == 0` clock reading.
    private class State(
        var lastEmitUs: Long = 0L,
        var hasEmitted: Boolean = false,
    )

    // Fast path for the common single-controller case (phone gyro uses index 0; each physical
    // PadListener owns its own MotionRateLimiter for its one deviceId): zero boxing, zero map lookup.
    @Volatile
    private var fastId: Int = UNASSIGNED_ID
    private val fastState = State()
    private val states = ConcurrentHashMap<Int, State>()

    /**
     * Unboxed admission check for single-threaded sensor callbacks (PhoneMotionSource,
     * PhysicalMotionSource.PadListener): returns [RATE_LIMITED] (`-1L`) if the sample falls inside
     * [MIN_INTERVAL_US], otherwise advances the clock and returns the unsigned 32-bit wire
     * `timestampDeltaUs` in `0L..0xFFFFFFFFL` (never colliding with [RATE_LIMITED]).
     */
    fun admitDeltaUs(controllerIndex: Int): Long {
        val state = stateFor(controllerIndex)
        synchronized(state) {
            val now = clock.nowUs()
            if (state.hasEmitted && now - state.lastEmitUs < MIN_INTERVAL_US) {
                return RATE_LIMITED
            }
            val deltaUs =
                if (!state.hasEmitted) {
                    0L
                } else {
                    val d = now - state.lastEmitUs
                    if (d > UINT32_MAX) UINT32_MAX else d
                }
            state.lastEmitUs = now
            state.hasEmitted = true
            return deltaUs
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
        if (controllerIndex == fastId) {
            synchronized(fastState) {
                fastState.hasEmitted = false
                fastState.lastEmitUs = 0L
            }
            return
        }
        states.remove(controllerIndex)
    }

    fun clearAll() {
        synchronized(fastState) {
            fastState.hasEmitted = false
            fastState.lastEmitUs = 0L
            fastId = UNASSIGNED_ID
        }
        states.clear()
    }

    private fun stateFor(controllerIndex: Int): State {
        val currentFast = fastId
        if (currentFast == controllerIndex) return fastState
        if (currentFast == UNASSIGNED_ID) {
            synchronized(fastState) {
                if (fastId == UNASSIGNED_ID || fastId == controllerIndex) {
                    fastId = controllerIndex
                    return fastState
                }
            }
        }
        return states.computeIfAbsent(controllerIndex) { State() }
    }

    companion object {
        const val RATE_LIMIT_HZ = 250

        const val MIN_INTERVAL_US: Long = 1_000_000L / RATE_LIMIT_HZ

        const val RATE_LIMITED: Long = -1L

        private const val UNASSIGNED_ID = Int.MIN_VALUE
        private const val UINT32_MAX: Long = 0xFFFFFFFFL
    }
}
