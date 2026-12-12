// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class CardLayoutTierTest {
    @Test
    fun `aosp nonlinear font scale steps map to dish design layout tiers`() {
        val expected =
            listOf(
                11.9f to CardLayoutTier.INLINE,
                14.0f to CardLayoutTier.INLINE,
                14.8f to CardLayoutTier.INLINE,
                16.4f to CardLayoutTier.STACKED,
                17.2f to CardLayoutTier.STACKED,
                18.8f to CardLayoutTier.STACKED,
                22.0f to CardLayoutTier.STACKED,
                24.4f to CardLayoutTier.TWO_LINE,
                26.0f to CardLayoutTier.TWO_LINE,
            )

        for ((scaledBodyDp, tier) in expected) {
            assertEquals("scaledBodyDp=$scaledBodyDp", tier, cardLayoutTierFor(scaledBodyDp))
        }
    }

    @Test
    fun `linear font scale steps map identically to dish design layout tiers`() {
        val expected =
            listOf(
                14f * 0.85f to CardLayoutTier.INLINE,
                14f * 1.00f to CardLayoutTier.INLINE,
                14f * 1.05f to CardLayoutTier.INLINE,
                14f * 1.15f to CardLayoutTier.STACKED,
                14f * 1.20f to CardLayoutTier.STACKED,
                14f * 1.30f to CardLayoutTier.STACKED,
                14f * 1.50f to CardLayoutTier.STACKED,
                14f * 1.80f to CardLayoutTier.TWO_LINE,
                14f * 2.00f to CardLayoutTier.TWO_LINE,
            )

        for ((scaledBodyDp, tier) in expected) {
            assertEquals("scaledBodyDp=$scaledBodyDp", tier, cardLayoutTierFor(scaledBodyDp))
        }
    }

    @Test
    fun `pc status line count steps up at 130 percent and 200 percent on both curves`() {
        val expected =
            listOf(
                14.0f to 1,
                16.4f to 1,
                17.2f to 1,
                18.2f to 2,
                18.8f to 2,
                22.0f to 2,
                24.4f to 2,
                25.2f to 2,
                26.0f to 3,
                28.0f to 3,
            )

        for ((scaledBodyDp, lines) in expected) {
            assertEquals("scaledBodyDp=$scaledBodyDp", lines, pcStatusLinesFor(scaledBodyDp))
        }
    }

    @Test
    fun `tier and pc line thresholds hold cleanly at exact boundaries`() {
        assertEquals(CardLayoutTier.INLINE, cardLayoutTierFor(15.99f))
        assertEquals(CardLayoutTier.STACKED, cardLayoutTierFor(16.0f))
        assertEquals(CardLayoutTier.STACKED, cardLayoutTierFor(23.99f))
        assertEquals(CardLayoutTier.TWO_LINE, cardLayoutTierFor(24.0f))

        assertEquals(1, pcStatusLinesFor(17.99f))
        assertEquals(2, pcStatusLinesFor(18.0f))
        assertEquals(2, pcStatusLinesFor(25.49f))
        assertEquals(3, pcStatusLinesFor(25.5f))
    }
}
