// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldAwareSessionTest {
    @Test
    fun `flat unfolded foldable returns no hinge insets even when horizontal fold feature exists`() {
        val flatTabletop = Posture.Tabletop(hingeBounds = mockk<Rect>(), isHalfOpened = false)

        assertEquals(HingeInsets.NONE, flatTabletop.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 0))
    }

    @Test
    fun `flat posture and book postures never apply vertical hinge split`() {
        val bookHalfOpened = Posture.Book(hingeBounds = mockk<Rect>(), isHalfOpened = true)
        val bookFlat = Posture.Book(hingeBounds = mockk<Rect>(), isHalfOpened = false)

        assertEquals(HingeInsets.NONE, Posture.Flat.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 0))
        assertEquals(HingeInsets.NONE, bookHalfOpened.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 0))
        assertEquals(HingeInsets.NONE, bookFlat.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 0))
    }

    @Test
    fun `half-opened tabletop posture splits content below the hinge`() {
        val tabletop = Posture.Tabletop(hingeBounds = mockk<Rect>(), isHalfOpened = true)

        assertEquals(HingeInsets(top = 420), tabletop.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 0))
        assertEquals(HingeInsets(top = 300), tabletop.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 120))
        assertEquals(HingeInsets.NONE, tabletop.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 420))
        assertEquals(HingeInsets.NONE, tabletop.hingeInsetsForViewTop(hingeBottom = 420, viewTop = 500))
    }

    @Test
    fun `FoldingFeature maps FLAT and HALF_OPENED states accurately to Posture`() {
        val bounds = mockk<Rect>()
        val flatHorizontal =
            mockk<FoldingFeature> {
                every { state } returns FoldingFeature.State.FLAT
                every { orientation } returns FoldingFeature.Orientation.HORIZONTAL
                every { this@mockk.bounds } returns bounds
            }
        val halfOpenedHorizontal =
            mockk<FoldingFeature> {
                every { state } returns FoldingFeature.State.HALF_OPENED
                every { orientation } returns FoldingFeature.Orientation.HORIZONTAL
                every { this@mockk.bounds } returns bounds
            }
        val halfOpenedVertical =
            mockk<FoldingFeature> {
                every { state } returns FoldingFeature.State.HALF_OPENED
                every { orientation } returns FoldingFeature.Orientation.VERTICAL
                every { this@mockk.bounds } returns bounds
            }

        val p1 = flatHorizontal.toPosture() as Posture.Tabletop
        assertFalse(p1.isHalfOpened)

        val p2 = halfOpenedHorizontal.toPosture() as Posture.Tabletop
        assertTrue(p2.isHalfOpened)

        val p3 = halfOpenedVertical.toPosture() as Posture.Book
        assertTrue(p3.isHalfOpened)
    }
}
