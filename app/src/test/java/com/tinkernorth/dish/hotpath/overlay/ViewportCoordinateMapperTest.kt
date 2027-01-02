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
    fun `handles zero viewport, unconfigured video, top-bottom letterbox, pan clamp, and degenerate clip bounds`() {
        val mapper = ViewportCoordinateMapper()
        val norm = IntArray(2)
        val view = FloatArray(2)
        val clip = IntArray(4)

        // Zero viewport: inverse returns false, forward outputs (0, 0), zoom/pan are no-ops.
        mapper.applyZoomPan(2.0f, 100f, 100f, 10f, 10f)
        mapper.panBy(20f, 20f)
        assertFalse(mapper.inverseTouchToNorm(100f, 100f, 0f, clampDuringDrag = false, outNorm2 = norm))
        mapper.forwardNormToView(32_768, 32_768, view)
        assertEquals(0f, view[0], 0.001f)
        assertEquals(0f, view[1], 0.001f)
        mapper.computeSurfaceClipBounds(1920, 1080, clip)
        assertEquals(1920, clip[2])
        assertEquals(1080, clip[3])

        // Viewport set without video size fills entire viewport.
        mapper.setViewport(1000f, 1000f)
        assertEquals(1000f, mapper.fitW, 0.01f)
        assertEquals(1000f, mapper.fitH, 0.01f)
        mapper.panBy(50f, 50f)
        assertEquals(0f, mapper.panX, 0.001f)
        assertEquals(0f, mapper.panY, 0.001f)

        // Wide video inside square viewport -> horizontal letterbox bars top & bottom.
        mapper.setVideoSize(2000, 1000)
        assertEquals(0f, mapper.fitX, 0.01f)
        assertEquals(250f, mapper.fitY, 0.01f)
        assertEquals(1000f, mapper.fitW, 0.01f)
        assertEquals(500f, mapper.fitH, 0.01f)
        assertFalse(mapper.inverseTouchToNorm(500f, 100f, 40f, clampDuringDrag = false, outNorm2 = norm))
        assertFalse(mapper.inverseTouchToNorm(500f, 900f, 40f, clampDuringDrag = false, outNorm2 = norm))

        // Zoomed panBy clamps to bounds and computeSurfaceClipBounds handles zero surface.
        mapper.applyZoomPan(3.0f, 500f, 500f, 0f, 0f)
        mapper.panBy(10_000f, -10_000f)
        assertEquals(1000f, mapper.panX, 0.5f)
        assertEquals(-250f, mapper.panY, 0.5f)
        mapper.computeSurfaceClipBounds(0, 0, clip)
        assertEquals(0, clip[2])
        assertEquals(0, clip[3])

        // Clearing viewport resets fit rect to zero.
        mapper.setViewport(0f, 0f)
        assertEquals(0f, mapper.fitW, 0.001f)
        assertEquals(0f, mapper.fitH, 0.001f)
    }

    @Test
    fun `steady-state mapping allocates zero bytes`() {
        val cycle = ViewportMapperCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
