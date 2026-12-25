// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.qr

/**
 * Pure-Kotlin ISO/IEC 18004 QR code encoder (Byte mode, Error Correction Level M, Versions 1..10).
 *
 * Used on Google TV / Android TV / Fire TV to render scannable web addresses without opening a
 * browser or adding a third-party barcode dependency.
 */
data class QrCodeMatrix(
    val size: Int,
    val modules: BooleanArray,
) {
    fun isDark(
        x: Int,
        y: Int,
    ): Boolean = x in 0 until size && y in 0 until size && modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrCodeMatrix) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()
}

/**
 * Strips `https://` or `http://` and a bare trailing `/` from [url] for display on a TV where a
 * person may type the address into another device.
 */
fun displayWebAddress(url: String): String {
    val trimmed = url.trim()
    val withoutScheme =
        when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(HTTPS_PREFIX_LEN)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(HTTP_PREFIX_LEN)
            else -> trimmed
        }
    return withoutScheme.trimEnd('/')
}

/**
 * Encodes [text] as a Byte-mode QR code at Error Correction Level M (15% recovery), selecting the
 * smallest version (1..10) that fits and the ISO 18004 mask (0..7) with lowest penalty score.
 */
fun encodeQrCode(text: String): QrCodeMatrix {
    val payload = text.encodeToByteArray()
    val spec = VERSION_SPECS.firstOrNull { payload.size <= it.maxByteCapacity }
        ?: error("QR payload exceeds version ${VERSION_SPECS.last().version} capacity (${payload.size} bytes)")
    val dataCodewords = encodeByteDataCodewords(payload, spec)
    val interleaved = buildInterleavedCodewords(dataCodewords, spec)
    val size = spec.size
    val functionMask = BooleanArray(size * size)
    val baseModules = BooleanArray(size * size)
    placeFunctionPatterns(spec, baseModules, functionMask)
    placeDataBits(interleaved, size, baseModules, functionMask)
    return pickBestMask(spec, baseModules, functionMask)
}

private data class QrVersionSpec(
    val version: Int,
    val totalDataCodewords: Int,
    val eccPerBlock: Int,
    val group1Blocks: Int,
    val group1DataCodewords: Int,
    val group2Blocks: Int,
    val group2DataCodewords: Int,
    val alignmentCenters: IntArray,
) {
    val size: Int get() = 17 + version * 4
    val charCountBits: Int get() = if (version <= 9) 8 else 16
    val maxByteCapacity: Int get() = (totalDataCodewords * 8 - 4 - charCountBits) / 8
}

