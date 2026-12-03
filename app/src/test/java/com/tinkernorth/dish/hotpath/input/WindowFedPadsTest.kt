// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowFedPadsTest {
    @Test
    fun `a framework pad's slot needs the window`() {
        assertTrue(slotNeedsTheWindow(FRAMEWORK_PAD.toString()))
    }

    @Test
    fun `the on-screen pad's slot needs the window`() {
        assertTrue(slotNeedsTheWindow(ON_SCREEN_SLOT))
    }

    @Test
    fun `a Direct pad's slot plays without the window`() {
        assertFalse(slotNeedsTheWindow(DIRECT_PAD.toString()))
    }

    @Test
    fun `only the framework pads are fed by the window`() {
        val fed = windowFedPadIds(setOf(DIRECT_PAD, FRAMEWORK_PAD, ANOTHER_FRAMEWORK_PAD))

        assertEquals(listOf(FRAMEWORK_PAD, ANOTHER_FRAMEWORK_PAD), fed)
    }

    @Test
    fun `with only Direct pads the window feeds none`() {
        assertEquals(emptyList<Int>(), windowFedPadIds(setOf(DIRECT_PAD)))
    }

    private companion object {
        const val DIRECT_PAD = -1000
        const val FRAMEWORK_PAD = 7
        const val ANOTHER_FRAMEWORK_PAD = 12
        const val ON_SCREEN_SLOT = "virtual"
    }
}
