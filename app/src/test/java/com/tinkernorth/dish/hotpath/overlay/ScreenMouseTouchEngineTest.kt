// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class CountingSatSink : PlaySatelliteSink {
    var relMoves = 0
    var lastRelButtons = 0
    var lastWheelV = 0
    var absMoves = 0
    var lastAbsButtons = 0
    var touchCalls = 0
    var penCalls = 0

    override fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) = Unit

    override fun sendPointerRelV7(
        dx: Int,
        dy: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean {
        relMoves += 1
        lastRelButtons = buttons
        lastWheelV = wheelV
        return true
    }

    override fun sendPointerLegacyFallback(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        eventTimeMs: Long,
    ): Boolean = true

    override fun sendPointerAbsV7(
        normX: Int,
        normY: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean {
        absMoves += 1
        lastAbsButtons = buttons
        return true
    }

    override fun sendTouchV7(
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean {
        touchCalls += 1
        return true
    }

    override fun sendPenV7(
        eventTypeAndTool: Int,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean {
        penCalls += 1
        return true
    }

    override fun sendKeyboardV7(
        hidUsage: Int,
        flags: Int,
        modifiers: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean = true

    override fun sendTextV7(
        seq: Int,
        utf8: ByteArray,
    ): Boolean = true
}

private class ScreenMouseCycle : Runnable {
    private val mapper =
        ViewportCoordinateMapper().apply {
            setViewport(2400f, 1080f)
            setVideoSize(1920, 1080)
        }
    private val sink = CountingSatSink()
    private val router = PlayInputRouter(isMoonlight = false, satellite = sink, moonlight = null)
    private val engine = ScreenMouseTouchEngine(mapper, router)

    override fun run() {
        repeat(300) { i ->
            val t = i.toLong() * 16L
            engine.onPointerDown(0, 600f, 400f, t, t * 1000L)
            engine.onPointerMove(0, 660f, 430f, t + 8L, (t + 8L) * 1000L)
            engine.onPointerUp(0, 660f, 430f, t + 16L, (t + 16L) * 1000L)
        }
    }
}

class ScreenMouseTouchEngineTest {
    @Test
    fun `trackpad supports zero-delay tap, slide plus second-finger RMB, pinch zoom, and 3-finger gestures`() {
        val mapper =
            ViewportCoordinateMapper().apply {
                setViewport(2400f, 1080f)
                setVideoSize(1920, 1080)
            }
        val sink = CountingSatSink()
        val router = PlayInputRouter(isMoonlight = false, satellite = sink, moonlight = null)
        val engine = ScreenMouseTouchEngine(mapper, router)

        // 1. Zero-delay 1-finger tap emits LMB down and returns PULSE_LMB_UP.
        engine.onPointerDown(0, 800f, 500f, 100L, 100_000L)
        val tapFlags = engine.onPointerUp(0, 802f, 501f, 160L, 160_000L)
        assertTrue((tapFlags and MOUSE_GESTURE_PULSE_LMB_UP) != 0)
        assertEquals(ROUTER_MOUSE_BTN_LEFT, sink.lastRelButtons)
        engine.releasePulsedButton(ROUTER_MOUSE_BTN_LEFT, 195_000L)
        assertEquals(0, sink.lastRelButtons)

        // 2. Slide + 2nd-finger tap triggers RMB without lifting finger 0.
        engine.onPointerDown(0, 800f, 500f, 1000L, 1_000_000L)
        engine.onPointerMove(0, 900f, 500f, 1032L, 1_032_000L)
        engine.onPointerDown(1, 1000f, 500f, 1048L, 1_048_000L)
        val rmbFlags = engine.onPointerUp(1, 1002f, 502f, 1100L, 1_100_000L)
        assertTrue((rmbFlags and MOUSE_GESTURE_PULSE_RMB_UP) != 0)
        assertEquals(ROUTER_MOUSE_BTN_RIGHT, sink.lastRelButtons)
        engine.releasePulsedButton(ROUTER_MOUSE_BTN_RIGHT, 1_135_000L)
        engine.onPointerUp(0, 900f, 500f, 1150L, 1_150_000L)

        // 3. Two-finger pinch zooms viewport.
        engine.onPointerDown(0, 900f, 540f, 2000L, 2_000_000L)
        engine.onPointerDown(1, 1100f, 540f, 2010L, 2_010_000L)
        val zoomFlags = engine.onPointerMove(1, 1300f, 540f, 2040L, 2_040_000L)
        assertTrue((zoomFlags and MOUSE_GESTURE_ZOOM_CHANGED) != 0)
        assertTrue(mapper.isZoomed)
        engine.onPointerUp(1, 1300f, 540f, 2060L, 2_060_000L)
        engine.onPointerUp(0, 900f, 540f, 2070L, 2_070_000L)

        // 4. 3-finger tap toggles keyboard; 3-finger swipe down summons overlay.
        engine.onPointerDown(0, 700f, 400f, 3000L, 3_000_000L)
        engine.onPointerDown(1, 800f, 400f, 3005L, 3_005_000L)
        engine.onPointerDown(2, 900f, 400f, 3010L, 3_010_000L)
        val kbFlags = engine.onPointerUp(2, 900f, 400f, 3080L, 3_080_000L)
        assertTrue((kbFlags and MOUSE_GESTURE_TOGGLE_KEYBOARD) != 0)
        engine.onPointerUp(1, 800f, 400f, 3090L, 3_090_000L)
        engine.onPointerUp(0, 700f, 400f, 3100L, 3_100_000L)

        engine.onPointerDown(0, 700f, 300f, 4000L, 4_000_000L)
        engine.onPointerDown(1, 800f, 300f, 4005L, 4_005_000L)
        engine.onPointerDown(2, 900f, 300f, 4010L, 4_010_000L)
        engine.onPointerMove(0, 700f, 460f, 4030L, 4_030_000L)
        engine.onPointerMove(1, 800f, 460f, 4035L, 4_035_000L)
        val ovFlags = engine.onPointerMove(2, 900f, 460f, 4040L, 4_040_000L)
        assertTrue((ovFlags and MOUSE_GESTURE_SUMMON_OVERLAY) != 0)
    }

    @Test
    fun `native touch mode resets zoom and emits packed contacts and pen events`() {
        val mapper =
            ViewportCoordinateMapper().apply {
                setViewport(1920f, 1080f)
                setVideoSize(1920, 1080)
                applyZoomPan(2.0f, 960f, 540f, 0f, 0f)
            }
        val sink = CountingSatSink()
        val router = PlayInputRouter(isMoonlight = false, satellite = sink, moonlight = null)
        val engine = ScreenMouseTouchEngine(mapper, router)

        engine.setMode(MOUSE_ENGINE_MODE_NATIVE_TOUCH)
        assertEquals(1.0f, mapper.scale, 0.001f)
        engine.onPointerDown(0, 500f, 500f, 100L, 100_000L)
        assertEquals(1, sink.touchCalls)
        assertTrue(engine.onPenEvent(1, 0x01, 500f, 500f, 0.5f, 10, -10, 0, 200_000L))
        assertEquals(1, sink.penCalls)
    }

    @Test
    fun `steady-state touch mouse tracking allocates zero bytes`() {
        val cycle = ScreenMouseCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals(0L, allocated)
    }
}
