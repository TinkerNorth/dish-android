// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.qr

import com.tinkernorth.dish.ui.web.wrappableWebAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    @Test
    fun `displayWebAddress strips scheme and trailing slash`() {
        assertEquals("github.com/TinkerNorth", displayWebAddress("https://github.com/TinkerNorth"))
        assertEquals("dish.tinkernorth.com/privacy/dish-android", displayWebAddress("https://dish.tinkernorth.com/privacy/dish-android/"))
        assertEquals("example.org/docs", displayWebAddress("http://example.org/docs/"))
        assertEquals("tinkernorth.com", displayWebAddress("  https://tinkernorth.com/  "))
    }

    @Test
    fun `wrappableWebAddress inserts zero-width breaks after URL separators`() {
        val wrapped = wrappableWebAddress("dish.tinkernorth.com/privacy/dish-android")
        assertTrue(wrapped.contains(".\u200B"))
        assertTrue(wrapped.contains("/\u200B"))
        assertTrue(wrapped.contains("-\u200B"))
        assertEquals("dish.tinkernorth.com/privacy/dish-android", wrapped.replace("\u200B", ""))
    }

    @Test
    fun `encodeQrCode produces valid ISO 18004 geometry across short and long Dish URLs`() {
        val urls =
            listOf(
                "https://dish.app",
                "https://github.com/TinkerNorth",
                "https://dish.tinkernorth.com/privacy/dish-android/",
                "https://github.com/TinkerNorth/dish-android/releases/tag/2.9.0?ref=tv-update-check-long-query-parameter",
            )
        for (url in urls) {
            val matrix = encodeQrCode(url)
            assertEquals("same input encodes deterministically", matrix, encodeQrCode(url))
            assertTrue("QR dimension must be 17 + 4*version (${matrix.size})", matrix.size >= 21 && (matrix.size - 17) % 4 == 0)
            assertEquals(matrix.size * matrix.size, matrix.modules.size)
            assertFinderPattern(matrix, originX = 0, originY = 0)
            assertFinderPattern(matrix, originX = matrix.size - 7, originY = 0)
            assertFinderPattern(matrix, originX = 0, originY = matrix.size - 7)
            assertTrue("ISO dark module at (8, size - 8) must be dark", matrix.isDark(8, matrix.size - 8))
            // Timing patterns alternate dark/light between separators on row 6 and column 6.
            for (i in 8 until matrix.size - 8) {
                assertEquals(i % 2 == 0, matrix.isDark(i, 6))
                assertEquals(i % 2 == 0, matrix.isDark(6, i))
            }
        }
    }

    @Test
    fun `gfMultiply stays within GF(256) and Reed-Solomon codewords satisfy zero syndrome`() {
        assertEquals(0x1D, gfMultiply(0x80, 2))
        for (a in 0..255) {
            for (b in 0..255 step 17) {
                val product = gfMultiply(a, b)
                assertTrue("GF(256) product out of byte range: $product", product in 0..255)
                assertEquals(product, gfMultiply(b, a))
            }
        }
        val gen10 = rsGeneratorPoly(10)
        assertTrue(gen10.all { it in 0..255 })
        val sampleData = IntArray(16) { (it * 37 + 11) and 0xFF }
        val ecc = rsRemainder(sampleData, gen10)
        assertTrue(ecc.all { it in 0..255 })
        assertZeroSyndromes(sampleData + ecc, eccLen = 10)
    }

    @Test
    fun `encodeQrCode round-trips payloads with valid BCH format, V7-V10 version info, and RS syndromes across versions 1 to 10`() {
        val payloads =
            listOf(
                "https://a.io",
                "https://github.com/TinkerNorth",
                "https://dish.tinkernorth.com/privacy/dish-android/",
                "https://dish.tinkernorth.com/utf8/pomoć-über-ação",
                "https://example.org/v5/" + "a".repeat(55),
                "https://example.org/v6/" + "b".repeat(80),
                "https://example.org/v7/" + "c".repeat(98),
                "https://example.org/v8/" + "d".repeat(125),
                "https://example.org/v9/" + "e".repeat(152),
                "https://example.org/v10/" + "f".repeat(185),
            )
        val seenVersions = mutableSetOf<Int>()
        for (payload in payloads) {
            val matrix = encodeQrCode(payload)
            val version = (matrix.size - 17) / 4
            seenVersions += version
            val decoded = decodeAndVerifyQr(matrix, version)
            assertEquals("round-trip decode failed for version $version", payload, decoded)
        }
        assertTrue("must cover versions 7 through 10 (saw $seenVersions)", setOf(7, 8, 9, 10).all { it in seenVersions })
    }

    private fun decodeAndVerifyQr(
        matrix: QrCodeMatrix,
        version: Int,
    ): String {
        val spec = TEST_VERSION_SPECS[version - 1]
        val mask = readAndVerifyFormatMask(matrix)
        if (version >= 7) verifyVersionInfoBlocks(matrix, version)
        val rawCodewords = extractUnmaskedCodewords(matrix, spec, mask)
        val dataBytes = deinterleaveAndVerifyEcc(rawCodewords, spec)
        return decodeByteModePayload(dataBytes, spec)
    }

    private fun readAndVerifyFormatMask(matrix: QrCodeMatrix): Int {
        val size = matrix.size
        var primary = 0
        for (i in 0..5) if (matrix.isDark(8, i)) primary = primary or (1 shl i)
        if (matrix.isDark(8, 7)) primary = primary or (1 shl 6)
        if (matrix.isDark(8, 8)) primary = primary or (1 shl 7)
        if (matrix.isDark(7, 8)) primary = primary or (1 shl 8)
        for (i in 9..14) if (matrix.isDark(14 - i, 8)) primary = primary or (1 shl i)

        var secondary = 0
        for (i in 0..7) if (matrix.isDark(size - 1 - i, 8)) secondary = secondary or (1 shl i)
        for (i in 8..14) if (matrix.isDark(8, size - 15 + i)) secondary = secondary or (1 shl i)

        assertEquals("format info copies must match", primary, secondary)
        val unmasked = primary xor 0x5412
        assertEquals("format BCH remainder must be 0", 0, bchRemainder(unmasked, 0x537, 15, 10))
        val eccBits = (unmasked ushr 13) and 0b11
        assertEquals("must be Error Correction Level M (00)", 0b00, eccBits)
        return (unmasked ushr 10) and 0b111
    }

    private fun verifyVersionInfoBlocks(
        matrix: QrCodeMatrix,
        version: Int,
    ) {
        val size = matrix.size
        var topRight = 0
        var bottomLeft = 0
        for (i in 0 until 18) {
            val a = size - 11 + (i % 3)
            val b = i / 3
            if (matrix.isDark(a, b)) topRight = topRight or (1 shl i)
            if (matrix.isDark(b, a)) bottomLeft = bottomLeft or (1 shl i)
        }
        assertEquals("version info copies must match", topRight, bottomLeft)
        assertEquals("version BCH remainder must be 0", 0, bchRemainder(topRight, 0x1F25, 18, 12))
        assertEquals(version, topRight ushr 12)
    }

    private fun extractUnmaskedCodewords(
        matrix: QrCodeMatrix,
        spec: QrVersionSpec,
        mask: Int,
    ): IntArray {
        val size = spec.size
        val isFunction = BooleanArray(size * size)
        placeFunctionPatterns(spec, BooleanArray(size * size), isFunction)
        val totalCodewords = spec.totalDataCodewords + (spec.group1Blocks + spec.group2Blocks) * spec.eccPerBlock
        val out = IntArray(totalCodewords)
        var bitIdx = 0
        var upward = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                bitIdx = readPairBits(matrix, isFunction, size, right, y, mask, out, bitIdx, totalCodewords * 8)
            }
            upward = !upward
            right -= 2
        }
        return out
    }

    private fun readPairBits(
        matrix: QrCodeMatrix,
        isFunction: BooleanArray,
        size: Int,
        right: Int,
        y: Int,
        mask: Int,
        out: IntArray,
        startBit: Int,
        maxBits: Int,
    ): Int {
        var bitIdx = startBit
        for (j in 0..1) {
            val x = right - j
            if (isFunction[y * size + x]) continue
            val dark = matrix.isDark(x, y) xor testMaskPredicate(mask, x, y)
            if (bitIdx < maxBits && dark) {
                out[bitIdx ushr 3] = out[bitIdx ushr 3] or (1 shl (7 - (bitIdx and 7)))
            }
            bitIdx++
        }
        return bitIdx
    }

    private fun deinterleaveAndVerifyEcc(
        raw: IntArray,
        spec: QrVersionSpec,
    ): IntArray {
        val blockCount = spec.group1Blocks + spec.group2Blocks
        val dataBlocks =
            List(blockCount) { idx ->
                IntArray(if (idx < spec.group1Blocks) spec.group1DataCodewords else spec.group2DataCodewords)
            }
        val eccBlocks = List(blockCount) { IntArray(spec.eccPerBlock) }
        var pos = 0
        val maxData = maxOf(spec.group1DataCodewords, spec.group2DataCodewords)
        for (i in 0 until maxData) {
            for (block in dataBlocks) {
                if (i < block.size) block[i] = raw[pos++]
            }
        }
        for (i in 0 until spec.eccPerBlock) {
            for (ecc in eccBlocks) {
                ecc[i] = raw[pos++]
            }
        }
        for (i in 0 until blockCount) {
            assertZeroSyndromes(dataBlocks[i] + eccBlocks[i], spec.eccPerBlock)
        }
        val flat = IntArray(spec.totalDataCodewords)
        var offset = 0
        for (block in dataBlocks) {
            block.copyInto(flat, offset)
            offset += block.size
        }
        return flat
    }

    private fun decodeByteModePayload(
        dataCodewords: IntArray,
        spec: QrVersionSpec,
    ): String {
        var bitPos = 0

        fun readBits(count: Int): Int {
            var v = 0
            repeat(count) {
                val bit = (dataCodewords[bitPos ushr 3] ushr (7 - (bitPos and 7))) and 1
                v = (v shl 1) or bit
                bitPos++
            }
            return v
        }
        assertEquals("must be Byte mode (0100)", 0b0100, readBits(4))
        val byteLen = readBits(spec.charCountBits)
        val bytes = ByteArray(byteLen) { readBits(8).toByte() }
        return bytes.decodeToString()
    }

    private fun assertZeroSyndromes(
        codeword: IntArray,
        eccLen: Int,
    ) {
        var root = 1
        repeat(eccLen) { idx ->
            var acc = 0
            for (c in codeword) {
                acc = gfMultiply(acc, root) xor c
            }
            assertEquals("RS syndrome $idx must be zero", 0, acc)
            root = gfMultiply(root, 2)
        }
    }

    private fun bchRemainder(
        value: Int,
        poly: Int,
        totalBits: Int,
        deg: Int,
    ): Int {
        var rem = value
        for (shift in totalBits - 1 downTo deg) {
            if (((rem ushr shift) and 1) != 0) {
                rem = rem xor (poly shl (shift - deg))
            }
        }
        return rem
    }

    private fun testMaskPredicate(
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

    private fun assertFinderPattern(
        matrix: QrCodeMatrix,
        originX: Int,
        originY: Int,
    ) {
        for (dy in 0 until 7) {
            for (dx in 0 until 7) {
                val expectedDark =
                    dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                assertEquals(
                    "finder mismatch at (${originX + dx}, ${originY + dy})",
                    expectedDark,
                    matrix.isDark(originX + dx, originY + dy),
                )
            }
        }
        // Check white separator around top-left finder as representative.
        if (originX == 0 && originY == 0) {
            for (i in 0..7) {
                assertFalse(matrix.isDark(7, i))
                assertFalse(matrix.isDark(i, 7))
            }
        }
    }

    private companion object {
        val TEST_VERSION_SPECS =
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
    }
}
