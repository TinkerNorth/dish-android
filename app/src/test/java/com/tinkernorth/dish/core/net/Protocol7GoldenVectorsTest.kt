// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.sessionModeOfCode
import com.tinkernorth.dish.hotpath.overlay.POINTER_ABS_FLAGS_ALL
import com.tinkernorth.dish.hotpath.overlay.POINTER_ABS_FLAG_HAS_MOVE
import com.tinkernorth.dish.hotpath.overlay.POINTER_REL_FLAG_HAS_BUTTONS
import com.tinkernorth.dish.hotpath.overlay.POINTER_REL_FLAG_RAW_GAME
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.PlayMoonlightSink
import com.tinkernorth.dish.hotpath.overlay.PlaySatelliteSink
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins Protocol v7 input wire semantics on the Kotlin side alongside native C++ golden hex
 * vectors in `app/src/test/cpp/protocol7_wire_test.cpp` (Errata §1.5.A).
 */
class Protocol7GoldenVectorsTest {
    @Test
    fun `session mode wire codes match Errata 0x0020 specification`() {
        assertEquals(0, SessionMode.DESKTOP.wireCode)
        assertEquals(1, SessionMode.GAME.wireCode)
        assertEquals(SessionMode.DESKTOP, sessionModeOfCode(0))
        assertEquals(SessionMode.GAME, sessionModeOfCode(1))
    }

    @Test
    fun `MSG_POINTER_ABS and MSG_POINTER_REL always set non-zero flags`() {
        val sink = RecordingSatelliteSink()
        val router = PlayInputRouter(isMoonlight = false, satellite = sink, moonlight = null)

        assertTrue(
            router.sendPointerAbs(
                normX = 32768,
                normY = 32768,
                buttons = ROUTER_MOUSE_BTN_LEFT,
                flags = 0,
                wheelV = 0,
                wheelH = 0,
                eventTimeUs = 1_000L,
            ),
        )
        assertEquals(POINTER_ABS_FLAGS_ALL, sink.lastAbsFlags)

        assertTrue(
            router.sendPointerRel(
                dx = 10,
                dy = -5,
                buttons = 0,
                wheelV = 120,
                wheelH = 0,
                rawGame = true,
                eventTimeUs = 2_000L,
            ),
        )
        assertEquals(POINTER_REL_FLAG_HAS_BUTTONS or POINTER_REL_FLAG_RAW_GAME, sink.lastRelFlags)
    }

    @Test
    fun `Moonlight router forwards gamepad, relative mouse, abs mouse, and keyboard without drop`() {
        val ml = RecordingMoonlightSink()
        val router = PlayInputRouter(isMoonlight = true, satellite = null, moonlight = ml)

        router.sendGamepadHid(
            hidButtons = 0x0001,
            hatSwitch = 8,
            lt = 255,
            rt = 0,
            lx = 12000,
            ly = -4000,
            rx = 0,
            ry = 0,
            micMuted = false,
        )
        assertTrue(
            router.sendPointerRel(
                dx = 5,
                dy = -3,
                buttons = ROUTER_MOUSE_BTN_LEFT,
                wheelV = 120,
                wheelH = 0,
                rawGame = false,
                eventTimeUs = 1_000L,
            ),
        )
        assertTrue(
            router.sendPointerAbs(
                normX = 16384,
                normY = 49152,
                buttons = 0,
                flags = POINTER_ABS_FLAG_HAS_MOVE,
                wheelV = 0,
                wheelH = 0,
                eventTimeUs = 2_000L,
            ),
        )
        assertTrue(
            router.sendKey(
                down = true,
                hidUsage = 0x04,
                satModifiers = 0x01,
                mlModifiers = 0x02,
                repeat = false,
                eventTimeUs = 3_000L,
            ),
        )

        assertTrue(ml.gamepadCalls > 0)
        assertTrue(ml.relMouseCalls > 0)
        assertTrue(ml.absMouseCalls > 0)
        assertTrue(ml.buttonCalls > 0)
        assertTrue(ml.scrollCalls > 0)
        assertTrue(ml.keyCalls > 0)
    }

    private class RecordingSatelliteSink : PlaySatelliteSink {
        var lastAbsFlags: Int = 0
        var lastRelFlags: Int = 0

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
            lastRelFlags = flags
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
            lastAbsFlags = flags
            return true
        }

        override fun sendTouchV7(
            flags: Int,
            count: Int,
            packedContacts: IntArray,
        ): Boolean = true

        override fun sendPenV7(
            eventTypeAndTool: Int,
            normX: Int,
            normY: Int,
            pressure: Int,
            tiltXDeg: Int,
            tiltYDeg: Int,
            rotationDeg: Int,
            eventTimeUs: Long,
        ): Boolean = true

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

    private class RecordingMoonlightSink : PlayMoonlightSink {
        var gamepadCalls = 0
        var relMouseCalls = 0
        var absMouseCalls = 0
        var buttonCalls = 0
        var scrollCalls = 0
        var keyCalls = 0

        override fun sendGamepad(
            wButtons: Int,
            lt: Int,
            rt: Int,
            lx: Int,
            ly: Int,
            rx: Int,
            ry: Int,
        ) {
            gamepadCalls++
        }

        override fun sendMouseMoveRel(
            dx: Int,
            dy: Int,
        ) {
            relMouseCalls++
        }

        override fun sendMouseMoveAbs(
            x: Int,
            y: Int,
            refWidth: Int,
            refHeight: Int,
        ) {
            absMouseCalls++
        }

        override fun sendMouseButton(
            down: Boolean,
            moonlightButton: Int,
        ) {
            buttonCalls++
        }

        override fun sendMouseScroll(notches120: Int) {
            scrollCalls++
        }

        override fun sendMouseHScroll(notches120: Int) = Unit

        override fun sendTouchContact(
            eventType: Int,
            pointerId: Int,
            normX: Float,
            normY: Float,
            pressure: Float,
            radius: Float,
        ) = Unit

        override fun sendPen(
            eventType: Int,
            toolAndBtns: Int,
            normX: Float,
            normY: Float,
            pressure: Float,
            tiltXDeg: Int,
            tiltYDeg: Int,
            rotationDeg: Int,
        ) = Unit

        override fun sendKey(
            down: Boolean,
            win32Vk: Int,
            moonlightModifiers: Int,
        ) {
            keyCalls++
        }

        override fun sendText(utf8: ByteArray) = Unit
    }
}
