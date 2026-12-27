// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.view.MotionEvent
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.hotpath.overlay.TouchpadState

internal class GamepadGestureRecognizer {
    var state: GamepadTouchView.GamepadState = GamepadTouchView.GamepadState()
        private set

    private val trackpad = GamepadTrackpadTracker()

    var trackpadMode: GamepadTouchView.TrackpadMode
        get() = trackpad.mode
        set(value) {
            trackpad.mode = value
        }

    // False for emulated types without analog triggers (Switch Pro): a rail
    // touch is then a plain full press, the way it always was.
    var analogTriggers: Boolean = true

    var trackpadTapSlopPx: Float
        get() = trackpad.tapSlopPx
        set(value) {
            trackpad.tapSlopPx = value
        }

    // Wire-shaped trackpad snapshot, mutated in place like [state]; the view forwards it
    // whenever [consumeTrackpadDirty] reports a change.
    val trackpadState: TouchpadState get() = trackpad.state

    data class TrackpadTap(
        val x: Short,
        val y: Short,
        val trackingId: Int,
        val eventTimeMs: Long,
    )

    var leftStickDx = 0f
        private set
    var leftStickDy = 0f
        private set
    var rightStickDx = 0f
        private set
    var rightStickDy = 0f
        private set
    var l3StickDx = 0f
        private set
    var l3StickDy = 0f
        private set
    var r3StickDx = 0f
        private set
    var r3StickDy = 0f
        private set

    private var leftStickPointerId = INVALID_POINTER
    private var rightStickPointerId = INVALID_POINTER
    private var l3StickPointerId = INVALID_POINTER
    private var r3StickPointerId = INVALID_POINTER
    private var ltPointerId = INVALID_POINTER
    private var rtPointerId = INVALID_POINTER
    private var dpadPointerId = INVALID_POINTER
    private var lbPointerId = INVALID_POINTER
    private var rbPointerId = INVALID_POINTER

    // ABXY is live-tracked (not additive): each pointer's current zone is recomputed every
    // MOVE so sliding from B into A drops B and picks up A. Stored in flat primitive arrays so
    // pointer-down/move/up never boxes Int keys or values.
    private val abxyPointerIds = IntArray(MAX_ABXY_POINTERS)
    private val abxyPointerMasks = IntArray(MAX_ABXY_POINTERS)
    private var abxyPointerCount = 0
    private val stickScratch = StickAxesScratch()
    private val abxyMask =
        GamepadTouchView.BTN_A or GamepadTouchView.BTN_B or
            GamepadTouchView.BTN_X or GamepadTouchView.BTN_Y

    fun consumeTrackpadDirty(): Boolean = trackpad.consumeDirty()

    fun takePendingTrackpadTap(): TrackpadTap? = trackpad.takePendingTap()

