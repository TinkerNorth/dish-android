// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import kotlin.math.hypot
import kotlin.math.max

// Tracks two-finger touch coordinates, tap-to-click detection, and CLICK-mode button state
// for the on-screen gamepad's trackpad zone.
internal class GamepadTrackpadTracker {
    var mode: GamepadTouchView.TrackpadMode = GamepadTouchView.TrackpadMode.NONE
    var tapSlopPx: Float = 0f

    // Wire-shaped trackpad snapshot, mutated in place like [GamepadState].
    val state = TouchpadState()

    private class TouchStart(
        val downX: Float,
        val downY: Float,
        val downTimeMs: Long,
        val xNorm: Short,
        val yNorm: Short,
        var moved: Boolean = false,
    )

    private val slotForPointer = HashMap<Int, Int>(4)
    private val touches = HashMap<Int, TouchStart>(4)
    private val clickPointers = mutableSetOf<Int>()
    private var nextTrackingId = 0
    private var dirty = false
    private var pendingTap: GamepadGestureRecognizer.TrackpadTap? = null

    val hasActiveTouch: Boolean get() = slotForPointer.isNotEmpty()

    fun isClickPointer(pid: Int): Boolean = pid in clickPointers

    fun isTouchPointer(pid: Int): Boolean = slotForPointer.containsKey(pid)

    fun consumeDirty(): Boolean {
        val wasDirty = dirty
        dirty = false
        return wasDirty
    }

    fun takePendingTap(): GamepadGestureRecognizer.TrackpadTap? {
        val tap = pendingTap
        pendingTap = null
        return tap
    }

    fun reset() {
        slotForPointer.clear()
        touches.clear()
        clickPointers.clear()
        pendingTap = null

        if (!state.anyFingerDown()) return
        // Clean lift so the receiver never keeps a finger the screen no longer holds.
        state.finger0Active = false
        state.finger1Active = false
        state.finger0X = 0
        state.finger0Y = 0
        state.finger1X = 0
        state.finger1Y = 0
        state.buttonPressed = false
        dirty = true
    }

    // Returns true if this pointer claimed CLICK mode (caller sets BTN_TOUCHPAD_CLICK).
    fun pointerDown(
        pid: Int,
        x: Float,
        y: Float,
        tp: Box,
        timeMs: Long,
    ): Boolean {
        if (mode == GamepadTouchView.TrackpadMode.CLICK) {
            clickPointers += pid
            return true
        }
        val slot =
            when {
                !state.finger0Active -> 0
                !state.finger1Active -> 1
                else -> return false
            }
        slotForPointer[pid] = slot
        val trackingId = nextTrackingId++ and TRACKING_ID_WRAP_MASK
        val xNorm = norm(x, tp.centerX, tp.width)
        val yNorm = norm(y, tp.centerY, tp.height)
        if (slot == 0) {
            state.finger0Active = true
            state.finger0TrackingId = trackingId
            state.finger0X = xNorm
            state.finger0Y = yNorm
        } else {
            state.finger1Active = true
            state.finger1TrackingId = trackingId
            state.finger1X = xNorm
            state.finger1Y = yNorm
        }
        state.eventTimeMs = timeMs
        touches[pid] = TouchStart(x, y, timeMs, xNorm, yNorm)
        dirty = true
        return false
    }

    fun pointerMove(
        pid: Int,
        x: Float,
        y: Float,
        tp: Box?,
        eventTimeMs: Long,
    ) {
        val slot = slotForPointer[pid] ?: return
        tp ?: return
        val xNorm = norm(x, tp.centerX, tp.width)
        val yNorm = norm(y, tp.centerY, tp.height)
        if (slot == 0) {
            state.finger0X = xNorm
            state.finger0Y = yNorm
        } else {
            state.finger1X = xNorm
            state.finger1Y = yNorm
        }
        state.eventTimeMs = eventTimeMs
        dirty = true
        touches[pid]?.let { touch ->
            if (!touch.moved && hypot(x - touch.downX, y - touch.downY) > tapSlopPx) {
                touch.moved = true
            }
        }
    }

    // Returns true when no click pointers remain (caller clears BTN_TOUCHPAD_CLICK).
    fun releaseClick(pid: Int): Boolean {
        clickPointers.remove(pid)
        return clickPointers.isEmpty()
    }

    fun pointerUp(
        pid: Int,
        eventTimeMs: Long,
    ) {
        val slot = slotForPointer.remove(pid) ?: return
        if (slot == 0) {
            state.finger0Active = false
            state.finger0X = 0
            state.finger0Y = 0
        } else {
            state.finger1Active = false
            state.finger1X = 0
            state.finger1Y = 0
        }
        state.eventTimeMs = eventTimeMs
        dirty = true
        val touch = touches.remove(pid) ?: return
        val isQuickStillLift = !touch.moved && eventTimeMs - touch.downTimeMs <= TRACKPAD_TAP_MAX_MS
        val padIsClear = !state.anyFingerDown()
        if (isQuickStillLift && padIsClear) {
            pendingTap =
                GamepadGestureRecognizer.TrackpadTap(
                    x = touch.xNorm,
                    y = touch.yNorm,
                    trackingId = nextTrackingId++ and TRACKING_ID_WRAP_MASK,
                    eventTimeMs = eventTimeMs,
                )
        }
    }

    // Same int16 normalisation as TouchpadSurfaceView, rect-relative; the receiver owns
    // the mapping to the emulated pad's own coordinate space.
    private fun norm(
        v: Float,
        center: Float,
        span: Float,
    ): Short {
        val s = max(span, 1f)
        val lo = center - s / 2f
        return spanToWire(v - lo, s)
    }
}