// ISO/IEC 18004 Table 9 (Error Correction Level M, Versions 1..10).
private val VERSION_SPECS =
    listOf(
        QrVersionSpec(1, 16, 10, 1, 16, 0, 0, intArrayOf()),
        QrVersionSpec(2, 28, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        QrVersionSpec(3, 44, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        QrVersionSpec(4, 64, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        QrVersionSpec(5, 86, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        QrVersionSpec(6, 108, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        QrVersionSpec(7, 124, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        QrVersionSpec(8, 154, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        QrVersionSpec(9, 182, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        QrVersionSpec(10, 216, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
    )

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

private fun encodeByteDataCodewords(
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

private fun buildInterleavedCodewords(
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

private fun rsGeneratorPoly(degree: Int): IntArray {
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

private fun rsRemainder(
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

private fun gfMultiply(
    x: Int,
    y: Int,
): Int {
    var a = x
    var b = y
    var z = 0
    repeat(8) {
        if ((b and 1) != 0) z = z xor a
        val carry = (a and 0x80) != 0
        a = (a shl 1) and 0xFF
        if (carry) a = a xor GF_PRIMITIVE_POLY
        b = b ushr 1
    }
    return z
}

private fun placeFunctionPatterns(
    spec: QrVersionSpec,
    modules: BooleanArray,
    isFunction: BooleanArray,
) {
    val size = spec.size
    for (i in 0 until size) {
        setFunctionModule(size, modules, isFunction, 6, i, i % 2 == 0)
        setFunctionModule(size, modules, isFunction, i, 6, i % 2 == 0)
    }
    drawFinderPattern(size, modules, isFunction, 3, 3)
    drawFinderPattern(size, modules, isFunction, size - 4, 3)
    drawFinderPattern(size, modules, isFunction, 3, size - 4)

    val centers = spec.alignmentCenters
    for (i in centers.indices) {
        for (j in centers.indices) {
            val isCorner =
                (i == 0 && j == 0) ||
                    (i == 0 && j == centers.lastIndex) ||
                    (i == centers.lastIndex && j == 0)
            if (!isCorner) {
                drawAlignmentPattern(size, modules, isFunction, centers[i], centers[j])
            }
        }
    }
    reserveFormatAndVersionAreas(spec, modules, isFunction)
}

private fun drawFinderPattern(
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
    cx: Int,
    cy: Int,
) {
    for (dy in -4..4) {
        for (dx in -4..4) {
            val x = cx + dx
            val y = cy + dy
            if (x in 0 until size && y in 0 until size) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                setFunctionModule(size, modules, isFunction, x, y, dist != 2 && dist != 4)
            }
        }
    }
}

private fun drawAlignmentPattern(
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
    cx: Int,
    cy: Int,
) {
    for (dy in -2..2) {
        for (dx in -2..2) {
            val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
            setFunctionModule(size, modules, isFunction, cx + dx, cy + dy, dist != 1)
        }
    }
}

private fun reserveFormatAndVersionAreas(
    spec: QrVersionSpec,
    modules: BooleanArray,
    isFunction: BooleanArray,
) {
    val size = spec.size
    for (i in 0..5) {
        setFunctionModule(size, modules, isFunction, 8, i, false)
        setFunctionModule(size, modules, isFunction, i, 8, false)
    }
    setFunctionModule(size, modules, isFunction, 8, 7, false)
    setFunctionModule(size, modules, isFunction, 8, 8, false)
    setFunctionModule(size, modules, isFunction, 7, 8, false)
    for (i in 0..7) {
        setFunctionModule(size, modules, isFunction, size - 1 - i, 8, false)
    }
    for (i in 0..6) {
        setFunctionModule(size, modules, isFunction, 8, size - 1 - i, false)
    }
    setFunctionModule(size, modules, isFunction, 8, size - 8, true)

    if (spec.version >= 7) {
        val bits = versionInfoBits(spec.version)
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = size - 11 + (i % 3)
            val b = i / 3
            setFunctionModule(size, modules, isFunction, a, b, dark)
            setFunctionModule(size, modules, isFunction, b, a, dark)
        }
    }
}

private fun setFunctionModule(
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
    x: Int,
    y: Int,
    dark: Boolean,
) {
    val idx = y * size + x
    modules[idx] = dark
    isFunction[idx] = true
}

private fun placeDataBits(
    codewords: IntArray,
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
) {
    var bitIndex = 0
    val totalBits = codewords.size * 8
    var upward = true
    var right = size - 1
    while (right >= 1) {
        if (right == 6) right--
        for (vert in 0 until size) {
            val y = if (upward) size - 1 - vert else vert
            for (j in 0..1) {
                val x = right - j
                val idx = y * size + x
                if (!isFunction[idx]) {
                    val dark =
                        if (bitIndex < totalBits) {
                            ((codewords[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                    modules[idx] = dark
                    bitIndex++
                }
            }
        }
        upward = !upward
        right -= 2
    }
}

private fun pickBestMask(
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

private fun writeFormatBits(
    size: Int,
    modules: BooleanArray,
    mask: Int,
) {
    val data = (ECC_M_FORMAT_BITS shl 3) or mask
    var rem = data
    repeat(10) {
        rem = (rem shl 1) xor ((rem ushr 9) * FORMAT_BCH_POLY)
    }
    val bits = ((data shl 10) or rem) xor FORMAT_MASK
    for (i in 0..5) modules[i * size + 8] = ((bits ushr i) and 1) != 0
    modules[7 * size + 8] = ((bits ushr 6) and 1) != 0
    modules[8 * size + 8] = ((bits ushr 7) and 1) != 0
    modules[8 * size + 7] = ((bits ushr 8) and 1) != 0
    for (i in 9..14) modules[8 * size + (14 - i)] = ((bits ushr i) and 1) != 0
    for (i in 0..7) modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) != 0
    for (i in 8..14) modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) != 0
}

private fun versionInfoBits(version: Int): Int {
    var rem = version
    repeat(12) {
        rem = (rem shl 1) xor ((rem ushr 11) * VERSION_BCH_POLY)
    }
    return (version shl 12) or rem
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
    }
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

private const val HTTPS_PREFIX_LEN = 8
private const val HTTP_PREFIX_LEN = 7
private const val BYTE_MODE_INDICATOR = 0b0100
private const val PAD_BYTE_0 = 0xEC
private const val PAD_BYTE_1 = 0x11
private const val GF_PRIMITIVE_POLY = 0x11D
private const val ECC_M_FORMAT_BITS = 0b00
private const val FORMAT_BCH_POLY = 0x537
private const val FORMAT_MASK = 0x5412
private const val VERSION_BCH_POLY = 0x1F25
private const val PENALTY_N3 = 40
private val FINDER_PATTERN_A = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
private val FINDER_PATTERN_B = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
