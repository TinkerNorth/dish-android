// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.tinkernorth.dish.R
import com.tinkernorth.dish.hotpath.overlay.MOUSE_GESTURE_PULSE_LMB_UP
import com.tinkernorth.dish.hotpath.overlay.MOUSE_GESTURE_PULSE_RMB_UP
import com.tinkernorth.dish.hotpath.overlay.MOUSE_GESTURE_SUMMON_OVERLAY
import com.tinkernorth.dish.hotpath.overlay.MOUSE_GESTURE_TOGGLE_KEYBOARD
import com.tinkernorth.dish.hotpath.overlay.MOUSE_GESTURE_ZOOM_CHANGED
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_RIGHT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_BTN_BARREL1
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_BTN_BARREL2
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_BTN_INVERTED
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_BTN_TIP
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_CANCEL
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_DOWN
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_HOVER
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_LEAVE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_MOVE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_TOOL_ERASER
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_TOOL_PEN
import com.tinkernorth.dish.hotpath.overlay.ROUTER_PEN_UP
import com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

interface PlayMouseCanvasCallback {
    fun onToggleKeyboardGesture()

    fun onSummonOverlayGesture()

    fun onViewportTransformChanged()
}

/**
 * Full-screen transparent Screen-as-Mouse / Direct Touch / Native Multi-Touch / Stylus surface
 * rendered over the live `SurfaceView` with zero veil and zero watermark (D-106).
 *
 * Strictly reads all pixel thresholds from XML dimension resources (zero `displayMetrics.density`
 * math, obeying `UiDisciplineRulesTest`) and reuses pre-allocated tap-release runnables.
 */
