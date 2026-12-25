// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import java.io.ByteArrayOutputStream

private const val SPS_TYPE = 7
private const val TYPE_BITS = 0x1F
private const val BYTE_BITS = 8
private const val BINARY = 2
private const val EXTENDED_SHAPE = 255
private const val SMALL_NUMBER_SETS = 8
private const val LARGEST_MOTION_VECTOR = 16
internal val START_CODE = byteArrayOf(0, 0, 0, 1)

// The profiles whose sequence parameter set also names the chroma format and the bit depth.
private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

/** What an H.264 sequence parameter set says about reordering, or null when it says nothing. */
data class ReorderLimits(
    val reordered: Int,
    val held: Int,
    val references: Int,
)

/** An H.264 stream as a PC must send it: every sequence parameter set in it says nothing is reordered. */
fun sayingNothingIsReordered(stream: ByteArray): ByteArray =
    unitsOf(stream).fold(ByteArray(0)) { out, unit ->
        out + START_CODE + if (isSps(unit)) escaped(SpsReader(unescaped(unit)).withoutReordering()) else unit
    }

fun reorderLimitsOf(stream: ByteArray): ReorderLimits? = unitsOf(stream).firstOrNull(::isSps)?.let { SpsReader(unescaped(it)).limits }

private fun isSps(unit: ByteArray) = unit.isNotEmpty() && unit[0].toInt() and TYPE_BITS == SPS_TYPE

// The units between the start codes. The nought before a start code belongs to the code.
private fun unitsOf(stream: ByteArray): List<ByteArray> {
    val starts = (0..stream.size - 3).filter { stream[it].toInt() == 0 && stream[it + 1].toInt() == 0 && stream[it + 2].toInt() == 1 }
    return starts.mapIndexed { n, start ->
        val end = starts.getOrElse(n + 1) { stream.size }
        val isLast = n == starts.lastIndex
        val unit = stream.copyOfRange(start + 3, end)
        if (isLast) unit else unit.dropLastWhile { it.toInt() == 0 }.toByteArray()
    }
}

private fun unescaped(unit: ByteArray): ByteArray {
    val kept = unit.filterIndexed { n, byte -> !(n >= 2 && byte.toInt() == 3 && unit[n - 1].toInt() == 0 && unit[n - 2].toInt() == 0) }
    return kept.toByteArray()
}

internal fun escaped(unit: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(unit.size)
    var noughts = 0
    for (byte in unit) {
        if (byte in 0..3 && noughts >= 2) {
            out.write(3)
            noughts = 0
        }
        out.write(byte.toInt())
        noughts = if (byte.toInt() == 0) noughts + 1 else 0
    }
    return out.toByteArray()
}

// Reads a sequence parameter set (H.264, 7.3.2.1.1 and Annex E) as far as its limits on reordering.
private class SpsReader(
    unit: ByteArray,
) {
    private val bits = unit.joinToString("") { (it.toInt() and 0xFF).toString(BINARY).padStart(BYTE_BITS, '0') }
    private var at = BYTE_BITS
    private var references = 0
    private val usabilityAt: Int
    private val limitsAt: Int?
    val limits: ReorderLimits?

    init {
        readTheStart()
        usabilityAt = at
        val hasUsability = flag()
        if (hasUsability) readTheUsability()
        limitsAt = if (hasUsability) at else null
        limits = if (hasUsability && flag()) readTheLimits() else null
    }

    fun withoutReordering(): ByteArray {
        // Usability information that says only this: eight things that are absent, then the limits.
        val before = limitsAt?.let { bits.substring(0, it) } ?: (bits.substring(0, usabilityAt) + "1" + "0".repeat(SMALL_NUMBER_SETS))
        val motion = "1" + coded(0) + coded(0) + coded(LARGEST_MOTION_VECTOR) + coded(LARGEST_MOTION_VECTOR)
        val whole = before + "1" + motion + coded(0) + coded(references) + "1"
        val padded = whole.padEnd((whole.length + BYTE_BITS - 1) / BYTE_BITS * BYTE_BITS, '0')
        return padded.chunked(BYTE_BITS).map { it.toInt(BINARY).toByte() }.toByteArray()
    }

    private fun flag(): Boolean = bits[at++] == '1'

    private fun number(count: Int): Long = bits.substring(at, at + count).toLong(BINARY).also { at += count }

    private fun coded(): Int {
        val zeros = bits.indexOf('1', at) - at
        at += zeros
        return (number(zeros + 1) - 1).toInt()
    }

    private fun coded(value: Int): String = (value + 1).toString(BINARY).let { "0".repeat(it.length - 1) + it }

    private fun readTheStart() {
        val profile = number(BYTE_BITS).toInt()
        number(2 * BYTE_BITS)
        coded()
        if (profile in HIGH_PROFILES) readTheFormat()
        coded()
        readTheOrder()
        references = coded()
        flag()
        repeat(2) { coded() }
        if (!flag()) flag()
        flag()
        if (flag()) repeat(4) { coded() }
    }

    private fun readTheFormat() {
        check(coded() == 1) { "not 4:2:0" }
        repeat(2) { coded() }
        flag()
        check(!flag()) { "scaling lists" }
    }

    private fun readTheOrder() {
        when (coded()) {
            0 -> coded()
            1 -> {
                flag()
                repeat(2) { coded() }
                repeat(coded()) { coded() }
            }
        }
    }

    private fun readTheUsability() {
        if (flag() && number(BYTE_BITS).toInt() == EXTENDED_SHAPE) number(4 * BYTE_BITS)
        if (flag()) flag()
        if (flag()) {
            number(4)
            if (flag()) number(3 * BYTE_BITS)
        }
        if (flag()) repeat(2) { coded() }
        if (flag()) number(8 * BYTE_BITS + 1)
        val hasRates = listOf(readTheRates(), readTheRates()).any { it }
        if (hasRates) flag()
        flag()
    }

    private fun readTheRates(): Boolean {
        if (!flag()) return false
        val count = coded() + 1
        number(BYTE_BITS)
        repeat(count) {
            repeat(2) { coded() }
            flag()
        }
        number(20)
        return true
    }

    private fun readTheLimits(): ReorderLimits {
        flag()
        repeat(4) { coded() }
        return ReorderLimits(coded(), coded(), references)
    }
}
