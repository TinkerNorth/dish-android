// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.qr

internal fun placeFunctionPatterns(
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

internal fun placeDataBits(
    codewords: IntArray,
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
) {
    val cursor = DataBitCursor(codewords)
    var upward = true
    var right = size - 1
    while (right >= 1) {
        if (right == 6) right--
        placeColumnPair(cursor, size, modules, isFunction, right, upward)
        upward = !upward
        right -= 2
    }
}

private class DataBitCursor(
    private val codewords: IntArray,
) {
    private val totalBits = codewords.size * 8
    private var bitIndex = 0

    fun nextBit(): Boolean {
        val dark =
            if (bitIndex < totalBits) {
                ((codewords[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1) != 0
            } else {
                false
            }
        bitIndex++
        return dark
    }
}

private fun placeColumnPair(
    cursor: DataBitCursor,
    size: Int,
    modules: BooleanArray,
    isFunction: BooleanArray,
    right: Int,
    upward: Boolean,
) {
    for (vert in 0 until size) {
        val y = if (upward) size - 1 - vert else vert
        for (j in 0..1) {
            val idx = y * size + (right - j)
            if (!isFunction[idx]) {
                modules[idx] = cursor.nextBit()
            }
        }
    }
}

internal fun writeFormatBits(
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

private const val VERSION_BCH_POLY = 0x1F25
private const val ECC_M_FORMAT_BITS = 0b00
private const val FORMAT_BCH_POLY = 0x537
private const val FORMAT_MASK = 0x5412
