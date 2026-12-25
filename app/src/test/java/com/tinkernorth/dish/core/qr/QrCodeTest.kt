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
}
