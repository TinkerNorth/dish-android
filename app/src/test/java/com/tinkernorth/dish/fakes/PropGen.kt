// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

internal const val DEFAULT_PROP_SEED: Long = 0x5EED2027L
private const val TRACE_CAPACITY = 16

internal fun resolveDefaultPropSeed(): Long {
    val raw =
        System.getProperty("dish.propSeed")
            ?: System.getenv("DISH_PROP_SEED")
            ?: return DEFAULT_PROP_SEED
    return runCatching {
        val trimmed = raw.trim()
        if (trimmed.startsWith("0x", ignoreCase = true)) {
            java.lang.Long.parseUnsignedLong(trimmed.substring(2), 16)
        } else {
            java.lang.Long.parseUnsignedLong(trimmed)
        }
    }.getOrDefault(DEFAULT_PROP_SEED)
}

/**
 * Zero-dependency deterministic `SplitMix64` generator for stateful property & fuzz-corpus tests.
 * Defaults to seed `0x5EED2027L` (overridable via `DISH_PROP_SEED` env var or `-Ddish.propSeed=`).
 */
internal class PropGen(
    val initialSeed: Long = resolveDefaultPropSeed(),
) {
    private var state: Long = initialSeed
    private val recentCommands = ArrayDeque<String>(TRACE_CAPACITY)

    fun nextLong(): Long {
        state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive, got $bound" }
        return ((nextLong() ushr 1) % bound.toLong()).toInt()
    }

    fun nextBoolean(): Boolean = (nextLong() and 1L) != 0L

    fun nextByte(): Byte = (nextLong() and 0xFFL).toByte()

    fun <T> pick(items: List<T>): T = items[nextInt(items.size)]

    fun <T> pick(items: Array<T>): T = items[nextInt(items.size)]

    fun record(command: String) {
        if (recentCommands.size == TRACE_CAPACITY) recentCommands.removeFirst()
        recentCommands.addLast(command)
    }

    fun failureContext(step: Int): String = "seed=$initialSeed step=$step recent=[${recentCommands.joinToString(" -> ")}]"
}
