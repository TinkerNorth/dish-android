// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.hotpath.overlay.TouchpadState

class TouchpadSurfaceView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        interface Listener {
            fun onTouchpadStateChanged(state: TouchpadState)

            fun onTouchActivityChanged(active: Boolean) = Unit
        }

        var listener: Listener? = null

        var overPicture: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                bgPaint.alpha = if (value) OVER_PICTURE_BG_ALPHA else FULL_BG_ALPHA
                invalidate()
            }

        private val fingers = TouchpadFingerTracker()

        var clickWhenTouched: Boolean
            get() = fingers.clickWhenTouched
            set(value) {
                fingers.clickWhenTouched = value
                if (fingers.state.anyFingerDown()) emit()
            }

        var accepting: Boolean = true
            set(value) {
                if (field == value) return
                field = value
                if (!value && fingers.state.anyFingerDown()) {
                    // Force a clean lift so the receiver doesn't get stuck with held bits when ownership is yanked mid-gesture.
                    fingers.liftAll()
                    listener?.onTouchActivityChanged(false)
                    emit()
                }
                alpha = if (value) ACCEPTING_ALPHA else DIM_ALPHA
                invalidate()
            }

        private val insetPx: Float = dpToPx(INSET_DP)
        private val labelLiftPx: Float = dpToPx(LABEL_LIFT_DP)
        private val hintGapPx: Float = dpToPx(HINT_GAP_DP)
        private val fingerRadiusPx: Float = dpToPx(FINGER_RADIUS_DP)

        private val bgPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.colorSurfaceDim)
                style = Paint.Style.FILL
            }
        private val outlinePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.colorTouchpadOutline)
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(OUTLINE_STROKE_DP)
            }
        private val fingerPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.colorTouchpadFinger)
                style = Paint.Style.FILL
            }
        private val labelPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.colorOnSurface)
                textSize = spToPx(LABEL_TEXT_SP)
                textAlign = Paint.Align.CENTER
            }
        private val hintPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.colorOnSurfaceVariant)
                textSize = spToPx(HINT_TEXT_SP)
                textAlign = Paint.Align.CENTER
            }

        private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

        private fun spToPx(sp: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

        var label: String = ""
            set(value) {
                field = value
                invalidate()
            }

        var hint: String = ""
            set(value) {
                field = value
                invalidate()
            }

        init {
            alpha = ACCEPTING_ALPHA
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!accepting) return false
            // Pre-layout (width/height = 0) would normalise to int16 saturation and poison every
            // subsequent delta.
            val laidOut = width > 0 && height > 0
            if (!laidOut) return false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> onFingerDown(event)
                MotionEvent.ACTION_MOVE -> onFingersMoved(event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL ->
                    // performClick stays in onTouchEvent: the ClickableViewAccessibility check
                    // only recognises the call when it is here.
                    if (onFingerUp(event)) performClick()
                else -> return false
            }
            return true
        }

        private fun onFingerDown(event: MotionEvent) {
            // Opt out of vsync coalescing so the first MOVE's delta isn't a full input-frame
            // larger than subsequent ones (cause of the first-touch jump).
            requestUnbufferedDispatch(event)
            val index = event.actionIndex
            val pointerId = event.getPointerId(index)
            val firstFingerLanded =
                fingers.fingerDown(pointerId, event.getX(index), event.getY(index), width, height, event.eventTime)
            if (firstFingerLanded) listener?.onTouchActivityChanged(true)
            emit()
        }

        private fun onFingersMoved(event: MotionEvent) {
            var changed = false
            for (i in 0 until event.pointerCount) {
                val pointerId = event.getPointerId(i)
                val moved = fingers.fingerMoved(pointerId, event.getX(i), event.getY(i), width, height, event.eventTime)
                changed = changed || moved
            }
            if (changed) emit()
        }

        /** Answers whether that lift ended a gesture the view should report as a click. */
        private fun onFingerUp(event: MotionEvent): Boolean {
            val pointerId = event.getPointerId(event.actionIndex)
            val lift = fingers.fingerLifted(event.actionMasked, pointerId)
            emit()
            val gestureEnded = lift != TouchpadLift.FINGERS_REMAIN
            if (gestureEnded) listener?.onTouchActivityChanged(false)
            return lift == TouchpadLift.LAST_FINGER_LIFTED
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun emit() {
            listener?.onTouchpadStateChanged(fingers.state)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(insetPx, insetPx, width - insetPx, height - insetPx, bgPaint)
            canvas.drawRect(insetPx, insetPx, width - insetPx, height - insetPx, outlinePaint)

            val cx = width / 2f
            val labelY = height / 2f - labelLiftPx
            if (label.isNotEmpty()) canvas.drawText(label, cx, labelY, labelPaint)
            if (hint.isNotEmpty()) canvas.drawText(hint, cx, labelY + hintPaint.fontSpacing + hintGapPx, hintPaint)

            val state = fingers.state
            if (state.finger0Active) drawFinger(canvas, state.finger0X, state.finger0Y)
            if (state.finger1Active) drawFinger(canvas, state.finger1X, state.finger1Y)
        }

        private fun drawFinger(
            canvas: Canvas,
            x: Short,
            y: Short,
        ) {
            val px = ((x.toInt() + HALF_INT16).toFloat() / NORM_INT16_SPAN) * width
            val py = ((y.toInt() + HALF_INT16).toFloat() / NORM_INT16_SPAN) * height
            canvas.drawCircle(px, py, fingerRadiusPx, fingerPaint)
        }

        companion object {
            const val ACCEPTING_ALPHA: Float = 1.0f

            const val DIM_ALPHA: Float = 0.4f

            private const val INSET_DP: Float = 4f
            private const val OUTLINE_STROKE_DP: Float = 1.5f
            private const val LABEL_TEXT_SP: Float = 20f
            private const val HINT_TEXT_SP: Float = 12f
            private const val LABEL_LIFT_DP: Float = 4f
            private const val HINT_GAP_DP: Float = 6f
            private const val FINGER_RADIUS_DP: Float = 14f
            private const val FULL_BG_ALPHA: Int = 0xFF
            private const val OVER_PICTURE_BG_ALPHA: Int = 0x38
        }
    }