class PlayMouseTouchCanvasView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        private var engine: ScreenMouseTouchEngine? = null
        private var callback: PlayMouseCanvasCallback? = null
        private val releaseLmbRunnable = Runnable(::releasePulsedLmb)
        private val releaseRmbRunnable = Runnable(::releasePulsedRmb)

        fun attach(
            engine: ScreenMouseTouchEngine,
            callback: PlayMouseCanvasCallback,
        ) {
            this.engine = engine
            this.callback = callback
            val res = resources
            engine.configureThresholds(
                tapSlopPx = res.getDimension(R.dimen.play_touch_tap_slop),
                scrollUnitPx = res.getDimension(R.dimen.play_touch_scroll_unit),
                pinchSlopPx = res.getDimension(R.dimen.play_touch_pinch_slop),
                swipeDownPx = res.getDimension(R.dimen.play_touch_swipe_down),
                bezelGuardPx = res.getDimension(R.dimen.play_touch_bezel_guard),
                pxPerDp = res.getDimension(R.dimen.play_touch_dp_unit),
            )
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(releaseLmbRunnable)
            removeCallbacks(releaseRmbRunnable)
            super.onDetachedFromWindow()
        }

        override fun onHoverEvent(event: MotionEvent): Boolean {
            val activeEngine = engine ?: return false
            val idx = event.actionIndex
            val toolType = if (idx in 0 until event.pointerCount) event.getToolType(idx) else MotionEvent.TOOL_TYPE_UNKNOWN
            if (toolType != MotionEvent.TOOL_TYPE_STYLUS && toolType != MotionEvent.TOOL_TYPE_ERASER) {
                return super.onHoverEvent(event)
            }
            return handleStylusEvent(activeEngine, event, event.actionMasked, idx, toolType)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val activeEngine = engine ?: return false
            val action = event.actionMasked
            val idx = event.actionIndex
            val toolType = if (idx in 0 until event.pointerCount) event.getToolType(idx) else MotionEvent.TOOL_TYPE_FINGER
            if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
                return handleStylusEvent(activeEngine, event, action, idx, toolType)
            }
            val nowMs = event.eventTime
            val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
            val flags = dispatchFingerEvent(activeEngine, event, action, idx, nowMs, nowUs)
            applyGestureFlags(flags)
            if (action == MotionEvent.ACTION_UP) performClick()
            return true
        }

        internal fun dispatchSplitPointerDown(
            pointerId: Int,
            x: Float,
            y: Float,
            nowMs: Long,
            nowUs: Long,
        ) {
            val activeEngine = engine ?: return
            applyGestureFlags(activeEngine.onPointerDown(pointerId, x, y, nowMs, nowUs))
        }

        internal fun dispatchSplitPointerMove(
            pointerId: Int,
            x: Float,
            y: Float,
            nowMs: Long,
            nowUs: Long,
        ) {
            val activeEngine = engine ?: return
            applyGestureFlags(activeEngine.onPointerMove(pointerId, x, y, nowMs, nowUs))
        }

        internal fun dispatchSplitPointerUp(
            pointerId: Int,
            x: Float,
            y: Float,
            nowMs: Long,
            nowUs: Long,
        ) {
            val activeEngine = engine ?: return
            applyGestureFlags(activeEngine.onPointerUp(pointerId, x, y, nowMs, nowUs))
        }

        internal fun dispatchSplitCancel(nowUs: Long) {
            engine?.onCancel(nowUs)
        }

        internal fun dispatchSplitStylus(event: MotionEvent): Boolean {
            val activeEngine = engine ?: return false
            val idx = event.actionIndex
            val toolType = if (idx in 0 until event.pointerCount) event.getToolType(idx) else MotionEvent.TOOL_TYPE_UNKNOWN
            return handleStylusEvent(activeEngine, event, event.actionMasked, idx, toolType)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun dispatchFingerEvent(
            activeEngine: ScreenMouseTouchEngine,
            event: MotionEvent,
            action: Int,
            idx: Int,
            nowMs: Long,
            nowUs: Long,
        ): Int =
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                    activeEngine.onPointerDown(event.getPointerId(idx), event.getX(idx), event.getY(idx), nowMs, nowUs)
                MotionEvent.ACTION_MOVE -> dispatchMoveWithHistory(activeEngine, event, nowMs, nowUs)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                    activeEngine.onPointerUp(event.getPointerId(idx), event.getX(idx), event.getY(idx), nowMs, nowUs)
                MotionEvent.ACTION_CANCEL -> {
                    activeEngine.onCancel(nowUs)
                    0
                }
                else -> 0
            }

        private fun dispatchMoveWithHistory(
            activeEngine: ScreenMouseTouchEngine,
            event: MotionEvent,
            nowMs: Long,
            nowUs: Long,
        ): Int {
            var flags = 0
            val historySize = event.historySize
            val count = event.pointerCount
            var h = 0
            while (h < historySize) {
                val hMs = event.getHistoricalEventTime(h)
                var p = 0
                while (p < count) {
                    flags =
                        flags or
                        activeEngine.onPointerMove(
                            event.getPointerId(p),
                            event.getHistoricalX(p, h),
                            event.getHistoricalY(p, h),
                            hMs,
                            nowUs,
                        )
                    p += 1
                }
                h += 1
            }
            var p = 0
            while (p < count) {
                flags = flags or activeEngine.onPointerMove(event.getPointerId(p), event.getX(p), event.getY(p), nowMs, nowUs)
                p += 1
            }
            return flags
        }

        private fun handleStylusEvent(
            activeEngine: ScreenMouseTouchEngine,
            event: MotionEvent,
            action: Int,
            idx: Int,
            toolType: Int,
        ): Boolean {
            val evType = stylusEventTypeFor(action)
            if (evType == 0) return false
            val isEraser = toolType == MotionEvent.TOOL_TYPE_ERASER
            val tipDown = evType == ROUTER_PEN_DOWN || evType == ROUTER_PEN_MOVE
            val barrel1 = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
            val barrel2 = (event.buttonState and MotionEvent.BUTTON_STYLUS_SECONDARY) != 0
            var toolAndBtns = if (isEraser) ROUTER_PEN_TOOL_ERASER else ROUTER_PEN_TOOL_PEN
            if (tipDown) toolAndBtns = toolAndBtns or ROUTER_PEN_BTN_TIP
            if (barrel1) toolAndBtns = toolAndBtns or ROUTER_PEN_BTN_BARREL1
            if (barrel2) toolAndBtns = toolAndBtns or ROUTER_PEN_BTN_BARREL2
            if (isEraser) toolAndBtns = toolAndBtns or ROUTER_PEN_BTN_INVERTED
            val tilt = event.getAxisValue(MotionEvent.AXIS_TILT, idx)
            val orient = event.getAxisValue(MotionEvent.AXIS_ORIENTATION, idx)
            val tiltDeg = Math.toDegrees(tilt.toDouble())
            val tiltX = (sin(orient.toDouble()) * tiltDeg).roundToInt().coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
            val tiltY = (cos(orient.toDouble()) * tiltDeg).roundToInt().coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
            return activeEngine.onPenEvent(
                eventType = evType,
                toolAndBtns = toolAndBtns,
                x = event.getX(idx),
                y = event.getY(idx),
                pressure = event.getPressure(idx),
                tiltXDeg = tiltX,
                tiltYDeg = tiltY,
                rotationDeg = 0,
                eventTimeUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US,
            )
        }

        private fun stylusEventTypeFor(action: Int): Int =
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> ROUTER_PEN_DOWN
                MotionEvent.ACTION_MOVE -> ROUTER_PEN_MOVE
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> ROUTER_PEN_UP
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> ROUTER_PEN_HOVER
                MotionEvent.ACTION_HOVER_EXIT -> ROUTER_PEN_LEAVE
                MotionEvent.ACTION_CANCEL -> ROUTER_PEN_CANCEL
                else -> 0
            }

        private fun applyGestureFlags(flags: Int) {
            if (flags == 0) return
            if ((flags and MOUSE_GESTURE_TOGGLE_KEYBOARD) != 0) callback?.onToggleKeyboardGesture()
            if ((flags and MOUSE_GESTURE_SUMMON_OVERLAY) != 0) callback?.onSummonOverlayGesture()
            if ((flags and MOUSE_GESTURE_ZOOM_CHANGED) != 0) callback?.onViewportTransformChanged()
            if ((flags and MOUSE_GESTURE_PULSE_LMB_UP) != 0) {
                removeCallbacks(releaseLmbRunnable)
                postDelayed(releaseLmbRunnable, TAP_PULSE_RELEASE_MS)
            }
            if ((flags and MOUSE_GESTURE_PULSE_RMB_UP) != 0) {
                removeCallbacks(releaseRmbRunnable)
                postDelayed(releaseRmbRunnable, TAP_PULSE_RELEASE_MS)
            }
        }

        private fun releasePulsedLmb() {
            engine?.releasePulsedButton(ROUTER_MOUSE_BTN_LEFT, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        }

        private fun releasePulsedRmb() {
            engine?.releasePulsedButton(ROUTER_MOUSE_BTN_RIGHT, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        }

        private companion object {
            const val TAP_PULSE_RELEASE_MS = 35L
            const val NS_PER_US = 1_000L
            const val MAX_TILT_DEG = 90
        }
    }