    fun onTouchEvent(
        event: MotionEvent,
        layout: GamepadLayout,
        onSampleApplied: (() -> Unit)? = null,
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                handlePointerDown(event, event.actionIndex, layout)
                onSampleApplied?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                // Drain historical samples (oldest to newest) so vsync-coalesced intermediate finger positions each become a wire report.
                // Event times ride only while a trackpad finger is down; they stamp the touch frames.
                val trackpadLive = trackpad.hasActiveTouch
                val historySize = event.historySize
                for (h in 0 until historySize) {
                    val historicalTimeMs = if (trackpadLive) event.getHistoricalEventTime(h) else 0L
                    for (i in 0 until event.pointerCount) {
                        applyPointerMove(
                            event.getHistoricalX(i, h),
                            event.getHistoricalY(i, h),
                            event.getPointerId(i),
                            layout,
                            historicalTimeMs,
                        )
                    }
                    onSampleApplied?.invoke()
                }
                val timeMs = if (trackpadLive) event.eventTime else 0L
                for (i in 0 until event.pointerCount) {
                    applyPointerMove(
                        event.getX(i),
                        event.getY(i),
                        event.getPointerId(i),
                        layout,
                        timeMs,
                    )
                }
                onSampleApplied?.invoke()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(event, event.actionIndex)
                onSampleApplied?.invoke()
            }
            MotionEvent.ACTION_CANCEL -> {
                reset()
                onSampleApplied?.invoke()
            }
        }
    }

    fun reset() {
        state = GamepadTouchView.GamepadState()
        resetStickDeltas()
        resetPointerIds()
        trackpad.reset()
    }

    private fun resetStickDeltas() {
        leftStickDx = 0f
        leftStickDy = 0f
        rightStickDx = 0f
        rightStickDy = 0f
        l3StickDx = 0f
        l3StickDy = 0f
        r3StickDx = 0f
        r3StickDy = 0f
    }

    private fun resetPointerIds() {
        leftStickPointerId = INVALID_POINTER
        rightStickPointerId = INVALID_POINTER
        l3StickPointerId = INVALID_POINTER
        r3StickPointerId = INVALID_POINTER
        ltPointerId = INVALID_POINTER
        rtPointerId = INVALID_POINTER
        dpadPointerId = INVALID_POINTER
        lbPointerId = INVALID_POINTER
        rbPointerId = INVALID_POINTER
        abxyPointerCount = 0
    }

    // The controls a finger can land on, in hit-test precedence.
    private enum class Region {
        LEFT_STICK,
        RIGHT_STICK,
        L3,
        R3,
        LT,
        RT,
        LB,
        RB,
        DPAD,
        ABXY,
        MIC_MUTE,
        SELECT,
        START,
        HOME,
        TRACKPAD,
        TRACKPAD_CLICK,
        NONE,
    }

    private fun regionAt(
        x: Float,
        y: Float,
        l: GamepadLayout,
    ): Region {
        for (i in HIT_ORDER.indices) {
            val control = HIT_ORDER[i]
            if (l.shows(control) && isUnder(control, x, y, l)) return regionOf(control)
        }
        return Region.NONE
    }

    private fun isUnder(
        control: PadControl,
        x: Float,
        y: Float,
        l: GamepadLayout,
    ): Boolean =
        when (control) {
            PadControl.LEFT_STICK -> l.leftStick.reaches(x, y, PICKUP_RADIUS_FACTOR)
            PadControl.RIGHT_STICK -> l.rightStick.reaches(x, y, PICKUP_RADIUS_FACTOR)
            PadControl.L3 -> l.l3Stick.reaches(x, y, PICKUP_RADIUS_FACTOR)
            PadControl.R3 -> l.r3Stick.reaches(x, y, PICKUP_RADIUS_FACTOR)
            PadControl.LT -> l.ltRect.contains(x, y)
            PadControl.RT -> l.rtRect.contains(x, y)
            PadControl.LB -> l.lbRect.contains(x, y)
            PadControl.RB -> l.rbRect.contains(x, y)
            PadControl.DPAD -> l.dpadRect.contains(x, y)
            PadControl.FACE_BUTTONS -> l.abxyRect.contains(x, y)
            PadControl.MIC_MUTE -> l.micMuteRect?.contains(x, y) == true
            PadControl.SELECT -> l.select.reaches(x, y, CENTER_BTN_PICKUP_FACTOR)
            PadControl.START -> l.start.reaches(x, y, CENTER_BTN_PICKUP_FACTOR)
            PadControl.HOME -> l.home.reaches(x, y, CENTER_BTN_PICKUP_FACTOR)
            PadControl.TRACKPAD -> trackpadTakes(x, y, l)
        }

    private fun trackpadTakes(
        x: Float,
        y: Float,
        l: GamepadLayout,
    ): Boolean {
        val isLive = trackpadMode != GamepadTouchView.TrackpadMode.NONE
        val isOnIt = l.trackpadRect?.contains(x, y) == true
        return isLive && isOnIt
    }

    private fun regionOf(control: PadControl): Region =
        when (control) {
            PadControl.LEFT_STICK -> Region.LEFT_STICK
            PadControl.RIGHT_STICK -> Region.RIGHT_STICK
            PadControl.L3 -> Region.L3
            PadControl.R3 -> Region.R3
            PadControl.LT -> Region.LT
            PadControl.RT -> Region.RT
            PadControl.LB -> Region.LB
            PadControl.RB -> Region.RB
            PadControl.DPAD -> Region.DPAD
            PadControl.FACE_BUTTONS -> Region.ABXY
            PadControl.MIC_MUTE -> Region.MIC_MUTE
            PadControl.SELECT -> Region.SELECT
            PadControl.START -> Region.START
            PadControl.HOME -> Region.HOME
            PadControl.TRACKPAD -> Region.TRACKPAD
        }

    private fun handlePointerDown(
        event: MotionEvent,
        idx: Int,
        l: GamepadLayout,
    ) {
        val x = event.getX(idx)
        val y = event.getY(idx)
        val pid = event.getPointerId(idx)
        when (regionAt(x, y, l)) {
            Region.LEFT_STICK -> leftStickPointerId = pid
            Region.RIGHT_STICK -> rightStickPointerId = pid
            Region.L3 -> {
                l3StickPointerId = pid
                state.buttons = state.buttons or GamepadTouchView.BTN_LS
            }
            Region.R3 -> {
                r3StickPointerId = pid
                state.buttons = state.buttons or GamepadTouchView.BTN_RS
            }
            Region.LT -> {
                ltPointerId = pid
                state.leftTrigger = triggerRailValue(y, l.ltRect.top, l.ltRect.bottom, analogTriggers)
            }
            Region.RT -> {
                rtPointerId = pid
                state.rightTrigger = triggerRailValue(y, l.rtRect.top, l.rtRect.bottom, analogTriggers)
            }
            Region.LB -> {
                lbPointerId = pid
                state.buttons = state.buttons or GamepadTouchView.BTN_LB
            }
            Region.RB -> {
                rbPointerId = pid
                state.buttons = state.buttons or GamepadTouchView.BTN_RB
            }
            Region.DPAD -> {
                dpadPointerId = pid
                state.hatSwitch = dpadHatSwitchFor(x, y, l)
            }
            Region.ABXY -> {
                putAbxyPointer(pid, abxyZoneBitsFor(x, y, l, abxyMask))
                refreshAbxyButtons()
            }
            // Momentary like the pad's own mute button: the press is an edge, and what it
            // toggles is the mute state the overlay owns.
            Region.MIC_MUTE -> state.buttons = state.buttons or GamepadTouchView.BTN_MIC_MUTE
            Region.SELECT -> state.buttons = state.buttons or GamepadTouchView.BTN_SELECT
            Region.START -> state.buttons = state.buttons or GamepadTouchView.BTN_START
            Region.HOME -> state.buttons = state.buttons or GamepadTouchView.BTN_HOME
            Region.TRACKPAD ->
                l.trackpadRect?.let { tp ->
                    if (trackpad.pointerDown(pid, x, y, tp, event.eventTime)) {
                        state.buttons = state.buttons or GamepadTouchView.BTN_TOUCHPAD_CLICK
                    }
                }
            // A click pointer is only ever assigned on the release side; regionAt never yields it.
            Region.TRACKPAD_CLICK, Region.NONE -> Unit
        }
    }

    private fun applyPointerMove(
        x: Float,
        y: Float,
        pid: Int,
        l: GamepadLayout,
        eventTimeMs: Long,
    ) {
        if (pid == leftStickPointerId) {
            writeStickAxesAt(x, y, l.leftStick, stickScratch)
            leftStickDx = stickScratch.dx
            leftStickDy = stickScratch.dy
            state.leftX = stickScratch.axisX
            state.leftY = stickScratch.axisY
        }
        if (pid == rightStickPointerId) {
            writeStickAxesAt(x, y, l.rightStick, stickScratch)
            rightStickDx = stickScratch.dx
            rightStickDy = stickScratch.dy
            state.rightX = stickScratch.axisX
            state.rightY = stickScratch.axisY
        }
        if (pid == l3StickPointerId) {
            writeStickAxesAt(x, y, l.l3Stick, stickScratch)
            l3StickDx = stickScratch.dx
            l3StickDy = stickScratch.dy
            state.leftX = stickScratch.axisX
            state.leftY = stickScratch.axisY
        }
        if (pid == r3StickPointerId) {
            writeStickAxesAt(x, y, l.r3Stick, stickScratch)
            r3StickDx = stickScratch.dx
            r3StickDy = stickScratch.dy
            state.rightX = stickScratch.axisX
            state.rightY = stickScratch.axisY
        }
        if (pid == ltPointerId) {
            state.leftTrigger = triggerRailValue(y, l.ltRect.top, l.ltRect.bottom, analogTriggers)
        }
        if (pid == rtPointerId) {
            state.rightTrigger = triggerRailValue(y, l.rtRect.top, l.rtRect.bottom, analogTriggers)
        }
        if (pid == dpadPointerId) {
            state.hatSwitch = dpadHatSwitchFor(x, y, l)
        }
        val abxyIdx = abxyPointerIndex(pid)
        if (abxyIdx >= 0) {
            val newBits = abxyZoneBitsFor(x, y, l, abxyMask)
            if (newBits != abxyPointerMasks[abxyIdx]) {
                abxyPointerMasks[abxyIdx] = newBits
                refreshAbxyButtons()
            }
        }
        trackpad.pointerMove(pid, x, y, l.trackpadRect, eventTimeMs)
    }

    // The control a lifted pointer was holding. Button regions clear by pointer ID (never by
    // position) so a drag-off before release doesn't leave the bit stuck.
    private fun ownerOf(pid: Int): Region =
        when {
            pid == leftStickPointerId -> Region.LEFT_STICK
            pid == rightStickPointerId -> Region.RIGHT_STICK
            pid == l3StickPointerId -> Region.L3
            pid == r3StickPointerId -> Region.R3
            pid == ltPointerId -> Region.LT
            pid == rtPointerId -> Region.RT
            pid == dpadPointerId -> Region.DPAD
            abxyPointerIndex(pid) >= 0 -> Region.ABXY
            pid == lbPointerId -> Region.LB
            pid == rbPointerId -> Region.RB
            trackpad.isClickPointer(pid) -> Region.TRACKPAD_CLICK
            trackpad.isTouchPointer(pid) -> Region.TRACKPAD
            else -> Region.NONE
        }

    private fun handlePointerUp(
        event: MotionEvent,
        idx: Int,
    ) {
        val pid = event.getPointerId(idx)
        when (ownerOf(pid)) {
            Region.LEFT_STICK -> releaseLeftStick()
            Region.RIGHT_STICK -> releaseRightStick()
            Region.L3 -> releaseL3()
            Region.R3 -> releaseR3()
            Region.LT -> {
                ltPointerId = INVALID_POINTER
                state.leftTrigger = 0
            }
            Region.RT -> {
                rtPointerId = INVALID_POINTER
                state.rightTrigger = 0
            }
            Region.DPAD -> {
                dpadPointerId = INVALID_POINTER
                state.hatSwitch = GamepadTouchView.HAT_NONE
            }
            Region.ABXY -> {
                removeAbxyPointer(pid)
                refreshAbxyButtons()
            }
            Region.LB -> {
                lbPointerId = INVALID_POINTER
                state.buttons = state.buttons and GamepadTouchView.BTN_LB.inv()
            }
            Region.RB -> {
                rbPointerId = INVALID_POINTER
                state.buttons = state.buttons and GamepadTouchView.BTN_RB.inv()
            }
            Region.TRACKPAD_CLICK -> releaseTrackpadClick(pid)
            Region.TRACKPAD -> trackpad.pointerUp(pid, event.eventTime)
            // The centre buttons and the mute pill aren't pointer-tracked: drop them all on any
            // unmatched up. The stick clicks are, and only their own pointer releases them.
            Region.MIC_MUTE, Region.SELECT, Region.START, Region.HOME, Region.NONE -> releaseCentreButtons()
        }
    }

    private fun releaseLeftStick() {
        leftStickPointerId = INVALID_POINTER
        leftStickDx = 0f
        leftStickDy = 0f
        state.leftX = 0
        state.leftY = 0
    }

    private fun releaseRightStick() {
        rightStickPointerId = INVALID_POINTER
        rightStickDx = 0f
        rightStickDy = 0f
        state.rightX = 0
        state.rightY = 0
    }

    private fun releaseL3() {
        l3StickPointerId = INVALID_POINTER
        l3StickDx = 0f
        l3StickDy = 0f
        state.leftX = 0
        state.leftY = 0
        state.buttons = state.buttons and GamepadTouchView.BTN_LS.inv()
    }

    private fun releaseR3() {
        r3StickPointerId = INVALID_POINTER
        r3StickDx = 0f
        r3StickDy = 0f
        state.rightX = 0
        state.rightY = 0
        state.buttons = state.buttons and GamepadTouchView.BTN_RS.inv()
    }

    private fun releaseTrackpadClick(pid: Int) {
        if (trackpad.releaseClick(pid)) {
            state.buttons = state.buttons and GamepadTouchView.BTN_TOUCHPAD_CLICK.inv()
        }
    }

    private fun releaseCentreButtons() {
        state.buttons = state.buttons and UNTRACKED_BUTTONS.inv()
    }

    private fun abxyPointerIndex(pid: Int): Int {
        for (i in 0 until abxyPointerCount) {
            if (abxyPointerIds[i] == pid) return i
        }
        return -1
    }

    private fun putAbxyPointer(
        pid: Int,
        bits: Int,
    ) {
        val existing = abxyPointerIndex(pid)
        if (existing >= 0) {
            abxyPointerMasks[existing] = bits
            return
        }
        if (abxyPointerCount < abxyPointerIds.size) {
            abxyPointerIds[abxyPointerCount] = pid
            abxyPointerMasks[abxyPointerCount] = bits
            abxyPointerCount++
        }
    }

    private fun removeAbxyPointer(pid: Int) {
        val idx = abxyPointerIndex(pid)
        if (idx < 0) return
        val last = abxyPointerCount - 1
        abxyPointerIds[idx] = abxyPointerIds[last]
        abxyPointerMasks[idx] = abxyPointerMasks[last]
        abxyPointerCount = last
    }

    private fun refreshAbxyButtons() {
        var bits = 0
        for (i in 0 until abxyPointerCount) bits = bits or abxyPointerMasks[i]
        state.buttons = (state.buttons and abxyMask.inv()) or bits
    }

    companion object {
        private const val INVALID_POINTER = -1
        private const val MAX_ABXY_POINTERS = 16

        // First match wins. The mic-mute pill is checked before the three centre circles, not just
        // before the trackpad: the pill hangs directly below the home button, and on a short screen
        // the layout clamps it up into the home pickup halo.
        private val HIT_ORDER: List<PadControl> =
            listOf(
                PadControl.LEFT_STICK,
                PadControl.RIGHT_STICK,
                PadControl.L3,
                PadControl.R3,
                PadControl.LT,
                PadControl.RT,
                PadControl.LB,
                PadControl.RB,
                PadControl.DPAD,
                PadControl.FACE_BUTTONS,
                PadControl.MIC_MUTE,
                PadControl.SELECT,
                PadControl.START,
                PadControl.HOME,
                PadControl.TRACKPAD,
            )

        // The buttons no pointer owns, dropped together by any lift the tracked regions do not claim.
        private const val UNTRACKED_BUTTONS =
            GamepadTouchView.BTN_SELECT or GamepadTouchView.BTN_START or
                GamepadTouchView.BTN_HOME or GamepadTouchView.BTN_MIC_MUTE
    }
}
