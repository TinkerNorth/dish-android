// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

const val MOUSE_ENGINE_MODE_TRACKPAD = 0
const val MOUSE_ENGINE_MODE_DIRECT = 1
const val MOUSE_ENGINE_MODE_NATIVE_TOUCH = 2

const val MOUSE_GESTURE_NONE = 0
const val MOUSE_GESTURE_TOGGLE_KEYBOARD = 1 shl 0
const val MOUSE_GESTURE_SUMMON_OVERLAY = 1 shl 1
const val MOUSE_GESTURE_ZOOM_CHANGED = 1 shl 2
const val MOUSE_GESTURE_PULSE_LMB_UP = 1 shl 3
const val MOUSE_GESTURE_PULSE_RMB_UP = 1 shl 4

/**
 * Primitive zero-allocation gesture & screen-as-mouse engine for Trackpad, Direct Touch, and
 * Native Multi-Touch modes over live video (D-106).
 *
 * Pre-resolved pixel thresholds (`tapSlopPx`, `scrollUnitPx`, `pinchSlopPx`, `swipeDownPx`,
 * `bezelGuardPx`, `accelReferencePxPerSec`) are configured once from XML dimension resources
 * (zero `displayMetrics.density` math).
 */
class ScreenMouseTouchEngine(
    private val mapper: ViewportCoordinateMapper,
    private val router: PlayInputRouter,
) {
    private val ptrIds = IntArray(MAX_POINTERS) { INVALID_ID }
    private val ptrDownX = FloatArray(MAX_POINTERS)
    private val ptrDownY = FloatArray(MAX_POINTERS)
    private val ptrLastX = FloatArray(MAX_POINTERS)
    private val ptrLastY = FloatArray(MAX_POINTERS)
    private val normScratch = IntArray(2)
    private val packedTouchScratch = IntArray(MAX_POINTERS * 4)

    var engineMode: Int = MOUSE_ENGINE_MODE_TRACKPAD
        private set
    var dockButtonsMask: Int = 0
        private set
    var dragLocked: Boolean = false
        private set

    private var tapSlopPx: Float = DEFAULT_TAP_SLOP_PX
    private var scrollUnitPx: Float = DEFAULT_SCROLL_UNIT_PX
    private var pinchSlopPx: Float = DEFAULT_PINCH_SLOP_PX
    private var swipeDownPx: Float = DEFAULT_SWIPE_DOWN_PX
    private var bezelGuardPx: Float = DEFAULT_BEZEL_GUARD_PX
    private var pxPerDp: Float = DEFAULT_PX_PER_DP

    private var activeCount: Int = 0
    private var gestureState: Int = STATE_IDLE
    private var gestureDownMs: Long = 0L
    private var lastSampleMs: Long = 0L
    private var primaryMoved: Boolean = false
    private var doubleTapDragActive: Boolean = false
    private var lastSingleTapUpMs: Long = 0L
    private var lastSingleTapX: Float = 0f
    private var lastSingleTapY: Float = 0f

    private var secondFingerDownMs: Long = 0L
    private var secondFingerDownX: Float = 0f
    private var secondFingerDownY: Float = 0f
    private var secondFingerId: Int = INVALID_ID
    private var twoFingerStartSpan: Float = 0f
    private var twoFingerLastSpan: Float = 0f
    private var twoFingerLastMidX: Float = 0f
    private var twoFingerLastMidY: Float = 0f
    private var threeFingerDownY: Float = 0f
    private var threeFingerTriggered: Boolean = false

    private var remDx: Float = 0f
    private var remDy: Float = 0f
    private var remScrollV: Float = 0f
    private var remScrollH: Float = 0f
    private var directDragActive: Boolean = false
    private var directDownValid: Boolean = false
    private var touchButtonsMask: Int = 0

    fun configureThresholds(
        tapSlopPx: Float,
        scrollUnitPx: Float,
        pinchSlopPx: Float,
        swipeDownPx: Float,
        bezelGuardPx: Float,
        pxPerDp: Float,
    ) {
        this.tapSlopPx = tapSlopPx.coerceAtLeast(4f)
        this.scrollUnitPx = scrollUnitPx.coerceAtLeast(4f)
        this.pinchSlopPx = pinchSlopPx.coerceAtLeast(8f)
        this.swipeDownPx = swipeDownPx.coerceAtLeast(24f)
        this.bezelGuardPx = bezelGuardPx.coerceAtLeast(0f)
        this.pxPerDp = pxPerDp.coerceAtLeast(0.5f)
    }

    fun setMode(mode: Int) {
        if (engineMode == mode) return
        engineMode = mode
        if (mode == MOUSE_ENGINE_MODE_NATIVE_TOUCH) {
            mapper.resetZoom()
        }
        resetPointers(eventTimeUs = 0L)
    }

    fun setDockButtons(
        mask: Int,
        eventTimeUs: Long,
    ) {
        if (dockButtonsMask == mask) return
        dockButtonsMask = mask
        emitRelButtons(eventTimeUs)
    }

    fun setDragLocked(
        locked: Boolean,
        eventTimeUs: Long,
    ) {
        if (dragLocked == locked) return
        dragLocked = locked
        emitRelButtons(eventTimeUs)
    }

    fun releasePulsedButton(
        buttonBit: Int,
        eventTimeUs: Long,
    ) {
        val next = touchButtonsMask and buttonBit.inv()
        if (next == touchButtonsMask) return
        touchButtonsMask = next
        if (engineMode == MOUSE_ENGINE_MODE_DIRECT) {
            val sent =
                router.sendPointerAbs(
                    normX = normScratch[0],
                    normY = normScratch[1],
                    buttons = combinedButtons(),
                    flags = POINTER_ABS_FLAG_HAS_BUTTONS,
                    wheelV = 0,
                    wheelH = 0,
                    eventTimeUs = eventTimeUs,
                )
            if (sent) Unit
        } else {
            emitRelButtons(eventTimeUs)
        }
    }

    fun onPointerDown(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        eventTimeUs: Long,
    ): Int {
        if (activeCount >= MAX_POINTERS || indexOf(pointerId) >= 0) return MOUSE_GESTURE_NONE
        val slot = activeCount
        ptrIds[slot] = pointerId
        ptrDownX[slot] = x
        ptrDownY[slot] = y
        ptrLastX[slot] = x
        ptrLastY[slot] = y
        activeCount += 1
        lastSampleMs = eventTimeMs
        if (engineMode == MOUSE_ENGINE_MODE_NATIVE_TOUCH) {
            emitNativeTouchBatch(changedId = pointerId, changedType = TOUCH_EVENT_DOWN)
            return MOUSE_GESTURE_NONE
        }
        return when (activeCount) {
            1 -> handleFirstFingerDown(x, y, eventTimeMs, eventTimeUs)
            2 -> handleSecondFingerDown(pointerId, x, y, eventTimeMs)
            3 -> handleThirdFingerDown(eventTimeMs)
            else -> MOUSE_GESTURE_NONE
        }
    }

    fun onPointerMove(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        eventTimeUs: Long,
    ): Int {
        val idx = indexOf(pointerId)
        if (idx < 0) return MOUSE_GESTURE_NONE
        val dx = x - ptrLastX[idx]
        val dy = y - ptrLastY[idx]
        ptrLastX[idx] = x
        ptrLastY[idx] = y
        if (engineMode == MOUSE_ENGINE_MODE_NATIVE_TOUCH) {
            emitNativeTouchBatch(changedId = pointerId, changedType = TOUCH_EVENT_MOVE)
            return MOUSE_GESTURE_NONE
        }
        val dtMs = (eventTimeMs - lastSampleMs).coerceIn(1L, MAX_DT_MS)
        lastSampleMs = eventTimeMs
        return when {
            activeCount == 1 -> handleSingleFingerMove(dx, dy, x, y, dtMs, eventTimeUs)
            activeCount == 2 -> handleTwoFingerMove(idx, dx, dy, dtMs, eventTimeUs)
            activeCount >= 3 -> handleThreeFingerMove()
            else -> MOUSE_GESTURE_NONE
        }
    }

    fun onPointerUp(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        eventTimeUs: Long,
    ): Int {
        val idx = indexOf(pointerId)
        if (idx < 0) return MOUSE_GESTURE_NONE
        ptrLastX[idx] = x
        ptrLastY[idx] = y
        if (engineMode == MOUSE_ENGINE_MODE_NATIVE_TOUCH) {
            emitNativeTouchBatch(changedId = pointerId, changedType = TOUCH_EVENT_UP)
            removePointerAt(idx)
            return MOUSE_GESTURE_NONE
        }
        val flags =
            when {
                activeCount >= 3 -> handleThreeFingerUp(eventTimeMs)
                activeCount == 2 -> handleTwoFingerUp(pointerId, x, y, eventTimeMs, eventTimeUs)
                else -> handleLastFingerUp(x, y, eventTimeMs, eventTimeUs)
            }
        removePointerAt(idx)
        if (activeCount == 0) {
            gestureState = STATE_IDLE
            primaryMoved = false
            directDragActive = false
            directDownValid = false
            threeFingerTriggered = false
            secondFingerId = INVALID_ID
        }
        return flags
    }

    fun onCancel(eventTimeUs: Long) {
        if (engineMode == MOUSE_ENGINE_MODE_NATIVE_TOUCH && activeCount > 0) {
            emitNativeTouchBatch(changedId = ptrIds[0], changedType = TOUCH_EVENT_CANCEL)
        }
        resetPointers(eventTimeUs)
    }

    fun onPenEvent(
        eventType: Int,
        toolAndBtns: Int,
        x: Float,
        y: Float,
        pressure: Float,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean {
        if (!mapper.inverseTouchToNorm(x, y, bezelGuardPx, clampDuringDrag = true, outNorm2 = normScratch)) {
            return false
        }
        val p16 = (pressure.coerceIn(0f, 1f) * MAX_NORM_F).roundToInt().coerceIn(0, MAX_NORM)
        val packedTypeAndTool = (eventType and 0xFF) or ((toolAndBtns and 0xFF) shl 8)
        return router.sendPen(
            eventTypeAndTool = packedTypeAndTool,
            normX = normScratch[0],
            normY = normScratch[1],
            pressure = p16,
            tiltXDeg = tiltXDeg,
            tiltYDeg = tiltYDeg,
            rotationDeg = rotationDeg,
            eventTimeUs = eventTimeUs,
        )
    }

    private fun handleFirstFingerDown(
        x: Float,
        y: Float,
        nowMs: Long,
        eventTimeUs: Long,
    ): Int {
        gestureDownMs = nowMs
        primaryMoved = false
        directDragActive = false
        threeFingerTriggered = false
        secondFingerId = INVALID_ID
        if (engineMode == MOUSE_ENGINE_MODE_TRACKPAD) {
            val withinDoubleTapWindow = (nowMs - lastSingleTapUpMs) <= DOUBLE_TAP_WINDOW_MS
            val nearPrevTap = hypot((x - lastSingleTapX).toDouble(), (y - lastSingleTapY).toDouble()) <= tapSlopPx * 2f
            if (withinDoubleTapWindow && nearPrevTap) {
                doubleTapDragActive = true
                touchButtonsMask = touchButtonsMask or ROUTER_MOUSE_BTN_LEFT
                emitRelButtons(eventTimeUs)
            }
            gestureState = STATE_ONE_FINGER
            return MOUSE_GESTURE_NONE
        }
        // Direct Touch mode: validate against video bounds with bezel guard on DOWN.
        directDownValid = mapper.inverseTouchToNorm(x, y, bezelGuardPx, clampDuringDrag = false, outNorm2 = normScratch)
        gestureState = STATE_ONE_FINGER
        return MOUSE_GESTURE_NONE
    }

    private fun handleSecondFingerDown(
        pointerId: Int,
        x: Float,
        y: Float,
        nowMs: Long,
    ): Int {
        secondFingerId = pointerId
        secondFingerDownMs = nowMs
        secondFingerDownX = x
        secondFingerDownY = y
        val span = hypot((ptrLastX[1] - ptrLastX[0]).toDouble(), (ptrLastY[1] - ptrLastY[0]).toDouble()).toFloat()
        twoFingerStartSpan = span
        twoFingerLastSpan = span
        twoFingerLastMidX = (ptrLastX[0] + ptrLastX[1]) * 0.5f
        twoFingerLastMidY = (ptrLastY[0] + ptrLastY[1]) * 0.5f
        if (gestureState == STATE_ONE_FINGER && primaryMoved) {
            // Slide + 2nd finger tap -> RMB without drifting cursor.
            gestureState = STATE_SLIDE_PLUS_TAP
        } else {
            gestureState = STATE_TWO_FINGER_DECIDING
            gestureDownMs = nowMs
        }
        return MOUSE_GESTURE_NONE
    }

    private fun handleThirdFingerDown(nowMs: Long): Int {
        gestureState = STATE_THREE_FINGER
        gestureDownMs = nowMs
        threeFingerDownY = (ptrLastY[0] + ptrLastY[1] + ptrLastY[2]) / 3f
        threeFingerTriggered = false
        return MOUSE_GESTURE_NONE
    }

    private fun handleSingleFingerMove(
        dx: Float,
        dy: Float,
        x: Float,
        y: Float,
        dtMs: Long,
        eventTimeUs: Long,
    ): Int {
        val distFromDown = hypot((x - ptrDownX[0]).toDouble(), (y - ptrDownY[0]).toDouble()).toFloat()
        if (distFromDown >= tapSlopPx) primaryMoved = true
        if (primaryMoved) {
            if (engineMode == MOUSE_ENGINE_MODE_TRACKPAD) {
                emitTrackpadRelMove(dx, dy, dtMs, eventTimeUs)
            } else if (directDownValid && mapper.inverseTouchToNorm(x, y, bezelGuardPx, true, normScratch)) {
                if (!directDragActive) {
                    directDragActive = true
                    touchButtonsMask = touchButtonsMask or ROUTER_MOUSE_BTN_LEFT
                }
                val sent =
                    router.sendPointerAbs(
                        normX = normScratch[0],
                        normY = normScratch[1],
                        buttons = combinedButtons(),
                        flags = POINTER_ABS_FLAG_HAS_MOVE or POINTER_ABS_FLAG_HAS_BUTTONS,
                        wheelV = 0,
                        wheelH = 0,
                        eventTimeUs = eventTimeUs,
                    )
                if (sent) Unit
            }
        }
        return MOUSE_GESTURE_NONE
    }

    private fun handleTwoFingerMove(
        movedIdx: Int,
        dx: Float,
        dy: Float,
        dtMs: Long,
        eventTimeUs: Long,
    ): Int {
        if (gestureState == STATE_SLIDE_PLUS_TAP) {
            if (movedIdx == 0 && engineMode == MOUSE_ENGINE_MODE_TRACKPAD) {
                emitTrackpadRelMove(dx, dy, dtMs, eventTimeUs)
            }
            return MOUSE_GESTURE_NONE
        }
        val span = hypot((ptrLastX[1] - ptrLastX[0]).toDouble(), (ptrLastY[1] - ptrLastY[0]).toDouble()).toFloat()
        val midX = (ptrLastX[0] + ptrLastX[1]) * 0.5f
        val midY = (ptrLastY[0] + ptrLastY[1]) * 0.5f
        val midDx = midX - twoFingerLastMidX
        val midDy = midY - twoFingerLastMidY
        if (gestureState == STATE_TWO_FINGER_DECIDING) {
            val spanDelta = abs(span - twoFingerStartSpan)
            val downMidX = (ptrDownX[0] + ptrDownX[1]) * 0.5f
            val downMidY = (ptrDownY[0] + ptrDownY[1]) * 0.5f
            val midDist = hypot((midX - downMidX).toDouble(), (midY - downMidY).toDouble()).toFloat()
            if (spanDelta >= pinchSlopPx) {
                gestureState = STATE_PINCH_ZOOM
            } else if (midDist >= tapSlopPx) {
                gestureState = if (engineMode == MOUSE_ENGINE_MODE_DIRECT && mapper.isZoomed) STATE_PAN else STATE_SCROLL
            }
        }
        val result =
            when (gestureState) {
                STATE_PINCH_ZOOM -> {
                    val factor = if (twoFingerLastSpan > 1f) span / twoFingerLastSpan else 1f
                    mapper.applyZoomPan(factor, midX, midY, midDx, midDy)
                    MOUSE_GESTURE_ZOOM_CHANGED
                }
                STATE_PAN -> {
                    mapper.panBy(midDx, midDy)
                    MOUSE_GESTURE_ZOOM_CHANGED
                }
                STATE_SCROLL -> {
                    emitTwoFingerScroll(midDx, midDy, eventTimeUs)
                    MOUSE_GESTURE_NONE
                }
                else -> MOUSE_GESTURE_NONE
            }
        twoFingerLastSpan = span
        twoFingerLastMidX = midX
        twoFingerLastMidY = midY
        return result
    }

    private fun handleThreeFingerMove(): Int {
        if (threeFingerTriggered || activeCount < 3) return MOUSE_GESTURE_NONE
        val avgY = (ptrLastY[0] + ptrLastY[1] + ptrLastY[2]) / 3f
        if (avgY - threeFingerDownY >= swipeDownPx) {
            threeFingerTriggered = true
            return MOUSE_GESTURE_SUMMON_OVERLAY
        }
        return MOUSE_GESTURE_NONE
    }

    private fun handleThreeFingerUp(nowMs: Long): Int {
        if (threeFingerTriggered) return MOUSE_GESTURE_NONE
        if ((nowMs - gestureDownMs) <= TAP_MAX_MS) {
            threeFingerTriggered = true
            return MOUSE_GESTURE_TOGGLE_KEYBOARD
        }
        return MOUSE_GESTURE_NONE
    }

    private fun handleTwoFingerUp(
        pointerId: Int,
        x: Float,
        y: Float,
        nowMs: Long,
        eventTimeUs: Long,
    ): Int {
        if (gestureState == STATE_SLIDE_PLUS_TAP && pointerId == secondFingerId) {
            val dur = nowMs - secondFingerDownMs
            val moved = hypot((x - secondFingerDownX).toDouble(), (y - secondFingerDownY).toDouble()).toFloat()
            gestureState = STATE_ONE_FINGER
            if (dur <= TAP_MAX_MS && moved <= tapSlopPx) {
                return pulseRightClick(eventTimeUs)
            }
            return MOUSE_GESTURE_NONE
        }
        if (gestureState == STATE_TWO_FINGER_DECIDING && (nowMs - gestureDownMs) <= TAP_MAX_MS) {
            gestureState = STATE_CONSUMED
            return pulseRightClick(eventTimeUs)
        }
        gestureState = STATE_CONSUMED
        return MOUSE_GESTURE_NONE
    }

    private fun handleLastFingerUp(
        x: Float,
        y: Float,
        nowMs: Long,
        eventTimeUs: Long,
    ): Int {
        if (doubleTapDragActive) {
            doubleTapDragActive = false
            touchButtonsMask = touchButtonsMask and ROUTER_MOUSE_BTN_LEFT.inv()
            emitRelButtons(eventTimeUs)
            return MOUSE_GESTURE_NONE
        }
        if (directDragActive) {
            directDragActive = false
            touchButtonsMask = touchButtonsMask and ROUTER_MOUSE_BTN_LEFT.inv()
            val sent =
                router.sendPointerAbs(
                    normX = normScratch[0],
                    normY = normScratch[1],
                    buttons = combinedButtons(),
                    flags = POINTER_ABS_FLAG_HAS_BUTTONS,
                    wheelV = 0,
                    wheelH = 0,
                    eventTimeUs = eventTimeUs,
                )
            if (sent) Unit
            return MOUSE_GESTURE_NONE
        }
        if (gestureState == STATE_ONE_FINGER && !primaryMoved && (nowMs - gestureDownMs) <= TAP_MAX_MS) {
            lastSingleTapUpMs = nowMs
            lastSingleTapX = x
            lastSingleTapY = y
            return pulseLeftClick(x, y, eventTimeUs)
        }
        return MOUSE_GESTURE_NONE
    }

    private fun pulseLeftClick(
        x: Float,
        y: Float,
        eventTimeUs: Long,
    ): Int {
        touchButtonsMask = touchButtonsMask or ROUTER_MOUSE_BTN_LEFT
        if (engineMode == MOUSE_ENGINE_MODE_DIRECT) {
            if (!directDownValid || !mapper.inverseTouchToNorm(x, y, bezelGuardPx, clampDuringDrag = false, outNorm2 = normScratch)) {
                touchButtonsMask = touchButtonsMask and ROUTER_MOUSE_BTN_LEFT.inv()
                return MOUSE_GESTURE_NONE
            }
            val sent =
                router.sendPointerAbs(
                    normX = normScratch[0],
                    normY = normScratch[1],
                    buttons = combinedButtons(),
                    flags = POINTER_ABS_FLAG_HAS_MOVE or POINTER_ABS_FLAG_HAS_BUTTONS,
                    wheelV = 0,
                    wheelH = 0,
                    eventTimeUs = eventTimeUs,
                )
            if (sent) Unit
            return MOUSE_GESTURE_PULSE_LMB_UP
        }
        emitRelButtons(eventTimeUs)
        return MOUSE_GESTURE_PULSE_LMB_UP
    }

    private fun pulseRightClick(eventTimeUs: Long): Int {
        touchButtonsMask = touchButtonsMask or ROUTER_MOUSE_BTN_RIGHT
        if (engineMode == MOUSE_ENGINE_MODE_DIRECT && directDownValid) {
            emitAbsClick(eventTimeUs)
        } else {
            emitRelButtons(eventTimeUs)
        }
        return MOUSE_GESTURE_PULSE_RMB_UP
    }

    private fun emitAbsClick(eventTimeUs: Long) {
        val flags = POINTER_ABS_FLAG_HAS_MOVE or POINTER_ABS_FLAG_HAS_BUTTONS
        val sent = router.sendPointerAbs(normScratch[0], normScratch[1], combinedButtons(), flags, 0, 0, eventTimeUs)
        if (sent) Unit
    }

    private fun emitTrackpadRelMove(
        dxPx: Float,
        dyPx: Float,
        dtMs: Long,
        eventTimeUs: Long,
    ) {
        val distDp = hypot(dxPx.toDouble(), dyPx.toDouble()).toFloat() / pxPerDp
        val gain = smoothstepGain((distDp * MS_PER_SEC_F) / dtMs.toFloat())
        val scaledX = (dxPx / pxPerDp) * gain + remDx
        val scaledY = (dyPx / pxPerDp) * gain + remDy
        val sendX = scaledX.toInt()
        val sendY = scaledY.toInt()
        remDx = scaledX - sendX
        remDy = scaledY - sendY
        if (sendX == 0 && sendY == 0) return
        val sent = router.sendPointerRel(sendX, sendY, combinedButtons(), 0, 0, rawGame = false, eventTimeUs = eventTimeUs)
        if (sent) Unit
    }

    private fun emitTwoFingerScroll(
        dxPx: Float,
        dyPx: Float,
        eventTimeUs: Long,
    ) {
        remScrollV += (dyPx / scrollUnitPx) * WHEEL_NOTCH_120_F
        remScrollH += (dxPx / scrollUnitPx) * WHEEL_NOTCH_120_F
        val sv = remScrollV.toInt()
        val sh = remScrollH.toInt()
        if (sv == 0 && sh == 0) return
        remScrollV -= sv
        remScrollH -= sh
        val sent = router.sendPointerRel(0, 0, combinedButtons(), sv, sh, rawGame = false, eventTimeUs = eventTimeUs)
        if (sent) Unit
    }

    private fun emitRelButtons(eventTimeUs: Long) {
        val sent = router.sendPointerRel(0, 0, combinedButtons(), 0, 0, rawGame = false, eventTimeUs = eventTimeUs)
        if (sent) Unit
    }

    private fun emitNativeTouchBatch(
        changedId: Int,
        changedType: Int,
    ) {
        var count = 0
        var i = 0
        while (i < activeCount && count < MAX_POINTERS) {
            val id = ptrIds[i]
            val ok = mapper.inverseTouchToNorm(ptrLastX[i], ptrLastY[i], bezelGuardPx, clampDuringDrag = true, outNorm2 = normScratch)
            if (ok) {
                val evType = if (id == changedId) changedType else TOUCH_EVENT_MOVE
                packNativeTouchContact(packedTouchScratch, count, id, evType, normScratch[0], normScratch[1])
                count += 1
            }
            i += 1
        }
        if (count > 0) {
            val sent = router.sendNativeTouch(flags = 0, count = count, packedContacts = packedTouchScratch)
            if (sent) Unit
        }
    }

    private fun resetPointers(eventTimeUs: Long) {
        activeCount = 0
        gestureState = STATE_IDLE
        primaryMoved = false
        doubleTapDragActive = false
        directDragActive = false
        directDownValid = false
        threeFingerTriggered = false
        secondFingerId = INVALID_ID
        remDx = 0f
        remDy = 0f
        remScrollV = 0f
        remScrollH = 0f
        if (touchButtonsMask != 0) {
            touchButtonsMask = 0
            if (eventTimeUs > 0L) emitRelButtons(eventTimeUs)
        }
    }

    private fun combinedButtons(): Int = touchButtonsMask or dockButtonsMask or if (dragLocked) ROUTER_MOUSE_BTN_LEFT else 0

    private fun indexOf(pointerId: Int): Int = indexOfPointer(ptrIds, activeCount, pointerId)

    private fun removePointerAt(index: Int) {
        activeCount = shiftPointersLeft(ptrIds, ptrDownX, ptrDownY, ptrLastX, ptrLastY, activeCount, index)
    }
}

private fun packNativeTouchContact(
    out: IntArray,
    slot: Int,
    pointerId: Int,
    eventType: Int,
    normX: Int,
    normY: Int,
) {
    val base = slot * 4
    out[base] = pointerId
    out[base + 1] = (eventType and 0xFF) or (TOUCH_ROT_UNKNOWN shl 8)
    out[base + 2] = (normX and 0xFFFF) or ((normY and 0xFFFF) shl 16)
    out[base + 3] = MAX_NORM or (DEFAULT_CONTACT_RADIUS shl 16)
}

private fun indexOfPointer(
    ptrIds: IntArray,
    activeCount: Int,
    pointerId: Int,
): Int {
    var i = 0
    while (i < activeCount) {
        if (ptrIds[i] == pointerId) return i
        i += 1
    }
    return -1
}

private fun shiftPointersLeft(
    ptrIds: IntArray,
    ptrDownX: FloatArray,
    ptrDownY: FloatArray,
    ptrLastX: FloatArray,
    ptrLastY: FloatArray,
    activeCount: Int,
    index: Int,
): Int {
    val last = activeCount - 1
    var i = index
    while (i < last) {
        ptrIds[i] = ptrIds[i + 1]
        ptrDownX[i] = ptrDownX[i + 1]
        ptrDownY[i] = ptrDownY[i + 1]
        ptrLastX[i] = ptrLastX[i + 1]
        ptrLastY[i] = ptrLastY[i + 1]
        i += 1
    }
    ptrIds[last] = INVALID_ID
    return last
}

private fun smoothstepGain(speedDpPerSec: Float): Float {
    if (speedDpPerSec <= ACCEL_LOW_DP_PER_SEC) return ACCEL_MIN_GAIN
    if (speedDpPerSec >= ACCEL_HIGH_DP_PER_SEC) return ACCEL_MAX_GAIN
    val t = (speedDpPerSec - ACCEL_LOW_DP_PER_SEC) / (ACCEL_HIGH_DP_PER_SEC - ACCEL_LOW_DP_PER_SEC)
    val s = t * t * (3f - 2f * t)
    return ACCEL_MIN_GAIN + s * (ACCEL_MAX_GAIN - ACCEL_MIN_GAIN)
}

private const val MAX_POINTERS = 10
private const val INVALID_ID = -1
private const val MAX_NORM = 65_535
private const val MAX_NORM_F = 65_535f
private const val DEFAULT_TAP_SLOP_PX = 24f
private const val DEFAULT_SCROLL_UNIT_PX = 36f
private const val DEFAULT_PINCH_SLOP_PX = 36f
private const val DEFAULT_SWIPE_DOWN_PX = 120f
private const val DEFAULT_BEZEL_GUARD_PX = 48f
private const val DEFAULT_PX_PER_DP = 3f
private const val TAP_MAX_MS = 220L
private const val DOUBLE_TAP_WINDOW_MS = 260L
private const val MAX_DT_MS = 50L
private const val MS_PER_SEC_F = 1_000f
private const val ACCEL_LOW_DP_PER_SEC = 120f
private const val ACCEL_HIGH_DP_PER_SEC = 900f
private const val ACCEL_MIN_GAIN = 1.0f
private const val ACCEL_MAX_GAIN = 2.6f
private const val WHEEL_NOTCH_120_F = 120f
private const val TOUCH_EVENT_DOWN = ROUTER_TOUCH_DOWN
private const val TOUCH_EVENT_MOVE = ROUTER_TOUCH_MOVE
private const val TOUCH_EVENT_UP = ROUTER_TOUCH_UP
private const val TOUCH_EVENT_CANCEL = ROUTER_TOUCH_CANCEL
private const val TOUCH_ROT_UNKNOWN = 0xFF
private const val DEFAULT_CONTACT_RADIUS = 16

private const val STATE_IDLE = 0
private const val STATE_ONE_FINGER = 1
private const val STATE_SLIDE_PLUS_TAP = 2
private const val STATE_TWO_FINGER_DECIDING = 3
private const val STATE_PINCH_ZOOM = 4
private const val STATE_SCROLL = 5
private const val STATE_PAN = 6
private const val STATE_THREE_FINGER = 7
private const val STATE_CONSUMED = 8
