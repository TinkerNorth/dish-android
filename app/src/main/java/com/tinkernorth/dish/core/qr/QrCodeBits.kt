// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.qr

private class BitWriter {
    private val bytes = ArrayList<Int>()
    private var currentByte = 0
    private var bitsInCurrent = 0
    var totalBits: Int = 0
        private set

    fun appendBits(
        value: Int,
        bitCount: Int,
    ) {
        for (shift in bitCount - 1 downTo 0) {
            currentByte = (currentByte shl 1) or ((value ushr shift) and 1)
            bitsInCurrent++
            totalBits++
            if (bitsInCurrent == 8) {
                bytes.add(currentByte)
                currentByte = 0
                bitsInCurrent = 0
            }
        }
    }

    fun toByteArray(): IntArray {
        if (bitsInCurrent > 0) {
            bytes.add(currentByte shl (8 - bitsInCurrent))
            currentByte = 0
            bitsInCurrent = 0
        }
        return bytes.toIntArray()
    }
}

internal fun encodeByteDataCodewords(
    payload: ByteArray,
    spec: QrVersionSpec,
): IntArray {
    val writer = BitWriter()
    writer.appendBits(BYTE_MODE_INDICATOR, 4)
    writer.appendBits(payload.size, spec.charCountBits)
    for (b in payload) {
        writer.appendBits(b.toInt() and 0xFF, 8)
    }
    val capacityBits = spec.totalDataCodewords * 8
    val terminatorBits = minOf(4, capacityBits - writer.totalBits)
    writer.appendBits(0, terminatorBits)
    val alignBits = (8 - (writer.totalBits % 8)) % 8
    writer.appendBits(0, alignBits)
    val raw = writer.toByteArray()
    val out = IntArray(spec.totalDataCodewords)
    raw.copyInto(out)
    var padIndex = 0
    for (i in raw.size until spec.totalDataCodewords) {
        out[i] = if (padIndex % 2 == 0) PAD_BYTE_0 else PAD_BYTE_1
        padIndex++
    }
    return out
}

internal fun buildInterleavedCodewords(
    dataCodewords: IntArray,
    spec: QrVersionSpec,
): IntArray {
    val generator = rsGeneratorPoly(spec.eccPerBlock)
    val dataBlocks = ArrayList<IntArray>(spec.group1Blocks + spec.group2Blocks)
    val eccBlocks = ArrayList<IntArray>(spec.group1Blocks + spec.group2Blocks)
    var offset = 0
    repeat(spec.group1Blocks) {
        val block = dataCodewords.copyOfRange(offset, offset + spec.group1DataCodewords)
        offset += spec.group1DataCodewords
        dataBlocks.add(block)
        eccBlocks.add(rsRemainder(block, generator))
    }
    repeat(spec.group2Blocks) {
        val block = dataCodewords.copyOfRange(offset, offset + spec.group2DataCodewords)
        offset += spec.group2DataCodewords
        dataBlocks.add(block)
        eccBlocks.add(rsRemainder(block, generator))
    }
    val totalOut = spec.totalDataCodewords + (spec.group1Blocks + spec.group2Blocks) * spec.eccPerBlock
    val result = IntArray(totalOut)
    var outIdx = 0
    val maxDataLen = maxOf(spec.group1DataCodewords, spec.group2DataCodewords)
    for (i in 0 until maxDataLen) {
        for (block in dataBlocks) {
            if (i < block.size) result[outIdx++] = block[i]
        }
    }
    for (i in 0 until spec.eccPerBlock) {
        for (block in eccBlocks) {
            result[outIdx++] = block[i]
        }
    }
    return result
}

internal fun rsGeneratorPoly(degree: Int): IntArray {
    var poly = intArrayOf(1)
    var root = 1
    repeat(degree) {
        val next = IntArray(poly.size + 1)
        for (i in poly.indices) {
            next[i] = next[i] xor poly[i]
            next[i + 1] = next[i + 1] xor gfMultiply(poly[i], root)
        }
        poly = next
        root = gfMultiply(root, 2)
    }
    return poly
}

internal fun rsRemainder(
    data: IntArray,
    generator: IntArray,
): IntArray {
    val degree = generator.size - 1
    val rem = IntArray(degree)
    for (b in data) {
        val factor = b xor rem[0]
        for (i in 0 until degree - 1) {
            rem[i] = rem[i + 1] xor gfMultiply(generator[i + 1], factor)
        }
        rem[degree - 1] = gfMultiply(generator[degree], factor)
    }
    return rem
}

internal fun gfMultiply(
    x: Int,
    y: Int,
): Int {
    var a = x and 0xFF
    var b = y and 0xFF
    var z = 0
    repeat(8) {
        if ((b and 1) != 0) z = z xor a
        val carry = (a and 0x80) != 0
        a = a shl 1
        if (carry) a = a xor GF_PRIMITIVE_POLY
        a = a and 0xFF
        b = b ushr 1
    }
    return z
}

private const val BYTE_MODE_INDICATOR = 0b0100
private const val PAD_BYTE_0 = 0xEC
private const val PAD_BYTE_1 = 0x11
private const val GF_PRIMITIVE_POLY = 0x11D
