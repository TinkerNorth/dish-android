// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class ViewportMapperCycle : Runnable {
    private val mapper = ViewportCoordinateMapper()
    private val norm = IntArray(2)
    private val view = FloatArray(2)
    private val clip = IntArray(4)

    init {
        mapper.setViewport(2400f, 1080f)
        mapper.setVideoSize(1920, 1080)
    }

    override fun run() {
        repeat(500) { i ->
            mapper.applyZoomPan(1.001f, 1200f, 540f, 1f, -1f)
            mapper.inverseTouchToNorm(600f + (i % 400), 300f + (i % 200), 48f, clampDuringDrag = false, outNorm2 = norm)
            mapper.forwardNormToView(norm[0], norm[1], view)
            mapper.computeSurfaceClipBounds(1920, 1080, clip)
        }
        mapper.resetZoom()
    }
}

class ViewportCoordinateMapperTest {
    @Test
    fun `19_5 to 9 phone letterbox inverse and forward mapping round-trips under 0_5 px at 1x and 2_5x zoom`() {
        val mapper = ViewportCoordinateMapper()
        mapper.setViewport(2400f, 1080f)
        mapper.setVideoSize(1920, 1080)
        // Video occupies X in [240..2160], Y in [0..1080].
        assertEquals(240f, mapper.fitX, 0.01f)
        assertEquals(1920f, mapper.fitW, 0.01f)

        val norm = IntArray(2)
        val roundTrip = FloatArray(2)

        // Bezel letterbox guard rejects tap 100 px inside pillarbox when bezelGuardPx = 48.
        assertFalse(mapper.inverseTouchToNorm(100f, 540f, 48f, clampDuringDrag = false, outNorm2 = norm))
        // Active drag clamps cleanly to left video edge (normX = 0).
        assertTrue(mapper.inverseTouchToNorm(100f, 540f, 48f, clampDuringDrag = true, outNorm2 = norm))
        assertEquals(0, norm[0])

        // Zoom to 2.5x around center, pan slightly, and verify < 0.5 px round-trip precision.
        mapper.applyZoomPan(2.5f, 1200f, 540f, 120f, -80f)
        assertTrue(mapper.isZoomed)
        assertTrue(mapper.inverseTouchToNorm(1350f, 420f, 48f, clampDuringDrag = false, outNorm2 = norm))
        mapper.forwardNormToView(norm[0], norm[1], roundTrip)
        assertEquals(1350f, roundTrip[0], 0.5f)
        assertEquals(420f, roundTrip[1], 0.5f)

        val clip = IntArray(4)
        mapper.computeSurfaceClipBounds(1920, 1080, clip)
        assertTrue(clip[0] in 0..clip[2])
        assertTrue(clip[2] <= 1920)
        assertTrue(clip[1] in 0..clip[3])
        assertTrue(clip[3] <= 1080)
    }

    @Test
    fun `steady-state mapping allocates zero bytes`() {
        val cycle = ViewportMapperCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
