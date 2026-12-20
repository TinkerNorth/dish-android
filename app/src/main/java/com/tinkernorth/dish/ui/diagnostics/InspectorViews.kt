// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.R
import kotlin.math.abs

private const val MAX_TRAIL_POINTS = 256
private const val MIN_TRAIL_DELTA_PX = 1.5f

internal class BoundedTrailBuffer(
    private val capacity: Int = MAX_TRAIL_POINTS,
    private val minDeltaPx: Float = MIN_TRAIL_DELTA_PX,
) {
    private val xs = FloatArray(capacity)
    private val ys = FloatArray(capacity)
    private var head = 0
    var size: Int = 0
        private set

    fun append(
        x: Float,
        y: Float,
    ) {
        if (capacity <= 0) return
        if (size > 0) {
            val lastIdx = (head + size - 1) % capacity
            if (abs(x - xs[lastIdx]) < minDeltaPx && abs(y - ys[lastIdx]) < minDeltaPx) {
                return
            }
        }
        if (size < capacity) {
            val tailIdx = (head + size) % capacity
            xs[tailIdx] = x
            ys[tailIdx] = y
            size++
        } else {
            xs[head] = x
            ys[head] = y
            head = (head + 1) % capacity
        }
    }

    fun populatePath(path: Path) {
        path.rewind()
        if (size == 0) return
        path.moveTo(xs[head], ys[head])
        for (i in 1 until size) {
            val idx = (head + i) % capacity
            path.lineTo(xs[idx], ys[idx])
        }
    }

    fun clear() {
        head = 0
        size = 0
    }
}

// Wire sticks are XUSB up-positive while screen pixels grow downward, so the stick plot
// flips Y here and nowhere else (the touch plot draws direct: MSG_TOUCHPAD is down-positive
// like the screen). Pure so the convention is pinned by a unit test.
internal fun stickPlotFractionX(v: Float): Float = (v + 1f) / 2f

internal fun stickPlotFractionY(v: Float): Float = (1f - v) / 2f

private const val TOUCH_HALF_RANGE = 32768f
private const val TOUCH_FULL_RANGE = 65535f

// MSG_TOUCHPAD carries full-range int16 in both axes, +Y down like the screen, so the wire
// minimum is the left or top edge and the maximum the right or bottom one.
internal fun touchPlotFraction(wire: Int): Float = (wire + TOUCH_HALF_RANGE) / TOUCH_FULL_RANGE

/**
 * Live stick plot: bounding box, crosshair, current position dot, and (during a range
 * capture) the sweep trail so the reach envelope is visible as it is learned. Inputs are
 * normalized -1..1 in the wire's XUSB orientation (+Y up).
 */
class StickPlotView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs) {
        private var x = 0f
        private var y = 0f
        private val trail = Path()
        private val trailBuffer = BoundedTrailBuffer()
        private var trailActive = false

        private val boxPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ContextCompat.getColor(context, R.color.colorOutline)
            }
        private val crossPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f
                color = ContextCompat.getColor(context, R.color.colorOutline)
            }
        private val dotPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = ContextCompat.getColor(context, R.color.colorPrimary)
            }
        private val trailPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ContextCompat.getColor(context, R.color.colorPrimaryMid)
            }

        fun update(sample: StickSample) {
            x = sample.x.coerceIn(-1f, 1f)
            y = sample.y.coerceIn(-1f, 1f)
            if (trailActive) {
                trailBuffer.append(toPxX(x), toPxY(y))
                trailBuffer.populatePath(trail)
            }
            invalidate()
        }

        fun startTrail() {
            trailBuffer.clear()
            trail.rewind()
            trailActive = true
            invalidate()
        }

        fun stopTrail() {
            trailActive = false
            invalidate()
        }

        fun clearTrail() {
            trailBuffer.clear()
            trail.rewind()
            invalidate()
        }

        private fun toPxX(v: Float): Float = PAD + stickPlotFractionX(v) * (width - 2 * PAD)

        private fun toPxY(v: Float): Float = PAD + stickPlotFractionY(v) * (height - 2 * PAD)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(1f, 1f, w - 1f, h - 1f, boxPaint)
            canvas.drawLine(w / 2f, PAD, w / 2f, h - PAD, crossPaint)
            canvas.drawLine(PAD, h / 2f, w - PAD, h / 2f, crossPaint)
            canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) / 2f - PAD, crossPaint)
            if (!trail.isEmpty) canvas.drawPath(trail, trailPaint)
            canvas.drawCircle(toPxX(x), toPxY(y), DOT_RADIUS, dotPaint)
        }

        private companion object {
            const val PAD = 8f
            const val DOT_RADIUS = 7f
        }
    }

