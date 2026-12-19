// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.usb

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Holds live measured Direct-USB poll rates per synthetic device id, decoupled from
 * [com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry.devices] so 2 Hz URB polling
 * never churns the process-wide device registry.
 *
 * Values are quantised to [RATE_STEP_HZ] (5 Hz, matching [com.tinkernorth.dish.source.inputrate.InputRateTracker])
 * with hysteresis around live rates so boundary jitter never flickers. [PollRateSampler] observes
 * [hasSubscribers] so zero sampling work runs when no UI surface is subscribed.
 */
@Singleton
class PollRateStore
    @Inject
    constructor() {
        private val _rates = MutableStateFlow<Map<Int, Int>>(emptyMap())
        val rates: StateFlow<Map<Int, Int>> = _rates.asStateFlow()

        val hasSubscribers: Flow<Boolean> =
            _rates.subscriptionCount
                .map(::hasActiveSubscriptions)
                .distinctUntilChanged()

        val hasActiveSubscribers: Boolean get() = _rates.subscriptionCount.value > 0

        fun rateFor(deviceId: Int): Flow<Int?> =
            rates
                .map { it[deviceId] }
                .distinctUntilChanged()

        fun currentRate(deviceId: Int): Int? = _rates.value[deviceId]

        fun record(
            deviceId: Int,
            rawHz: Int,
        ) {
            _rates.update { current ->
                val prev = current[deviceId]
                val next = nextQuantizedPollRate(prev, rawHz)
                if (prev == next) current else current + (deviceId to next)
            }
        }

        fun remove(deviceId: Int) {
            _rates.update { current ->
                if (deviceId in current) current - deviceId else current
            }
        }

        fun retainOnly(liveDeviceIds: Set<Int>) {
            _rates.update { current ->
                if (current.keys.all { it in liveDeviceIds }) {
                    current
                } else {
                    current.filterKeys { it in liveDeviceIds }
                }
            }
        }
    }

private fun hasActiveSubscriptions(count: Int): Boolean = count > 0

internal fun nextQuantizedPollRate(
    previousHz: Int?,
    rawHz: Int,
): Int {
    if (rawHz <= 0) return 0
    if (previousHz != null && previousHz > 0 && abs(rawHz - previousHz) < POLL_RATE_HYSTERESIS_HZ) {
        return previousHz
    }
    return quantizePollRateHz(rawHz)
}

internal fun quantizePollRateHz(rawHz: Int): Int {
    if (rawHz <= 0) return 0
    return ((rawHz.toDouble() / RATE_STEP_HZ).roundToInt() * RATE_STEP_HZ).coerceAtLeast(RATE_STEP_HZ)
}

internal const val RATE_STEP_HZ = 5
private const val POLL_RATE_HYSTERESIS_HZ = 3
