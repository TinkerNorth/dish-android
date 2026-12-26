// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.qr

internal fun pickBestMask(
    spec: QrVersionSpec,
    baseModules: BooleanArray,
    isFunction: BooleanArray,
): QrCodeMatrix {
    val size = spec.size
    var bestScore = Int.MAX_VALUE
    var bestModules: BooleanArray? = null
    for (mask in 0..7) {
        val candidate = baseModules.copyOf()
        applyMask(size, candidate, isFunction, mask)
        writeFormatBits(size, candidate, mask)
        val score = penaltyScore(size, candidate)
        if (score < bestScore) {
            bestScore = score
            bestModules = candidate
        }
    }
    return QrCodeMatrix(size, checkNotNull(bestModules))
}

private fun applyMask(
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
    mask: Int,
) {
    for (y in 0 until size) {
        for (x in 0 until size) {
            val idx = y * size + x
            if (!isFunction[idx] && maskPredicate(mask, x, y)) {
                modules[idx] = !modules[idx]
            }
        }
    }
}

private fun maskPredicate(
    mask: Int,
    x: Int,
    y: Int,
): Boolean =
    when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((x / 3) + (y / 2)) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
        else -> false
    }

private fun penaltyScore(
    size: Int,
    modules: BooleanArray,
): Int {
    var penalty = 0
    penalty += runPenalty(size, modules, horizontal = true)
    penalty += runPenalty(size, modules, horizontal = false)
    penalty += boxPenalty(size, modules)
    penalty += finderLikePenalty(size, modules, horizontal = true)
    penalty += finderLikePenalty(size, modules, horizontal = false)
    penalty += balancePenalty(size, modules)
    return penalty
}

private fun runPenalty(
    size: Int,
    modules: BooleanArray,
    horizontal: Boolean,
): Int {
    var score = 0
    for (outer in 0 until size) {
        score += lineRunPenalty(size, modules, outer, horizontal)
    }
    return score
}

private fun lineRunPenalty(
    size: Int,
    modules: BooleanArray,
    outer: Int,
    horizontal: Boolean,
): Int {
    var score = 0
    var runColor = false
    var runLen = 0
    for (inner in 0 until size) {
        val dark = if (horizontal) modules[outer * size + inner] else modules[inner * size + outer]
        if (inner == 0 || dark != runColor) {
            if (runLen >= 5) score += 3 + (runLen - 5)
            runColor = dark
            runLen = 1
        } else {
            runLen++
        }
    }
    if (runLen >= 5) score += 3 + (runLen - 5)
    return score
}

private fun boxPenalty(
    size: Int,
    modules: BooleanArray,
): Int {
    var score = 0
    for (y in 0 until size - 1) {
        for (x in 0 until size - 1) {
            val c = modules[y * size + x]
            if (c == modules[y * size + x + 1] && c == modules[(y + 1) * size + x] && c == modules[(y + 1) * size + x + 1]) {
                score += 3
            }
        }
    }
    return score
}

private fun finderLikePenalty(
    size: Int,
    modules: BooleanArray,
    horizontal: Boolean,
): Int {
    var score = 0
    for (outer in 0 until size) {
        for (start in 0..size - 11) {
            if (matchesFinderLike(size, modules, outer, start, horizontal)) {
                score += PENALTY_N3
            }
        }
    }
    return score
}

private fun matchesFinderLike(
    size: Int,
    modules: BooleanArray,
    outer: Int,
    start: Int,
    horizontal: Boolean,
): Boolean {
    var matchesA = true
    var matchesB = true
    for (k in 0 until 11) {
        val dark = if (horizontal) modules[outer * size + start + k] else modules[(start + k) * size + outer]
        if (dark != FINDER_PATTERN_A[k]) matchesA = false
        if (dark != FINDER_PATTERN_B[k]) matchesB = false
        if (!matchesA && !matchesB) return false
    }
    return true
}

private fun balancePenalty(
    size: Int,
    modules: BooleanArray,
): Int {
    var dark = 0
    for (m in modules) if (m) dark++
    val total = size * size
    val deviation = kotlin.math.abs(dark * 20 - total * 10)
    val k = (deviation + total - 1) / total - 1
    return maxOf(0, k) * 10
}

private const val PENALTY_N3 = 40
private val FINDER_PATTERN_A = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
private val FINDER_PATTERN_B = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
