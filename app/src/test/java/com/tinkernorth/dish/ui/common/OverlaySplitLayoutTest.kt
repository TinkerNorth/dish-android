// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySplitLayoutTest {
    private val uprightMaxWidthPx = 560 * 2

    @Test
    fun `portrait and narrow split-screen surfaces stack vertically`() {
        assertTrue(isUprightSurface(widthPx = 360 * 2, heightPx = 800 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertTrue(isUprightSurface(widthPx = 412 * 2, heightPx = 915 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertTrue(isUprightSurface(widthPx = 673 * 2, heightPx = 841 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertTrue(isUprightSurface(widthPx = 360 * 2, heightPx = 400 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertTrue(isUprightSurface(widthPx = 500 * 2, heightPx = 360 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
    }

    @Test
    fun `wide landscape surfaces place controls beside the touchpad`() {
        assertFalse(isUprightSurface(widthPx = 640 * 2, heightPx = 360 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertFalse(isUprightSurface(widthPx = 892 * 2, heightPx = 412 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
        assertFalse(isUprightSurface(widthPx = 1280 * 2, heightPx = 800 * 2, uprightMaxWidthPx = uprightMaxWidthPx))
    }
}
