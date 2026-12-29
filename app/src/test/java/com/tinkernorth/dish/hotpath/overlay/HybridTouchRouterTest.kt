// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class HybridTouchRouterCycle : Runnable {
    private val router = HybridTouchRouter()

    override fun run() {
        repeat(1_000) { i ->
            val p0 = i and 7
            val p1 = (i + 1) and 7
            router.onPointerDown(p0, hitGamepad = true)
            router.onPointerDown(p1, hitGamepad = false)
            router.ownerOf(p0)
            router.ownerOf(p1)
            router.hasGamepadPointers()
            router.hasCanvasPointers()
            router.onPointerUp(p0)
            router.onPointerUp(p1)
        }
    }
}

class HybridTouchRouterTest {
    @Test
    fun `routes simultaneous left-stick and right-mouse aim cleanly in both landing orders`() {
        val router = HybridTouchRouter()

        // Order A: Left thumb lands on stick (pointer 0), then right thumb aims mouse (pointer 1).
        assertEquals(HYBRID_OWNER_GAMEPAD, router.onPointerDown(0, hitGamepad = true))
        assertEquals(HYBRID_OWNER_CANVAS, router.onPointerDown(1, hitGamepad = false))
        assertTrue(router.hasGamepadPointers())
        assertTrue(router.hasCanvasPointers())
        assertEquals(HYBRID_OWNER_GAMEPAD, router.ownerOf(0))
        assertEquals(HYBRID_OWNER_CANVAS, router.ownerOf(1))

        assertEquals(HYBRID_OWNER_GAMEPAD, router.onPointerUp(0))
        assertFalse(router.hasGamepadPointers())
        assertTrue(router.hasCanvasPointers())
        assertEquals(HYBRID_OWNER_CANVAS, router.onPointerUp(1))
        assertFalse(router.hasCanvasPointers())

        // Order B: Right thumb aims mouse first (pointer 3), then left thumb grabs stick (pointer 4).
        assertEquals(HYBRID_OWNER_CANVAS, router.onPointerDown(3, hitGamepad = false))
        assertEquals(HYBRID_OWNER_GAMEPAD, router.onPointerDown(4, hitGamepad = true))
        assertEquals(HYBRID_OWNER_CANVAS, router.ownerOf(3))
        assertEquals(HYBRID_OWNER_GAMEPAD, router.ownerOf(4))
        router.reset()
        assertFalse(router.hasGamepadPointers())
        assertFalse(router.hasCanvasPointers())
        assertEquals(HYBRID_OWNER_NONE, router.ownerOf(3))
    }

    @Test
    fun `steady-state hybrid multi-touch routing allocates zero bytes`() {
        val cycle = HybridTouchRouterCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals("HybridTouchRouter must allocate 0 bytes in steady state", 0L, allocated)
    }
}
