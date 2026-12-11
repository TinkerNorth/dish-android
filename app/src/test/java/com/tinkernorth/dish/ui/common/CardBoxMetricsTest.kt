// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardBoxMetricsTest {
    @Test
    fun `default font scale yields canonical inline box heights`() {
        val m = cardMetricsFor(1.0f)

        assertEquals(CardLayoutMode.INLINE, m.mode)
        assertTrue(m.showTile)
        assertFalse(m.factsVertical)
        assertFalse(m.stackControllerFix)
        assertFalse(m.stackControllerBar)
        assertEquals(1, m.statusMaxLines)
        assertEquals(1, m.pcStatusMaxLines)
        assertEquals(1, m.sessionMaxLines)
        assertEquals(48, m.headerHeightDp)
        assertEquals(264, m.controllerHeightDp)
        assertEquals(236, m.pcHeightDp)
        assertEquals(148, m.emptyHeightDp)
    }

    @Test
    fun `sub-100 percent scale clamps to default inline heights`() {
        assertEquals(cardMetricsFor(1.0f), cardMetricsFor(0.85f))
    }

    @Test
    fun `115 percent scale switches to stacked facts and fix button`() {
        val m = cardMetricsFor(1.15f)

        assertEquals(CardLayoutMode.STACKED, m.mode)
        assertTrue(m.showTile)
        assertTrue(m.factsVertical)
        assertTrue(m.stackControllerFix)
        assertFalse(m.stackControllerBar)
        assertEquals(1, m.statusMaxLines)
        assertEquals(1, m.pcStatusMaxLines)
        assertTrue(m.controllerHeightDp > cardMetricsFor(1.0f).controllerHeightDp)
        assertTrue(m.pcHeightDp > cardMetricsFor(1.0f).pcHeightDp)
        assertTrue(m.emptyHeightDp > cardMetricsFor(1.0f).emptyHeightDp)
    }

    @Test
    fun `130 percent scale gives pc status two lines while staying stacked`() {
        val m = cardMetricsFor(1.30f)

        assertEquals(CardLayoutMode.STACKED, m.mode)
        assertTrue(m.showTile)
        assertEquals(1, m.statusMaxLines)
        assertEquals(2, m.pcStatusMaxLines)
    }

    @Test
    fun `180 percent scale enters two-line mode hides tile and stacks action bar`() {
        val m = cardMetricsFor(1.80f)

        assertEquals(CardLayoutMode.TWO_LINE, m.mode)
        assertFalse(m.showTile)
        assertTrue(m.factsVertical)
        assertTrue(m.stackControllerFix)
        assertTrue(m.stackControllerBar)
        assertEquals(2, m.statusMaxLines)
        assertEquals(2, m.pcStatusMaxLines)
        assertEquals(2, m.sessionMaxLines)
    }

    @Test
    fun `200 percent scale gives pc status three lines`() {
        val m = cardMetricsFor(2.00f)

        assertEquals(CardLayoutMode.TWO_LINE, m.mode)
        assertFalse(m.showTile)
        assertEquals(2, m.statusMaxLines)
        assertEquals(3, m.pcStatusMaxLines)
        assertTrue(m.controllerHeightDp > cardMetricsFor(1.80f).controllerHeightDp)
        assertTrue(m.pcHeightDp > cardMetricsFor(1.80f).pcHeightDp)
    }

    @Test
    fun `card heights grow monotonically across system font scales`() {
        val scales = listOf(1.0f, 1.05f, 1.15f, 1.20f, 1.30f, 1.50f, 1.80f, 2.00f)
        val metrics = scales.map(::cardMetricsFor)

        for (i in 1 until metrics.size) {
            assertTrue(metrics[i].controllerHeightDp >= metrics[i - 1].controllerHeightDp)
            assertTrue(metrics[i].pcHeightDp >= metrics[i - 1].pcHeightDp)
            assertTrue(metrics[i].emptyHeightDp >= metrics[i - 1].emptyHeightDp)
        }
    }
}
