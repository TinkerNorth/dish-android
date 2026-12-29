// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.composer.StickyModifierKey
import com.tinkernorth.dish.core.jni.NATIVE_CHORD_EVENT_OVERLAY
import com.tinkernorth.dish.core.jni.NATIVE_CHORD_EVENT_TOGGLE_MODE
import com.tinkernorth.dish.core.jni.PlayInterceptNativeGateway
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.PlaySatelliteSink
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.screen.HardwareCursorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePlayCursorSink : PlayCursorSink {
    var virtualVisible = false
    var virtualX = 0
    var virtualY = 0
    var clearedCount = 0

    override fun updateHardwareCursor(state: HardwareCursorState) = Unit

    override fun updateVirtualMouse(
        visible: Boolean,
        xNorm: Int,
        yNorm: Int,
    ) {
        virtualVisible = visible
        virtualX = xNorm
        virtualY = yNorm
    }

    override fun clearCursor() {
        virtualVisible = false
        clearedCount++
    }
}

private class FakePlayInterceptGateway : PlayInterceptNativeGateway {
    var chordEvent = 0
    var packedSessionMode = 0L
    val interceptFlags = mutableListOf<Triple<Boolean, Boolean, Boolean>>()
    val sentModes = mutableListOf<Int>()

    override fun pollPlayChordAndTimers(nowMs: Long): Int {
        val current = chordEvent
        chordEvent = 0
        return current
    }

    override fun readDesktopPadSnapshot(out7: IntArray): Boolean = false

    override fun setPlayInterceptFlags(
        active: Boolean,
        desktopMode: Boolean,
        overlayOpen: Boolean,
    ) {
        interceptFlags.add(Triple(active, desktopMode, overlayOpen))
    }

    override fun getPackedSessionMode(handle: Int): Long = packedSessionMode

    override fun sendSessionMode(
        handle: Int,
        modeCode: Int,
        reason: Int,
        flags: Int,
        epoch: Long,
    ): Boolean {
        sentModes.add(modeCode)
        return true
    }
}

private class FakeSessionHandleSource(
    private val handle: Int = 7,
    private val epoch: Long = 3L,
) : PlaySessionHandleSource {
    override fun sessionHandle(connectionId: String): Int = handle

    override fun screenEpoch(connectionId: String): Long = epoch

    override fun readCursorInto(
        connectionId: String,
        into: HardwareCursorState,
        rgbaScratch: ByteArray,
    ): Boolean = false
}

private class RecordingSatelliteInputSink : PlaySatelliteSink {
    val keyEvents = mutableListOf<Pair<Int, Int>>()
    val texts = mutableListOf<String>()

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
    ): Boolean = true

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
    ): Boolean = true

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
    ): Boolean {
        keyEvents.add(hidUsage to modifiers)
        return true
    }

    override fun sendTextV7(
        seq: Int,
        utf8: ByteArray,
    ): Boolean {
        texts.add(utf8.decodeToString())
        return true
    }
}

private class RecordingBridgeCallbacks {
    var overlaySummons = 0
    val modeChanges = mutableListOf<Pair<SessionMode, Boolean>>()
    val modUpdates = mutableListOf<SoftKeyboardModifierState>()

    fun recordOverlaySummon() {
        overlaySummons++
    }

    fun recordModeChange(
        mode: SessionMode,
        announce: Boolean,
    ) {
        modeChanges.add(mode to announce)
    }

    fun noopKeyboardToggle() = Unit

    fun toCallbacks(): PlayInputBridgeCallbacks =
        PlayInputBridgeCallbacks(
            onSummonOverlay = ::recordOverlaySummon,
            onSessionModeChanged = ::recordModeChange,
            onRequestToggleKeyboard = ::noopKeyboardToggle,
            onModifierStateChanged = modUpdates::add,
        )
}

class PlaySurfaceInputBridgeTest {
    @Test
    fun `native chords summon overlay and toggle session mode through gateway without JNI`() {
        val cursor = FakePlayCursorSink()
        val gateway = FakePlayInterceptGateway()
        val satSink = RecordingSatelliteInputSink()
        val recorded = RecordingBridgeCallbacks()
        val bridge =
            PlaySurfaceInputBridge(
                connectionId = "pc-1",
                isTelevision = false,
                cursorSink = cursor,
                mapper = ViewportCoordinateMapper(),
                router = PlayInputRouter(isMoonlight = false, satellite = satSink, moonlight = null),
                nativeGateway = gateway,
                sessionSource = FakeSessionHandleSource(),
                callbacks = recorded.toCallbacks(),
                clocks = PlayBridgeClocks(elapsedNanos = { 10_000_000L }, uptimeMs = { 100L }),
            )

        bridge.setSurfaceActive(active = true, overlayOpen = false)
        gateway.chordEvent = NATIVE_CHORD_EVENT_OVERLAY
        bridge.pollFastState(overlayOrDialogOpen = false)
        assertEquals(1, recorded.overlaySummons)

        gateway.chordEvent = NATIVE_CHORD_EVENT_TOGGLE_MODE
        bridge.pollFastState(overlayOrDialogOpen = false)
        assertEquals(SessionMode.DESKTOP, bridge.sessionMode)
        assertTrue(cursor.virtualVisible)
        assertEquals(listOf(SessionMode.DESKTOP.wireCode), gateway.sentModes)
        assertEquals(listOf(SessionMode.DESKTOP to true), recorded.modeChanges)
    }

    @Test
    fun `sticky modifiers combine with single-character IME commit and release on one-shot consumption`() {
        val satSink = RecordingSatelliteInputSink()
        val recorded = RecordingBridgeCallbacks()
        val bridge =
            PlaySurfaceInputBridge(
                connectionId = "pc-1",
                isTelevision = false,
                cursorSink = FakePlayCursorSink(),
                mapper = ViewportCoordinateMapper(),
                router = PlayInputRouter(isMoonlight = false, satellite = satSink, moonlight = null),
                nativeGateway = FakePlayInterceptGateway(),
                sessionSource = FakeSessionHandleSource(),
                callbacks = recorded.toCallbacks(),
                clocks = PlayBridgeClocks(elapsedNanos = { 20_000_000L }, uptimeMs = { 200L }),
            )

        bridge.tapStickyModifier(StickyModifierKey.CTRL)
        bridge.onImeCommitText("c")
        assertTrue(satSink.keyEvents.any { it.first == 0x06 && it.second == 0x01 })
        assertTrue(satSink.texts.isEmpty())
        assertEquals(SoftKeyboardModifierState(), bridge.currentModifierState)

        bridge.onImeCommitText("hello")
        assertEquals(listOf("hello"), satSink.texts)
        assertTrue(recorded.modUpdates.isNotEmpty())
    }
}
