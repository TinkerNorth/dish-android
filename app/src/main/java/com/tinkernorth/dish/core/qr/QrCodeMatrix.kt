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

internal data class QrVersionSpec(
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
    val spec =
        VERSION_SPECS.firstOrNull { payload.size <= it.maxByteCapacity }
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

private const val HTTPS_PREFIX_LEN = 8
private const val HTTP_PREFIX_LEN = 7
