// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.R

private const val ALPHA_MAX = 255f
private const val FULL_TURN_DEG = 360f
private const val TOP_START_DEG = -90f
private const val SPEC_SIZE_PX = 64f

// The spinner spec: stroke and sweep as fractions of the 64px art, the track dimmed under it.
private const val SPINNER_STROKE_RATIO = 6f / SPEC_SIZE_PX
private const val SPINNER_SWEEP_FRACTION = 50f / 138f
private const val SPINNER_TRACK_ALPHA = 0.25f

private fun linearLoop(
    durationMs: Long,
    onFrame: (phase: Float) -> Unit,
): ValueAnimator =
    ValueAnimator.ofFloat(0f, 1f).apply {
        duration = durationMs
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        // Linear: any easing would change the spec's visual rhythm.
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { animator -> onFrame(animator.animatedValue as Float) }
    }

class DishSpinnerDrawable(
    context: Context,
    private val sizePx: Int,
) : Drawable(),
    Animatable {
    private val color = ContextCompat.getColor(context, R.color.colorPrimary)

    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            this.color = this@DishSpinnerDrawable.color
        }

    private val rect = RectF()

    private var phase: Float = 0f
    private val animator = linearLoop(context.resources.getInteger(R.integer.motion_duration_spinner).toLong(), ::onFrame)

    private fun onFrame(p: Float) {
        phase = p
        invalidateSelf()
    }

    override fun getIntrinsicWidth(): Int = sizePx

    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() == 0 || b.height() == 0) return
        val side = minOf(b.width(), b.height()).toFloat()
        val stroke = side * SPINNER_STROKE_RATIO
        strokePaint.strokeWidth = stroke
        val inset = stroke / 2f
        rect.set(
            b.left + inset,
            b.top + inset,
            b.right - inset,
            b.bottom - inset,
        )
        strokePaint.alpha = (SPINNER_TRACK_ALPHA * ALPHA_MAX).toInt()
        canvas.drawArc(rect, 0f, FULL_TURN_DEG, false, strokePaint)
        strokePaint.alpha = ALPHA_MAX.toInt()
        val sweep = FULL_TURN_DEG * SPINNER_SWEEP_FRACTION
        val rotation = phase * FULL_TURN_DEG
        canvas.drawArc(rect, TOP_START_DEG + rotation, sweep, false, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
    }

    override fun setTintList(tint: ColorStateList?) {
        val tinted = tint?.defaultColor ?: color
        strokePaint.color = tinted
    }

    // Abstract on Drawable, so it must be implemented; deprecated there since API 29 because the
    // framework ignores it, which is why this override carries the same mark.
    @Deprecated("Drawable.getOpacity is unused by the framework from API 29.")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun start() {
        if (!animator.isStarted) animator.start()
    }

    override fun stop() {
        if (animator.isStarted) animator.cancel()
    }

    override fun isRunning(): Boolean = animator.isRunning

    override fun setVisible(
        visible: Boolean,
        restart: Boolean,
    ): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) {
            if (!animator.isStarted) animator.start()
        } else {
            if (animator.isStarted) animator.cancel()
        }
        return changed
    }
}
