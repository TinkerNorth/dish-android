// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.view.MotionEvent
import com.tinkernorth.dish.ui.common.ABXY_BTN_SPACING_FACTOR
import com.tinkernorth.dish.ui.common.ABXY_CENTER_ZONE_FRACTION
import com.tinkernorth.dish.ui.common.CENTER_BTN_PICKUP_FACTOR
import com.tinkernorth.dish.ui.common.DPAD_DIAGONAL_THRESHOLD
import com.tinkernorth.dish.ui.common.PICKUP_RADIUS_FACTOR
import com.tinkernorth.dish.ui.common.TRACKPAD_TAP_MAX_MS
import com.tinkernorth.dish.ui.common.TRIGGER_MAX
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal class GamepadGestureRecognizer {
    var state: GamepadTouchView.GamepadState = GamepadTouchView.GamepadState()
        private set

    var trackpadMode: GamepadTouchView.TrackpadMode = GamepadTouchView.TrackpadMode.NONE

    // False for emulated types without analog triggers (Switch Pro): a rail
    // touch is then a plain full press, the way it always was.
    var analogTriggers: Boolean = true

    var trackpadTapSlopPx: Float = 0f

    // Wire-shaped trackpad snapshot, mutated in place like [state]; the view forwards it
    // whenever [consumeTrackpadDirty] reports a change.
    val trackpadState = TouchpadSurfaceView.TouchpadState()

    data class TrackpadTap(
        val x: Short,
        val y: Short,
        val trackingId: Int,
        val eventTimeMs: Long,
    )

    private class TrackpadTouch(
        val downX: Float,
        val downY: Float,
        val downTimeMs: Long,
        val xNorm: Short,
        val yNorm: Short,
        var moved: Boolean = false,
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
    // MOVE so sliding from B into A drops B and picks up A.
    private val abxyPointerBits = mutableMapOf<Int, Int>()
    private val abxyMask =
        GamepadTouchView.BTN_A or GamepadTouchView.BTN_B or
            GamepadTouchView.BTN_X or GamepadTouchView.BTN_Y

    private val trackpadSlotForPointer = HashMap<Int, Int>(4)
    private val trackpadTouches = HashMap<Int, TrackpadTouch>(4)
    private val trackpadClickPointers = mutableSetOf<Int>()
    private var nextTrackpadTrackingId = 0
    private var trackpadDirty = false
    private var pendingTrackpadTap: TrackpadTap? = null

    fun consumeTrackpadDirty(): Boolean {
        val dirty = trackpadDirty
        trackpadDirty = false
        return dirty
    }

    fun takePendingTrackpadTap(): TrackpadTap? {
        val tap = pendingTrackpadTap
        pendingTrackpadTap = null
        return tap
    }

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
                val trackpadLive = trackpadSlotForPointer.isNotEmpty()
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
        resetTrackpad()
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
        abxyPointerBits.clear()
    }

    private fun resetTrackpad() {
        trackpadSlotForPointer.clear()
        trackpadTouches.clear()
        trackpadClickPointers.clear()
        pendingTrackpadTap = null

        val hadFingersDown = trackpadState.anyFingerDown()
        if (!hadFingersDown) return
        // Clean lift so the receiver never keeps a finger the screen no longer holds.
        trackpadState.finger0Active = false
        trackpadState.finger1Active = false
        trackpadState.finger0X = 0
        trackpadState.finger0Y = 0
        trackpadState.finger1X = 0
        trackpadState.finger1Y = 0
        trackpadState.buttonPressed = false
        trackpadDirty = true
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
        val under = HIT_ORDER.firstOrNull { control -> l.shows(control) && isUnder(control, x, y, l) }
        return under?.let(::regionOf) ?: Region.NONE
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
                updateDpad(x, y, l)
            }
            Region.ABXY -> {
                abxyPointerBits[pid] = computeAbxyZone(x, y, l)
                refreshAbxyButtons()
            }
            // Momentary like the pad's own mute button: the press is an edge, and what it
            // toggles is the mute state the overlay owns.
            Region.MIC_MUTE -> state.buttons = state.buttons or GamepadTouchView.BTN_MIC_MUTE
            Region.SELECT -> state.buttons = state.buttons or GamepadTouchView.BTN_SELECT
            Region.START -> state.buttons = state.buttons or GamepadTouchView.BTN_START
            Region.HOME -> state.buttons = state.buttons or GamepadTouchView.BTN_HOME
            Region.TRACKPAD -> l.trackpadRect?.let { tp -> trackpadPointerDown(pid, x, y, tp, event.eventTime) }
            // A click pointer is only ever assigned on the release side; regionAt never yields it.
            Region.TRACKPAD_CLICK, Region.NONE -> Unit
        }
    }

    private fun trackpadPointerDown(
        pid: Int,
        x: Float,
        y: Float,
        tp: Box,
        timeMs: Long,
    ) {
        if (trackpadMode == GamepadTouchView.TrackpadMode.CLICK) {
            trackpadClickPointers += pid
            state.buttons = state.buttons or GamepadTouchView.BTN_TOUCHPAD_CLICK
            return
        }
        val slot =
            when {
                !trackpadState.finger0Active -> 0
                !trackpadState.finger1Active -> 1
                else -> return
            }
        trackpadSlotForPointer[pid] = slot
        val trackingId = nextTrackpadTrackingId++ and TRACKING_ID_WRAP_MASK
        val xNorm = trackpadNorm(x, tp.centerX, tp.width)
        val yNorm = trackpadNorm(y, tp.centerY, tp.height)
        if (slot == 0) {
            trackpadState.finger0Active = true
            trackpadState.finger0TrackingId = trackingId
            trackpadState.finger0X = xNorm
            trackpadState.finger0Y = yNorm
        } else {
            trackpadState.finger1Active = true
            trackpadState.finger1TrackingId = trackingId
            trackpadState.finger1X = xNorm
            trackpadState.finger1Y = yNorm
        }
        trackpadState.eventTimeMs = timeMs
        trackpadTouches[pid] = TrackpadTouch(x, y, timeMs, xNorm, yNorm)
        trackpadDirty = true
    }

    // Same int16 normalisation as TouchpadSurfaceView, rect-relative; the receiver owns
    // the mapping to the emulated pad's own coordinate space.
    private fun trackpadNorm(
        v: Float,
        center: Float,
        span: Float,
    ): Short {
        val s = max(span, 1f)
        val lo = center - s / 2f
        return spanToWire(v - lo, s)
    }

    private fun applyPointerMove(
        x: Float,
        y: Float,
        pid: Int,
        l: GamepadLayout,
        eventTimeMs: Long,
    ) {
        if (pid == leftStickPointerId) {
            val r = stickAxesAt(x, y, l.leftStick)
            leftStickDx = r.dx
            leftStickDy = r.dy
            state.leftX = r.axisX
            state.leftY = r.axisY
        }
        if (pid == rightStickPointerId) {
            val r = stickAxesAt(x, y, l.rightStick)
            rightStickDx = r.dx
            rightStickDy = r.dy
            state.rightX = r.axisX
            state.rightY = r.axisY
        }
        if (pid == l3StickPointerId) {
            val r = stickAxesAt(x, y, l.l3Stick)
            l3StickDx = r.dx
            l3StickDy = r.dy
            state.leftX = r.axisX
            state.leftY = r.axisY
        }
        if (pid == r3StickPointerId) {
            val r = stickAxesAt(x, y, l.r3Stick)
            r3StickDx = r.dx
            r3StickDy = r.dy
            state.rightX = r.axisX
            state.rightY = r.axisY
        }
        // A claimed trigger rail keeps following the finger for the whole gesture,
        // clamped to the rail's span, so a slide off the edge holds its value.
        if (pid == ltPointerId) {
            state.leftTrigger = triggerRailValue(y, l.ltRect.top, l.ltRect.bottom, analogTriggers)
        }
        if (pid == rtPointerId) {
            state.rightTrigger = triggerRailValue(y, l.rtRect.top, l.rtRect.bottom, analogTriggers)
        }
        // Once a pointer claims the d-pad, the angle from its centre drives the hat for the
        // rest of the gesture, even when dragged outside the rect.
        if (pid == dpadPointerId) {
            updateDpad(x, y, l)
        }
        val currentBits = abxyPointerBits[pid]
        if (currentBits != null) {
            val newBits = computeAbxyZone(x, y, l)
            if (newBits != currentBits) {
                abxyPointerBits[pid] = newBits
                refreshAbxyButtons()
            }
        }
        val trackpadSlot = trackpadSlotForPointer[pid]
        val tp = l.trackpadRect
        if (trackpadSlot != null && tp != null) {
            val xNorm = trackpadNorm(x, tp.centerX, tp.width)
            val yNorm = trackpadNorm(y, tp.centerY, tp.height)
            if (trackpadSlot == 0) {
                trackpadState.finger0X = xNorm
                trackpadState.finger0Y = yNorm
            } else {
                trackpadState.finger1X = xNorm
                trackpadState.finger1Y = yNorm
            }
            trackpadState.eventTimeMs = eventTimeMs
            trackpadDirty = true
            trackpadTouches[pid]?.let { touch ->
                if (!touch.moved && hypot(x - touch.downX, y - touch.downY) > trackpadTapSlopPx) {
                    touch.moved = true
                }
            }
        }
    }

    // The control a lifted pointer was holding. Button regions clear by pointer ID (never by
    // position) so a drag-off before release doesn't leave the bit stuck. The stick clicks are
    // tracked like the rest; only the centre buttons and the mute pill are not, which is what
    // NONE ends up meaning.
    private fun ownerOf(pid: Int): Region =
        when {
            pid == leftStickPointerId -> Region.LEFT_STICK
            pid == rightStickPointerId -> Region.RIGHT_STICK
            pid == l3StickPointerId -> Region.L3
            pid == r3StickPointerId -> Region.R3
            pid == ltPointerId -> Region.LT
            pid == rtPointerId -> Region.RT
            pid == dpadPointerId -> Region.DPAD
            abxyPointerBits.containsKey(pid) -> Region.ABXY
            pid == lbPointerId -> Region.LB
            pid == rbPointerId -> Region.RB
            pid in trackpadClickPointers -> Region.TRACKPAD_CLICK
            trackpadSlotForPointer.containsKey(pid) -> Region.TRACKPAD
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
                abxyPointerBits.remove(pid)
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
            Region.TRACKPAD -> trackpadPointerUp(pid, event.eventTime)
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
        trackpadClickPointers.remove(pid)
        if (trackpadClickPointers.isEmpty()) {
            state.buttons = state.buttons and GamepadTouchView.BTN_TOUCHPAD_CLICK.inv()
        }
    }

    private fun releaseCentreButtons() {
        state.buttons = state.buttons and UNTRACKED_BUTTONS.inv()
    }

    private fun trackpadPointerUp(
        pid: Int,
        eventTimeMs: Long,
    ) {
        val trackpadSlot = trackpadSlotForPointer.remove(pid) ?: return
        if (trackpadSlot == 0) {
            trackpadState.finger0Active = false
            trackpadState.finger0X = 0
            trackpadState.finger0Y = 0
        } else {
            trackpadState.finger1Active = false
            trackpadState.finger1X = 0
            trackpadState.finger1Y = 0
        }
        trackpadState.eventTimeMs = eventTimeMs
        trackpadDirty = true
        val touch = trackpadTouches.remove(pid) ?: return
        // A quick, still touch is the pad click; the view replays it as a press pulse
        // once this lift frame has gone out.
        val isQuickStillLift = !touch.moved && eventTimeMs - touch.downTimeMs <= TRACKPAD_TAP_MAX_MS
        val padIsClear = !trackpadState.anyFingerDown()
        if (isQuickStillLift && padIsClear) {
            pendingTrackpadTap =
                TrackpadTap(
                    x = touch.xNorm,
                    y = touch.yNorm,
                    trackingId = nextTrackpadTrackingId++ and TRACKING_ID_WRAP_MASK,
                    eventTimeMs = eventTimeMs,
                )
        }
    }

    private fun updateDpad(
        x: Float,
        y: Float,
        l: GamepadLayout,
    ) {
        val dx = x - l.dpadRect.centerX
        val dy = y - l.dpadRect.centerY
        if (dx == 0f && dy == 0f) {
            state.hatSwitch = GamepadTouchView.HAT_NONE
            return
        }
        val absDx = abs(dx)
        val absDy = abs(dy)
        val major = max(absDx, absDy)
        val minor = min(absDx, absDy)
        val isDiagonal = (minor / major) >= DPAD_DIAGONAL_THRESHOLD
        val east = dx > 0
        val south = dy > 0
        state.hatSwitch =
            when {
                isDiagonal && east && south -> GamepadTouchView.HAT_SE
                isDiagonal && east && !south -> GamepadTouchView.HAT_NE
                isDiagonal && !east && south -> GamepadTouchView.HAT_SW
                isDiagonal && !east && !south -> GamepadTouchView.HAT_NW
                absDx >= absDy -> if (east) GamepadTouchView.HAT_E else GamepadTouchView.HAT_W
                else -> if (south) GamepadTouchView.HAT_S else GamepadTouchView.HAT_N
            }
    }

    private fun computeAbxyZone(
        x: Float,
        y: Float,
        l: GamepadLayout,
    ): Int {
        val dx = x - l.abxyRect.centerX
        val dy = y - l.abxyRect.centerY
        val sp = l.btnRadius * ABXY_BTN_SPACING_FACTOR
        val centerR = sp * ABXY_CENTER_ZONE_FRACTION
        if ((dx * dx + dy * dy) < centerR * centerR) {
            return abxyMask
        }
        val absDx = abs(dx)
        val absDy = abs(dy)
        val major = max(absDx, absDy)
        val minor = min(absDx, absDy)
        val isDiagonal = (minor / major) >= DPAD_DIAGONAL_THRESHOLD
        val east = dx > 0
        val south = dy > 0
        return when {
            isDiagonal && east && south -> GamepadTouchView.BTN_A or GamepadTouchView.BTN_B
            isDiagonal && east && !south -> GamepadTouchView.BTN_Y or GamepadTouchView.BTN_B
            isDiagonal && !east && south -> GamepadTouchView.BTN_A or GamepadTouchView.BTN_X
            isDiagonal && !east && !south -> GamepadTouchView.BTN_Y or GamepadTouchView.BTN_X
            absDx >= absDy -> if (east) GamepadTouchView.BTN_B else GamepadTouchView.BTN_X
            else -> if (south) GamepadTouchView.BTN_A else GamepadTouchView.BTN_Y
        }
    }

    private fun refreshAbxyButtons() {
        var bits = 0
        for (zoneBits in abxyPointerBits.values) bits = bits or zoneBits
        state.buttons = (state.buttons and abxyMask.inv()) or bits
    }

    companion object {
        private const val INVALID_POINTER = -1

        // First match wins. The mic-mute pill is checked before the three centre circles, not just
        // before the trackpad: the pill hangs directly below the home button, and on a short screen
        // the layout clamps it up into the home pickup halo. The halo is a forgiveness zone around
        // an invisible boundary; the pill is a drawn rect, so a finger inside it means the pill,
        // always.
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

// A finger at (x, y) on [stick], as the stick's own deflection.
private fun stickAxesAt(
    x: Float,
    y: Float,
    stick: Circle,
): StickAxes {
    val fromCentreX = (x - stick.cx) / stick.radius
    val fromCentreY = (y - stick.cy) / stick.radius
    return computeStickAxes(fromCentreX, fromCentreY)
}

// Analog trigger rail value for a finger at [y]: the top TRIGGER_FULL_ZONE_FRACTION
// of the rail is full pull (and a plain tap target); below it the value ramps from
// 0 at the rail's bottom edge to TRIGGER_MAX at the zone boundary, so the fill
// under the finger reads as "this far in". Clamped, so a drag past either edge
// pins to that edge's value.
internal fun triggerRailValue(
    y: Float,
    top: Float,
    bottom: Float,
    analog: Boolean,
): Int {
    if (!analog) return TRIGGER_MAX
    if (bottom <= top) return TRIGGER_MAX
    val clamped = y.coerceIn(top, bottom)
    val boundary = top + (bottom - top) * TRIGGER_FULL_ZONE_FRACTION
    if (clamped <= boundary) return TRIGGER_MAX
    val ramp = (bottom - clamped) / (bottom - boundary)
    return (ramp * TRIGGER_MAX).toInt().coerceIn(0, TRIGGER_MAX)
}
