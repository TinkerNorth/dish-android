// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_MIDDLE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_RIGHT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_X1
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_X2
import com.tinkernorth.dish.source.screen.HardwareCursorState

/** Narrow host seam decoupling [PlaySurfaceInputBridge] from `SatelliteConnectionManager`/`ScreenController`. */
internal interface PlaySessionHandleSource {
    fun sessionHandle(connectionId: String): Int

    fun screenEpoch(connectionId: String): Long

    fun readCursorInto(
        connectionId: String,
        into: HardwareCursorState,
        rgbaScratch: ByteArray,
    ): Boolean
}

internal class PlayInputBridgeCallbacks(
    val onSummonOverlay: () -> Unit,
    val onSessionModeChanged: (SessionMode, Boolean) -> Unit,
    val onRequestToggleKeyboard: () -> Unit,
    val onModifierStateChanged: (SoftKeyboardModifierState) -> Unit,
    val onPerformContextClickHaptic: () -> Unit = {},
)

internal class PlayBridgeClocks(
    val elapsedNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    val uptimeMs: () -> Long = SystemClock::uptimeMillis,
)

internal fun androidMouseButtonMask(buttonState: Int): Int {
    var mask = 0
    if ((buttonState and MotionEvent.BUTTON_PRIMARY) != 0) mask = mask or ROUTER_MOUSE_BTN_LEFT
    if ((buttonState and MotionEvent.BUTTON_SECONDARY) != 0) mask = mask or ROUTER_MOUSE_BTN_RIGHT
    if ((buttonState and MotionEvent.BUTTON_TERTIARY) != 0) mask = mask or ROUTER_MOUSE_BTN_MIDDLE
    if ((buttonState and MotionEvent.BUTTON_BACK) != 0) mask = mask or ROUTER_MOUSE_BTN_X1
    if ((buttonState and MotionEvent.BUTTON_FORWARD) != 0) mask = mask or ROUTER_MOUSE_BTN_X2
    return mask
}

internal fun keyboardModifierMask(event: KeyEvent): Int {
    var mask = 0
    if (event.isCtrlPressed) mask = mask or 0x01
    if (event.isShiftPressed) mask = mask or 0x02
    if (event.isAltPressed) mask = mask or 0x04
    if (event.isMetaPressed) mask = mask or 0x08
    return mask
}

internal fun moonlightModifierMask(event: KeyEvent): Int {
    var mask = 0
    if (event.isShiftPressed) mask = mask or 0x01
    if (event.isCtrlPressed) mask = mask or 0x02
    if (event.isAltPressed) mask = mask or 0x04
    if (event.isMetaPressed) mask = mask or 0x08
    return mask
}

internal fun asciiCharToHidUsage(ch: Char): Int {
    val lower = ch.lowercaseChar()
    return when {
        lower in 'a'..'z' -> 0x04 + (lower - 'a')
        lower in '1'..'9' -> 0x1E + (lower - '1')
        lower == '0' -> 0x27
        lower == ' ' -> 0x2C
        else -> 0
    }
}
