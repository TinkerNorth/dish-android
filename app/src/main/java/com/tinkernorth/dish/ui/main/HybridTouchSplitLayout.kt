// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout
import com.tinkernorth.dish.hotpath.overlay.HYBRID_OWNER_CANVAS
import com.tinkernorth.dish.hotpath.overlay.HYBRID_OWNER_GAMEPAD
import com.tinkernorth.dish.hotpath.overlay.HybridTouchRouter
import com.tinkernorth.dish.ui.common.GamepadTouchView

/**
 * Zero-allocation multi-touch split container for `PlayControlMode.HYBRID` (D-106).
 *
 * Assigns ownership per `pointerId` via [HybridTouchRouter] so simultaneous left-side thumbstick /
 * bumper input on [GamepadTouchView] and right-side mouse aim / tap / scroll on
 * [PlayMouseTouchCanvasView] work concurrently in either finger landing order without allocating
 * synthetic [MotionEvent] copies.
 */
class HybridTouchSplitLayout
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : FrameLayout(context, attrs, defStyleAttr) {
        private val router = HybridTouchRouter()
        private var gamepadView: GamepadTouchView? = null
        private var canvasView: PlayMouseTouchCanvasView? = null

        var hybridSplitEnabled: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                router.reset()
            }

        fun bindHybridChildren(
            gamepad: GamepadTouchView,
            canvas: PlayMouseTouchCanvasView,
        ) {
            gamepadView = gamepad
            canvasView = canvas
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val pad = gamepadView
            val canvas = canvasView
            val splitActive = hybridSplitEnabled && pad != null && canvas != null
            if (!splitActive || pad.arranging) {
                return super.dispatchTouchEvent(ev)
            }
            val idx = ev.actionIndex
            val toolType = if (idx in 0 until ev.pointerCount) ev.getToolType(idx) else MotionEvent.TOOL_TYPE_FINGER
            if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
                return canvas.dispatchSplitStylus(ev)
            }
            val nowMs = ev.eventTime
            val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
            return when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> handleDown(ev, pad, canvas, idx, nowMs, nowUs)
                MotionEvent.ACTION_MOVE -> handleMove(ev, pad, canvas, nowMs, nowUs)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> handleUp(ev, pad, canvas, idx, nowMs, nowUs)
                MotionEvent.ACTION_CANCEL -> handleCancel(ev, pad, canvas, nowUs)
                else -> super.dispatchTouchEvent(ev)
            }
        }

        private fun handleDown(
            ev: MotionEvent,
            pad: GamepadTouchView,
            canvas: PlayMouseTouchCanvasView,
            idx: Int,
            nowMs: Long,
            nowUs: Long,
        ): Boolean {
            val pid = ev.getPointerId(idx)
            val px = ev.getX(idx)
            val py = ev.getY(idx)
            val padX = px - pad.left
            val padY = py - pad.top
            val hitPad = pad.hitsHybridLeftControl(padX, padY)
            val owner = router.onPointerDown(pid, hitGamepad = hitPad)
            if (owner == HYBRID_OWNER_GAMEPAD) {
                pad.onHybridSplitTouchEvent(ev)
            } else {
                canvas.dispatchSplitPointerDown(pid, px - canvas.left, py - canvas.top, nowMs, nowUs)
            }
            return true
        }

        private fun handleMove(
            ev: MotionEvent,
            pad: GamepadTouchView,
            canvas: PlayMouseTouchCanvasView,
            nowMs: Long,
            nowUs: Long,
        ): Boolean {
            if (router.hasGamepadPointers()) {
                pad.onHybridSplitTouchEvent(ev)
            }
            if (router.hasCanvasPointers()) {
                dispatchCanvasMoveWithHistory(ev, canvas, nowMs, nowUs)
            }
            return router.hasGamepadPointers() || router.hasCanvasPointers()
        }

        private fun dispatchCanvasMoveWithHistory(
            ev: MotionEvent,
            canvas: PlayMouseTouchCanvasView,
            nowMs: Long,
            nowUs: Long,
        ) {
            val offsetX = canvas.left.toFloat()
            val offsetY = canvas.top.toFloat()
            val historySize = ev.historySize
            val count = ev.pointerCount
            var h = 0
            while (h < historySize) {
                val hMs = ev.getHistoricalEventTime(h)
                var p = 0
                while (p < count) {
                    val pid = ev.getPointerId(p)
                    if (router.ownerOf(pid) == HYBRID_OWNER_CANVAS) {
                        canvas.dispatchSplitPointerMove(
                            pid,
                            ev.getHistoricalX(p, h) - offsetX,
                            ev.getHistoricalY(p, h) - offsetY,
                            hMs,
                            nowUs,
                        )
                    }
                    p += 1
                }
                h += 1
            }
            var p = 0
            while (p < count) {
                val pid = ev.getPointerId(p)
                if (router.ownerOf(pid) == HYBRID_OWNER_CANVAS) {
                    canvas.dispatchSplitPointerMove(pid, ev.getX(p) - offsetX, ev.getY(p) - offsetY, nowMs, nowUs)
                }
                p += 1
            }
        }

        private fun handleUp(
            ev: MotionEvent,
            pad: GamepadTouchView,
            canvas: PlayMouseTouchCanvasView,
            idx: Int,
            nowMs: Long,
            nowUs: Long,
        ): Boolean {
            val pid = ev.getPointerId(idx)
            val owner = router.onPointerUp(pid)
            if (owner == HYBRID_OWNER_GAMEPAD) {
                pad.onHybridSplitTouchEvent(ev)
            } else if (owner == HYBRID_OWNER_CANVAS) {
                canvas.dispatchSplitPointerUp(pid, ev.getX(idx) - canvas.left, ev.getY(idx) - canvas.top, nowMs, nowUs)
            }
            return true
        }

        private fun handleCancel(
            ev: MotionEvent,
            pad: GamepadTouchView,
            canvas: PlayMouseTouchCanvasView,
            nowUs: Long,
        ): Boolean {
            if (router.hasGamepadPointers()) pad.onHybridSplitTouchEvent(ev)
            if (router.hasCanvasPointers()) canvas.dispatchSplitCancel(nowUs)
            router.reset()
            return true
        }

        private companion object {
            const val NS_PER_US = 1_000L
        }
    }
