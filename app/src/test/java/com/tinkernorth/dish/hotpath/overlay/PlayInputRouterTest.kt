// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_LEFT
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_RIGHT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingSatelliteSink : PlaySatelliteSink {
    var gamepadCalls = 0
    var lastWButtons = 0
    var relV7Calls = 0
    var relV7Result = true
    var lastRelFlags = 0
    var legacyFallbackCalls = 0
    var absCalls = 0
    var lastAbsFlags = 0
    var touchCalls = 0
    var lastTouchEvent = 0
    var penCalls = 0
    var lastPenEventAndTool = 0
    var keyCalls = 0
    var lastKeyMods = 0
    var textCalls = 0

    override fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        gamepadCalls += 1
        lastWButtons = wButtons
    }

    override fun sendPointerRelV7(
        dx: Int,
        dy: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean {
        relV7Calls += 1
        lastRelFlags = flags
        return relV7Result
    }

    override fun sendPointerLegacyFallback(
        dx: Int,
        dy: Int,
        buttons: Int,
        wheelV: Int,
        eventTimeMs: Long,
    ): Boolean {
        legacyFallbackCalls += 1
        return true
    }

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
        absCalls += 1
        lastAbsFlags = flags
        return true
    }

    override fun sendTouchV7(
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean {
        touchCalls += 1
        if (count > 0 && packedContacts.size >= 2) lastTouchEvent = packedContacts[1] and 0xFF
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
        lastPenEventAndTool = eventTypeAndTool
        return true
    }

    override fun sendKeyboardV7(
        hidUsage: Int,
        flags: Int,
        modifiers: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean {
        keyCalls += 1
        lastKeyMods = modifiers
        return true
    }

    override fun sendTextV7(
        seq: Int,
        utf8: ByteArray,
    ): Boolean {
        textCalls += 1
        return true
    }
}

private class RecordingMoonlightSink : PlayMoonlightSink {
    var gamepadCalls = 0
    var relCalls = 0
    var absCalls = 0
    var lastAbsX = 0
    var lastAbsY = 0
    var buttonEdges = 0
    var lastButton = 0
    var lastButtonDown = false
    var scrollCalls = 0
    var hScrollCalls = 0
    var touchCalls = 0
    var lastTouchEvent = -1
    var penCalls = 0
    var lastPenEvent = -1
    var lastPenToolAndBtns = -1
    var keyCalls = 0
    var lastKeyMods = 0
    var textCalls = 0

    override fun sendGamepad(
        wButtons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        gamepadCalls += 1
    }

    override fun sendMouseMoveRel(
        dx: Int,
        dy: Int,
    ) {
        relCalls += 1
    }

    override fun sendMouseMoveAbs(
        x: Int,
        y: Int,
        refWidth: Int,
        refHeight: Int,
    ) {
        absCalls += 1
        lastAbsX = x
        lastAbsY = y
    }

    override fun sendMouseButton(
        down: Boolean,
        moonlightButton: Int,
    ) {
        buttonEdges += 1
        lastButton = moonlightButton
        lastButtonDown = down
    }

    override fun sendMouseScroll(notches120: Int) {
        scrollCalls += 1
    }

    override fun sendMouseHScroll(notches120: Int) {
        hScrollCalls += 1
    }

    override fun sendTouchContact(
        eventType: Int,
        pointerId: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        radius: Float,
    ) {
        touchCalls += 1
        lastTouchEvent = eventType
    }

    override fun sendPen(
        eventType: Int,
        toolAndBtns: Int,
        normX: Float,
        normY: Float,
        pressure: Float,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
    ) {
        penCalls += 1
        lastPenEvent = eventType
        lastPenToolAndBtns = toolAndBtns
    }

    override fun sendKey(
        down: Boolean,
        win32Vk: Int,
        moonlightModifiers: Int,
    ) {
        keyCalls += 1
        lastKeyMods = moonlightModifiers
    }

    override fun sendText(utf8: ByteArray) {
        textCalls += 1
    }
}

private class PlayInputRouterCycle : Runnable {
    private val satSink = RecordingSatelliteSink()
    private val mlSink = RecordingMoonlightSink()
    private val satRouter = PlayInputRouter(isMoonlight = false, satellite = satSink, moonlight = null)
    private val mlRouter = PlayInputRouter(isMoonlight = true, satellite = null, moonlight = mlSink)
    private val contacts = intArrayOf(1, 1 or (0xFF shl 8), 0x4000 or (0x8000 shl 16), 0xFFFF or (16 shl 16))

    override fun run() {
        repeat(500) { i ->
            satRouter.sendGamepadHid(0x01, 8, 120, 0, i, -i, 0, 0, micMuted = false)
            satRouter.sendPointerRel(4, -3, i and 1, 120, 0, rawGame = false, eventTimeUs = i.toLong() * 1000L)
            satRouter.sendPointerAbs(32768, 16384, i and 1, POINTER_ABS_FLAGS_ALL, 0, 0, i.toLong() * 1000L)
            satRouter.sendNativeTouch(0, 1, contacts)
            satRouter.sendPen(0x1102, 1000, 2000, 30000, -10, 15, 90, i.toLong() * 1000L)
            satRouter.sendKey(
                down = (i and 1) == 0,
                hidUsage = 0x04,
                satModifiers = 0x01,
                mlModifiers = 0x02,
                repeat = false,
                eventTimeUs = i.toLong() * 1000L,
            )

            mlRouter.sendGamepadHid(0x01, 8, 120, 0, i, -i, 0, 0, micMuted = false)
            mlRouter.sendPointerRel(4, -3, i and 1, 120, -60, rawGame = false, eventTimeUs = i.toLong() * 1000L)
            mlRouter.sendPointerAbs(32768, 16384, i and 1, POINTER_ABS_FLAGS_ALL, 0, 0, i.toLong() * 1000L)
            mlRouter.sendNativeTouch(0, 1, contacts)
            mlRouter.sendPen(0x1102, 1000, 2000, 30000, -10, 15, 90, i.toLong() * 1000L)
            mlRouter.sendKey(
                down = (i and 1) == 0,
                hidUsage = 0x04,
                satModifiers = 0x01,
                mlModifiers = 0x02,
                repeat = false,
                eventTimeUs = i.toLong() * 1000L,
            )
        }
    }
}

class PlayInputRouterTest {
    @Test
    fun `Satellite router enforces non-zero wire flags and falls back cleanly on v5-v6 hosts`() {
        val sink = RecordingSatelliteSink()
        val router = PlayInputRouter(isMoonlight = false, satellite = sink, moonlight = null)

        assertTrue(router.sendPointerAbs(32768, 32768, ROUTER_MOUSE_BTN_LEFT, flags = 0, wheelV = 0, wheelH = 0, eventTimeUs = 100L))
        assertEquals(POINTER_ABS_FLAGS_ALL, sink.lastAbsFlags)

        assertTrue(router.sendPointerRel(5, -2, ROUTER_MOUSE_BTN_RIGHT, wheelV = 0, wheelH = 0, rawGame = true, eventTimeUs = 200L))
        assertEquals(POINTER_REL_FLAG_HAS_BUTTONS or POINTER_REL_FLAG_RAW_GAME, sink.lastRelFlags)

        sink.relV7Result = false
        assertTrue(router.sendPointerRel(5, -2, ROUTER_MOUSE_BTN_LEFT, wheelV = 120, wheelH = 0, rawGame = false, eventTimeUs = 3000L))
        assertEquals(1, sink.legacyFallbackCalls)

        assertTrue(
            router.sendKey(
                down = true,
                hidUsage = 0x06,
                satModifiers = 0x01,
                mlModifiers = 0x02,
                repeat = false,
                eventTimeUs = 4000L,
            ),
        )
        assertEquals(0x01, sink.lastKeyMods)
    }

    @Test
    fun `Moonlight router delivers gamepad, mouse button diffs, scroll, touch, pen, and Win32 modifier mask`() {
        val sink = RecordingMoonlightSink()
        val router = PlayInputRouter(isMoonlight = true, satellite = null, moonlight = sink)
        router.streamRefWidth = 1920
        router.streamRefHeight = 1080

        router.sendGamepadHid(0x01, 8, 255, 0, 1000, -1000, 0, 0, micMuted = true)
        assertEquals(1, sink.gamepadCalls)

        assertTrue(
            router.sendPointerAbs(
                normX = 65535,
                normY = 32768,
                buttons = ROUTER_MOUSE_BTN_LEFT,
                flags = POINTER_ABS_FLAGS_ALL,
                wheelV = 120,
                wheelH = -60,
                eventTimeUs = 1000L,
            ),
        )
        assertEquals(1920, sink.lastAbsX)
        assertEquals(540, sink.lastAbsY)
        assertEquals(1, sink.buttonEdges)
        assertEquals(MOUSE_BUTTON_LEFT, sink.lastButton)
        assertTrue(sink.lastButtonDown)
        assertEquals(1, sink.scrollCalls)
        assertEquals(1, sink.hScrollCalls)

        // Switching from LMB to RMB emits 2 edges (LMB up, RMB down).
        assertTrue(router.sendPointerRel(0, 0, ROUTER_MOUSE_BTN_RIGHT, 0, 0, rawGame = false, eventTimeUs = 2000L))
        assertEquals(3, sink.buttonEdges)
        assertEquals(MOUSE_BUTTON_RIGHT, sink.lastButton)
        assertTrue(sink.lastButtonDown)

        assertTrue(
            router.sendKey(
                down = true,
                hidUsage = 0x06,
                satModifiers = 0x01,
                mlModifiers = 0x02,
                repeat = false,
                eventTimeUs = 3000L,
            ),
        )
        assertEquals(0x02, sink.lastKeyMods)
    }

    @Test
    fun `native touch and stylus pen wire codes match Satellite types-h and Moonlight control-hpp`() {
        val satSink = RecordingSatelliteSink()
        val mlSink = RecordingMoonlightSink()
        val satRouter = PlayInputRouter(isMoonlight = false, satellite = satSink, moonlight = null)
        val mlRouter = PlayInputRouter(isMoonlight = true, satellite = null, moonlight = mlSink)
        val contacts = IntArray(4)

        contacts[1] = ROUTER_TOUCH_MOVE
        satRouter.sendNativeTouch(0, 1, contacts)
        mlRouter.sendNativeTouch(0, 1, contacts)
        assertEquals(2, satSink.lastTouchEvent)
        assertEquals(3, mlSink.lastTouchEvent)

        contacts[1] = ROUTER_TOUCH_UP
        satRouter.sendNativeTouch(0, 1, contacts)
        mlRouter.sendNativeTouch(0, 1, contacts)
        assertEquals(3, satSink.lastTouchEvent)
        assertEquals(2, mlSink.lastTouchEvent)

        val downToolAndBtns = ROUTER_PEN_TOOL_PEN or ROUTER_PEN_BTN_TIP or ROUTER_PEN_BTN_BARREL1
        val downPacked = ROUTER_PEN_DOWN or (downToolAndBtns shl 8)
        satRouter.sendPen(downPacked, 1000, 2000, 32768, 0, 0, 0, 100L)
        mlRouter.sendPen(downPacked, 1000, 2000, 32768, 0, 0, 0, 100L)
        assertEquals(1, satSink.lastPenEventAndTool and 0xFF)
        assertEquals(0x31, (satSink.lastPenEventAndTool ushr 8) and 0xFF)
        assertEquals(1, mlSink.lastPenEvent)
        assertEquals(0x11, mlSink.lastPenToolAndBtns)

        val movePacked = ROUTER_PEN_MOVE or ((ROUTER_PEN_TOOL_PEN or ROUTER_PEN_BTN_TIP) shl 8)
        satRouter.sendPen(movePacked, 1000, 2000, 32768, 0, 0, 0, 200L)
        mlRouter.sendPen(movePacked, 1000, 2000, 32768, 0, 0, 0, 200L)
        assertEquals(2, satSink.lastPenEventAndTool and 0xFF)
        assertEquals(3, mlSink.lastPenEvent)

        val upPacked = ROUTER_PEN_UP or (ROUTER_PEN_TOOL_PEN shl 8)
        satRouter.sendPen(upPacked, 1000, 2000, 0, 0, 0, 0, 300L)
        mlRouter.sendPen(upPacked, 1000, 2000, 0, 0, 0, 0, 300L)
        assertEquals(3, satSink.lastPenEventAndTool and 0xFF)
        assertEquals(2, mlSink.lastPenEvent)

        val hoverPacked = ROUTER_PEN_HOVER or (ROUTER_PEN_TOOL_PEN shl 8)
        satRouter.sendPen(hoverPacked, 1000, 2000, 0, 0, 0, 0, 400L)
        mlRouter.sendPen(hoverPacked, 1000, 2000, 0, 0, 0, 0, 400L)
        assertEquals(4, satSink.lastPenEventAndTool and 0xFF)
        assertEquals(0, mlSink.lastPenEvent)

        val leavePacked = ROUTER_PEN_LEAVE or (ROUTER_PEN_TOOL_ERASER shl 8)
        satRouter.sendPen(leavePacked, 1000, 2000, 0, 0, 0, 0, 500L)
        mlRouter.sendPen(leavePacked, 1000, 2000, 0, 0, 0, 0, 500L)
        assertEquals(5, satSink.lastPenEventAndTool and 0xFF)
        assertEquals(7, mlSink.lastPenEvent)
    }

    @Test
    fun `steady-state dual-protocol routing allocates zero bytes`() {
        val cycle = PlayInputRouterCycle()
        val allocated = fewestAllocatedBytesDuring(8, cycle::run)
        assertEquals("PlayInputRouter must allocate 0 bytes in steady state", 0L, allocated)
    }
}
