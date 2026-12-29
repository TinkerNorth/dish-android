// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tinkernorth.dish.core.model.DEFAULT_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.DEFAULT_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.StickBehavior
import com.tinkernorth.dish.hotpath.overlay.TetheredStickTracker
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import kotlin.math.max

class GamepadTouchView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        interface Listener {
            fun onGamepadStateChanged(state: GamepadState)

            fun onTrackpadStateChanged(state: TouchpadState) = Unit
        }

        // What the trackpad zone does for the bound destination: NONE hides it, TOUCH
        // streams DS4-shaped finger frames (satellite), CLICK is a plain pad-click
        // button for a wire with no touch channel (Moonlight).
        enum class TrackpadMode {
            NONE,
            TOUCH,
            CLICK,
        }

        var listener: Listener? = null

        data class GamepadState(
            var buttons: Int = 0,
            var hatSwitch: Int = HAT_NONE,
            var leftX: Short = 0,
            var leftY: Short = 0,
            var rightX: Short = 0,
            var rightY: Short = 0,
            var leftTrigger: Int = 0,
            var rightTrigger: Int = 0,
        )

        companion object {
            private const val NO_POINTER = -1

            const val BTN_A = 1 shl 0
            const val BTN_B = 1 shl 1
            const val BTN_X = 1 shl 2
            const val BTN_Y = 1 shl 3
            const val BTN_LB = 1 shl 4
            const val BTN_RB = 1 shl 5
            const val BTN_SELECT = 1 shl 6
            const val BTN_START = 1 shl 7
            const val BTN_LS = 1 shl 8
            const val BTN_RS = 1 shl 9
            const val BTN_HOME = 1 shl 10

            // Local-only bit: hidToXusb ignores it, so it never leaks into an XUSB wire
            // report. The satellite carries the click inside the touch frame instead, and
            // the Moonlight sender maps it onto that wire's own touchpad button flag.
            const val BTN_TOUCHPAD_CLICK = 1 shl 11

            // Local-only too, and for a second reason on top of the first: this bit is a
            // momentary PRESS, while the wire's WBUTTON_MIC_MUTE carries the mute STATE the
            // press toggles. The overlay owns that state (it is what gates capture), so the
            // press stops here and only [withMicMute] ever puts anything on the wire.
            const val BTN_MIC_MUTE = 1 shl 12

            // MSG_MIC_LED's own states; the two lit ones both accent the pill, pulse by breathing it.
            internal const val MIC_LED_STATE_OFF = 0
            internal const val MIC_LED_STATE_PULSE = 2

            const val HAT_NONE = 0
            const val HAT_N = 1
            const val HAT_NE = 2
            const val HAT_E = 3
            const val HAT_SE = 4
            const val HAT_S = 5
            const val HAT_SW = 6
            const val HAT_W = 7
            const val HAT_NW = 8
        }

        var skin = GamepadSkin.Xbox
            set(value) {
                if (field == value) return
                field = value
                if (isAttachedToWindow) {
                    ensureDrawablesLoaded()
                }
                relayout()
                invalidate()
            }

        // How a person arranged this skin's controls; the skin's own layout until they do.
        var arrangement: PadArrangement = PadArrangement()
            set(value) {
                if (field == value) return
                field = value
                relayout()
                invalidate()
            }

        // In the arranger a finger moves controls instead of pressing them, hidden controls are
        // drawn faintly so they can be picked and shown again, and the picked one is outlined.
        var arranging: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        // True when drawn as a transparent control layer over a PC's picture (D-91, D-106).
        var overPicture: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                alpha = if (value) FULL_ALPHA else FULL_ALPHA
                invalidate()
            }

        var overlayOpacity: Float = DEFAULT_PAD_OVERLAY_OPACITY
            set(value) {
                val clamped = value.coerceIn(MIN_PAD_OVERLAY_OPACITY, MAX_PAD_OVERLAY_OPACITY)
                if (field == clamped) return
                field = clamped
                invalidate()
            }

        var overlayScale: Float = DEFAULT_PAD_OVERLAY_SCALE
            set(value) {
                val clamped = value.coerceIn(MIN_PAD_OVERLAY_SCALE, MAX_PAD_OVERLAY_SCALE)
                if (field == clamped) return
                field = clamped
                scaleX = if (overPicture) clamped else DEFAULT_PAD_OVERLAY_SCALE
                scaleY = if (overPicture) clamped else DEFAULT_PAD_OVERLAY_SCALE
                invalidate()
            }

        var stickBehavior: StickBehavior = StickBehavior.FLOATING_TETHERED
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        var hapticsEnabled: Boolean = true

        var hybridLeftOnly: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        internal val leftStickTracker = TetheredStickTracker()
        internal val rightStickTracker = TetheredStickTracker()
        private var floatingLeftPointerId = NO_POINTER
        private var floatingRightPointerId = NO_POINTER
        private val stickAxesScratch = ShortArray(2)
        private var lastButtonsForHaptic = 0
        private var lastHatForHaptic = HAT_NONE

        fun isVisibleControlAt(
            x: Float,
            y: Float,
        ): Boolean {
            val l = layout ?: return false
            val hit = l.visibleControlAt(x, y) ?: return false
            if (hybridLeftOnly && isRightSideHybridControl(hit)) return false
            return true
        }

        // Invoked when overPicture is true and a touch lands outside any visible control.
        var onBackgroundTouch: (() -> Unit)? = null

        var selected: PadControl? = null
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        internal var onArrangeTouch: ((ArrangeTouch) -> Unit)? = null

        internal var onPadFrame: ((PadFrame) -> Unit)? = null
            set(value) {
                field = value
                frame?.let { value?.invoke(it) }
            }

        // The layout as drawn.
        internal val laidOut: GamepadLayout? get() = layout

        var trackpadMode = TrackpadMode.NONE
            set(value) {
                if (field == value) return
                field = value
                recognizer.trackpadMode = value
                relayout()
                invalidate()
            }

        // Emulated types without analog triggers (Switch Pro) keep the plain
        // full-press rails; everything else gets the slide-to-pull rail.
        var analogTriggers: Boolean = true
            set(value) {
                if (field == value) return
                field = value
                recognizer.analogTriggers = value
                invalidate()
            }

        // Host-driven feedback rendered on the skin (VirtualPadFeedbackStore): the
        // phone has no lightbar, player-LED or adaptive-trigger hardware, so the
        // on-screen pad shows them the way the real controller would.
        var lightbarColor: Int? = null
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        var playerLedMask: Int = 0
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        var leftTriggerEffect: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        var rightTriggerEffect: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        // The LOCAL mute state (MicMuteStore), which is what actually gates capture.
        var micMuted: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        // The HOST's mic lamp in the wire's own states (0 off, 1 on, 2 pulse), from MSG_MIC_LED.
        var micMuteLedState: Int = 0
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        private val drawables = GamepadSkinDrawables()
        private var loadedSkin: GamepadSkin? = null
        private val renderer = GamepadPadRenderer(context, drawables)
        private var safeInsets = NO_INSETS
        private var density = 1f
        private var layout: GamepadLayout? = null
        private var frame: PadFrame? = null
        private var arrangingPointerId = NO_POINTER
        private val recognizer = GamepadGestureRecognizer()
        private var trackpadClickFlash = false
        private var pendingTrackpadTap: GamepadGestureRecognizer.TrackpadTap? = null
        private val endTrackpadPulseRunnable = Runnable(::endPendingTrackpadClickPulse)
        private val micPulseRunnable = Runnable(::invalidate)
        private val onGamepadSampleApplied: () -> Unit = ::dispatchGamepadSample

        init {
            ViewCompat.setOnApplyWindowInsetsListener(this, ::onSafeInsetsChanged)
        }

        private fun ensureDrawablesLoaded() {
            if (loadedSkin == skin) return
            drawables.load(context, skin)
            loadedSkin = skin
        }

        internal fun scheduleMicPulse() {
            if (!isAttachedToWindow) return
            removeCallbacks(micPulseRunnable)
            postOnAnimationDelayed(micPulseRunnable, MIC_PULSE_FRAME_MS)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            ensureDrawablesLoaded()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(endTrackpadPulseRunnable)
            removeCallbacks(micPulseRunnable)
            pendingTrackpadTap = null
            trackpadClickFlash = false
            super.onDetachedFromWindow()
        }

        private fun onSafeInsetsChanged(
            v: View,
            wi: WindowInsetsCompat,
        ): WindowInsetsCompat {
            val ins = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val mirror = max(ins.left, ins.right)
            val next = EdgeInsets(mirror, ins.top, mirror, ins.bottom)
            val unchanged = next == safeInsets
            if (unchanged) return wi
            safeInsets = next
            val laidOut = v.width > 0 && v.height > 0
            if (laidOut) {
                relayout()
                invalidate()
            }
            return wi
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldW: Int,
            oldH: Int,
        ) {
            super.onSizeChanged(w, h, oldW, oldH)
            density = resources.displayMetrics.density
            relayout()
        }

        private fun relayout() {
            if (width <= 0 || height <= 0) return
            density = resources.displayMetrics.density
            recognizer.trackpadTapSlopPx = TRACKPAD_TAP_SLOP_DP * density
            layout =
                computeGamepadLayout(width, height, density, safeInsets, skin, trackpadMode != TrackpadMode.NONE, arrangement)
            configureStickTrackers(layout)
            reportFrame()
        }

        private fun configureStickTrackers(l: GamepadLayout?) {
            val activeLayout = l ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            leftStickTracker.configure(
                homeX = activeLayout.leftStick.cx,
                homeY = activeLayout.leftStick.cy,
                radius = activeLayout.leftStick.radius,
                zoneLeft = 0f,
                zoneTop = h * 0.35f,
                zoneRight = w * 0.45f,
                zoneBottom = h,
            )
            rightStickTracker.configure(
                homeX = activeLayout.rightStick.cx,
                homeY = activeLayout.rightStick.cy,
                radius = activeLayout.rightStick.radius,
                zoneLeft = w * 0.55f,
                zoneTop = h * 0.35f,
                zoneRight = w,
                zoneBottom = h,
            )
        }

        private fun reportFrame() {
            val next = PadFrame(width, height, density, safeInsets)
            if (next == frame) return
            frame = next
            onPadFrame?.invoke(next)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            ensureDrawablesLoaded()
            renderer.draw(canvas, this, layout, recognizer, density, trackpadClickFlash)
        }

        // Opt out of vsync coalescing so each touch sensor sample is delivered as it arrives
        // instead of being batched to display refresh.
        private fun requestUnbufferedOnFirstDown(event: MotionEvent) {
            val isADown =
                event.actionMasked == MotionEvent.ACTION_DOWN ||
                    event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
            if (isADown) requestUnbufferedDispatch(event)
        }

        internal fun hitsHybridLeftControl(
            x: Float,
            y: Float,
        ): Boolean {
            val l = layout ?: return false
            val hit = l.visibleControlAt(x, y)
            if (hit != null && (!hybridLeftOnly || !isRightSideHybridControl(hit))) return true
            return overPicture &&
                stickBehavior == StickBehavior.FLOATING_TETHERED &&
                floatingLeftPointerId == NO_POINTER &&
                x >= leftStickTracker.zoneLeft &&
                x <= leftStickTracker.zoneRight &&
                y >= leftStickTracker.zoneTop &&
                y <= leftStickTracker.zoneBottom
        }

        internal fun onHybridSplitTouchEvent(event: MotionEvent): Boolean {
            val l = layout ?: return false
            if (arranging) {
                arrangeWith(event)
                return true
            }
            requestUnbufferedOnFirstDown(event)
            val consumedByFloating =
                overPicture &&
                    stickBehavior == StickBehavior.FLOATING_TETHERED &&
                    handleFloatingStickTouch(event, l)
            if (!consumedByFloating) {
                recognizer.onTouchEvent(event, l, onGamepadSampleApplied)
            }
            invalidate()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val l = layout ?: return false
            if (arranging) {
                arrangeWith(event)
                return true
            }
            if (isOverPicturePassthroughDown(event, l)) {
                onBackgroundTouch?.invoke()
                return false
            }
            requestUnbufferedOnFirstDown(event)
            val consumedByFloating =
                overPicture &&
                    stickBehavior == StickBehavior.FLOATING_TETHERED &&
                    handleFloatingStickTouch(event, l)
            if (!consumedByFloating) {
                recognizer.onTouchEvent(event, l, onGamepadSampleApplied)
                if (recognizer.consumeTrackpadDirty()) {
                    listener?.onTrackpadStateChanged(recognizer.trackpadState)
                }
                recognizer.takePendingTrackpadTap()?.let { tap ->
                    performClick()
                    pulseTrackpadClick(tap)
                }
            }
            invalidate()
            return true
        }

        private fun isOverPicturePassthroughDown(
            event: MotionEvent,
            l: GamepadLayout,
        ): Boolean {
            if (!overPicture || event.actionMasked != MotionEvent.ACTION_DOWN) return false
            val hit = l.visibleControlAt(event.x, event.y)
            return hit == null || (hybridLeftOnly && isRightSideHybridControl(hit))
        }

        private fun handleFloatingStickTouch(
            event: MotionEvent,
            l: GamepadLayout,
        ): Boolean =
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> handleFloatingStickDown(event, l)
                MotionEvent.ACTION_MOVE -> handleFloatingStickMove(event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> handleFloatingStickUp(event)
                MotionEvent.ACTION_CANCEL -> {
                    cancelFloatingSticks()
                    false
                }
                else -> false
            }

        private fun handleFloatingStickDown(
            event: MotionEvent,
            l: GamepadLayout,
        ): Boolean {
            val idx = event.actionIndex
            val px = event.getX(idx)
            val py = event.getY(idx)
            val hit = l.visibleControlAt(px, py)
            val inLeftFloatZone =
                hybridLeftOnly &&
                    hit == null &&
                    px >= leftStickTracker.zoneLeft &&
                    px <= leftStickTracker.zoneRight &&
                    py >= leftStickTracker.zoneTop &&
                    py <= leftStickTracker.zoneBottom
            return when {
                (hit == PadControl.LEFT_STICK || inLeftFloatZone) && floatingLeftPointerId == NO_POINTER -> {
                    floatingLeftPointerId = event.getPointerId(idx)
                    leftStickTracker.onDown(px, py, floating = true, outAxes2 = stickAxesScratch)
                    applyTrackerAxes(isLeft = true)
                    true
                }
                !hybridLeftOnly && hit == PadControl.RIGHT_STICK && floatingRightPointerId == NO_POINTER -> {
                    floatingRightPointerId = event.getPointerId(idx)
                    rightStickTracker.onDown(px, py, floating = true, outAxes2 = stickAxesScratch)
                    applyTrackerAxes(isLeft = false)
                    true
                }
                else -> false
            }
        }

        private fun handleFloatingStickMove(event: MotionEvent): Boolean {
            val leftMoved = moveFloatingStickPointer(event, floatingLeftPointerId, leftStickTracker, isLeft = true)
            val rightMoved = moveFloatingStickPointer(event, floatingRightPointerId, rightStickTracker, isLeft = false)
            return (leftMoved || rightMoved) && event.pointerCount == countFloatingPointers()
        }

        private fun moveFloatingStickPointer(
            event: MotionEvent,
            pointerId: Int,
            tracker: TetheredStickTracker,
            isLeft: Boolean,
        ): Boolean {
            if (pointerId == NO_POINTER) return false
            val idx = event.findPointerIndex(pointerId)
            if (idx < 0) return false
            val haptic = tracker.onMove(event.getX(idx), event.getY(idx), floating = true, outAxes2 = stickAxesScratch)
            if (haptic != 0 && hapticsEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            applyTrackerAxes(isLeft = isLeft)
            return true
        }

        private fun handleFloatingStickUp(event: MotionEvent): Boolean {
            val pid = event.getPointerId(event.actionIndex)
            return when (pid) {
                floatingLeftPointerId -> {
                    floatingLeftPointerId = NO_POINTER
                    leftStickTracker.onUpOrCancel(stickAxesScratch)
                    applyTrackerAxes(isLeft = true)
                    true
                }
                floatingRightPointerId -> {
                    floatingRightPointerId = NO_POINTER
                    rightStickTracker.onUpOrCancel(stickAxesScratch)
                    applyTrackerAxes(isLeft = false)
                    true
                }
                else -> false
            }
        }

        private fun cancelFloatingSticks() {
            if (floatingLeftPointerId != NO_POINTER) {
                floatingLeftPointerId = NO_POINTER
                leftStickTracker.onUpOrCancel(stickAxesScratch)
                applyTrackerAxes(isLeft = true)
            }
            if (floatingRightPointerId != NO_POINTER) {
                floatingRightPointerId = NO_POINTER
                rightStickTracker.onUpOrCancel(stickAxesScratch)
                applyTrackerAxes(isLeft = false)
            }
        }

        private fun countFloatingPointers(): Int =
            (if (floatingLeftPointerId != NO_POINTER) 1 else 0) + (if (floatingRightPointerId != NO_POINTER) 1 else 0)

        private fun applyTrackerAxes(isLeft: Boolean) {
            if (isLeft) {
                recognizer.state.leftX = stickAxesScratch[0]
                recognizer.state.leftY = stickAxesScratch[1]
            } else {
                recognizer.state.rightX = stickAxesScratch[0]
                recognizer.state.rightY = stickAxesScratch[1]
            }
            dispatchGamepadSample()
        }

        private fun dispatchGamepadSample() {
            val s = recognizer.state
            if (overPicture && hapticsEnabled) {
                val newlyPressed = s.buttons and lastButtonsForHaptic.inv()
                if (newlyPressed != 0) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (s.hatSwitch != lastHatForHaptic && s.hatSwitch != HAT_NONE) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            lastButtonsForHaptic = s.buttons
            lastHatForHaptic = s.hatSwitch
            listener?.onGamepadStateChanged(s)
        }

        // The arranger follows one finger: the first down, until it lifts.
        private fun arrangeWith(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startArranging(event)
                MotionEvent.ACTION_MOVE -> dragArranging(event)
                MotionEvent.ACTION_POINTER_UP -> liftArrangingPointer(event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endArranging()
            }
        }

        private fun startArranging(event: MotionEvent) {
            arrangingPointerId = event.getPointerId(0)
            onArrangeTouch?.invoke(ArrangeTouch.Press(event.x, event.y))
        }

        private fun dragArranging(event: MotionEvent) {
            val index = event.findPointerIndex(arrangingPointerId)
            if (index < 0) return
            onArrangeTouch?.invoke(ArrangeTouch.Drag(event.getX(index), event.getY(index)))
        }

        private fun liftArrangingPointer(event: MotionEvent) {
            val isTheArrangingFinger = event.getPointerId(event.actionIndex) == arrangingPointerId
            if (isTheArrangingFinger) endArranging()
        }

        private fun endArranging() {
            if (arrangingPointerId == NO_POINTER) return
            arrangingPointerId = NO_POINTER
            onArrangeTouch?.invoke(ArrangeTouch.Release)
            performClick()
        }

        // A trackpad tap is the one gesture on this surface that is a click: the host gets it as
        // the pad click pulse, accessibility services as the click event super sends.
        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        // A quick, still tap replays as a short press-and-release: the tap's own frames
        // carried touch-without-click, so the click is synthesised after the lift, held
        // one pulse so a report cadence as slow as the resend tick still sees it.
        private fun pulseTrackpadClick(tap: GamepadGestureRecognizer.TrackpadTap) {
            trackpadClickFlash = true
            pendingTrackpadTap = tap
            listener?.onTrackpadStateChanged(
                TouchpadState(
                    finger0Active = true,
                    buttonPressed = true,
                    finger0TrackingId = tap.trackingId,
                    finger0X = tap.x,
                    finger0Y = tap.y,
                    eventTimeMs = tap.eventTimeMs,
                ),
            )
            removeCallbacks(endTrackpadPulseRunnable)
            postDelayed(endTrackpadPulseRunnable, TRACKPAD_CLICK_PULSE_MS)
        }

        // A finger that landed during the pulse owns the surface now, so the lift is not
        // published over it. The flash clears either way.
        private fun endPendingTrackpadClickPulse() {
            val tap = pendingTrackpadTap ?: return
            pendingTrackpadTap = null
            trackpadClickFlash = false
            if (!recognizer.trackpadState.anyFingerDown()) {
                listener?.onTrackpadStateChanged(
                    TouchpadState(eventTimeMs = tap.eventTimeMs + TRACKPAD_CLICK_PULSE_MS),
                )
            }
            invalidate()
        }
    }

private const val MIC_PULSE_FRAME_MS = 33L
private const val FULL_ALPHA = 1.0f

internal fun isRightSideHybridControl(control: PadControl): Boolean =
    control == PadControl.FACE_BUTTONS ||
        control == PadControl.RIGHT_STICK ||
        control == PadControl.R3 ||
        control == PadControl.RB ||
        control == PadControl.RT