/** Touch surface tester: rectangle with per-finger dots and trails, tinted on click. */
class TouchPlotView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs) {
        private var f0Active = false
        private var f0X = 0f
        private var f0Y = 0f
        private var f1Active = false
        private var f1X = 0f
        private var f1Y = 0f
        private var click = false
        private val trail0 = Path()
        private val trail1 = Path()
        private val trail0Buffer = BoundedTrailBuffer()
        private val trail1Buffer = BoundedTrailBuffer()

        private val boxPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ContextCompat.getColor(context, R.color.colorOutline)
            }
        private val clickPaint =
            Paint().apply {
                style = Paint.Style.FILL
                color = ContextCompat.getColor(context, R.color.colorPrimaryDark)
                alpha = 40
            }
        private val dot0Paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.colorPrimary) }
        private val dot1Paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.colorWarning) }
        private val trail0Paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ContextCompat.getColor(context, R.color.colorPrimaryMid)
            }
        private val trail1Paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ContextCompat.getColor(context, R.color.colorWarning)
                alpha = 140
            }

        // Wire coords are full-range int16 in both axes, +Y down.
        fun update(snapshot: InputSnapshot) {
            click = snapshot.click
            f0Active = snapshot.f0Active
            if (f0Active) {
                f0X = touchPlotFraction(snapshot.f0X) * width
                f0Y = touchPlotFraction(snapshot.f0Y) * height
                appendFingerTrail(f0X, f0Y, trail0Buffer, trail0)
            } else {
                clearFingerTrail(trail0Buffer, trail0)
            }
            f1Active = snapshot.f1Active
            if (f1Active) {
                f1X = touchPlotFraction(snapshot.f1X) * width
                f1Y = touchPlotFraction(snapshot.f1Y) * height
                appendFingerTrail(f1X, f1Y, trail1Buffer, trail1)
            } else {
                clearFingerTrail(trail1Buffer, trail1)
            }
            invalidate()
        }

        private fun appendFingerTrail(
            px: Float,
            py: Float,
            buffer: BoundedTrailBuffer,
            trail: Path,
        ) {
            buffer.append(px, py)
            buffer.populatePath(trail)
        }

        private fun clearFingerTrail(
            buffer: BoundedTrailBuffer,
            trail: Path,
        ) {
            if (buffer.size > 0) {
                buffer.clear()
                trail.rewind()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (click) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), clickPaint)
            canvas.drawRect(1f, 1f, width - 1f, height - 1f, boxPaint)
            if (!trail0.isEmpty) canvas.drawPath(trail0, trail0Paint)
            if (!trail1.isEmpty) canvas.drawPath(trail1, trail1Paint)
            if (f0Active) canvas.drawCircle(f0X, f0Y, DOT_RADIUS, dot0Paint)
            if (f1Active) canvas.drawCircle(f1X, f1Y, DOT_RADIUS, dot1Paint)
        }

        private companion object {
            const val DOT_RADIUS = 9f
        }
    }

/** Minimal polyline over the recent RTT window; scaled to its own max so shape survives spikes. */
class SparklineView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs) {
        private var values: FloatArray = FloatArray(0)

        private val linePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = ContextCompat.getColor(context, R.color.colorPrimary)
            }

        fun update(newValues: FloatArray) {
            if (values.contentEquals(newValues)) return
            values = newValues
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (values.size < 2) return
            val max = values.max().coerceAtLeast(1f)
            val stepX = width.toFloat() / (values.size - 1)
            var prevX = 0f
            var prevY = height - (values[0] / max) * (height - PAD)
            for (i in 1 until values.size) {
                val x = i * stepX
                val y = height - (values[i] / max) * (height - PAD)
                canvas.drawLine(prevX, prevY, x, y, linePaint)
                prevX = x
                prevY = y
            }
        }

        private companion object {
            const val PAD = 4f
        }
    }
