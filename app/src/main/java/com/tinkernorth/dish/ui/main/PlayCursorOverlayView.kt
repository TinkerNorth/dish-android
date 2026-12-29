// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.screen.HardwareCursorState
import java.nio.ByteBuffer

/** Narrow seam over cursor rendering so [PlaySurfaceInputBridge] is 100% JVM-testable without Android Views. */
interface PlayCursorSink {
    fun updateHardwareCursor(state: HardwareCursorState)

    fun updateVirtualMouse(
        visible: Boolean,
        xNorm: Int,
        yNorm: Int,
    )

    fun clearCursor()
}

/**
 * Lightweight pointer-passthrough overlay rendering either the Protocol 7 hardware cursor (`0x07`)
 * or the Desktop Mode Controller Virtual Mouse cursor directly over the video surface with zero
 * per-frame allocations (custom RGBA bitmaps are only reallocated when shapeGen or size changes).
 */
class PlayCursorOverlayView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs),
        PlayCursorSink {
        private val fillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.dish_touch_cursor_reticle)
                style = Paint.Style.FILL
            }
        private val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ContextCompat.getColor(context, R.color.dish_pad_overlay_halo)
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                strokeJoin = Paint.Join.ROUND
            }
        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val arrowPath = Path()
        private val arrowUnit = resources.getDimension(R.dimen.dish_glyph_md) / ARROW_UNIT_DIVISOR

        private var cursorVisible = false
        private var normX = HALF_NORM
        private var normY = HALF_NORM
        private var hotspotX = 0
        private var hotspotY = 0
        private var sourceVideoWidth = 0
        private var sourceVideoHeight = 0
        private var lastShapeGen = -1
        private var lastUpdateSeq = -1L
        private var cursorBitmap: Bitmap? = null
        private var useCustomBitmap = false

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setVideoSize(
            videoWidth: Int,
            videoHeight: Int,
        ) {
            sourceVideoWidth = videoWidth
            sourceVideoHeight = videoHeight
        }

        override fun updateHardwareCursor(state: HardwareCursorState) {
            if (state.updateSeq == lastUpdateSeq) return
            lastUpdateSeq = state.updateSeq
            cursorVisible = state.visible
            if (!state.visible) {
                invalidate()
                return
            }
            val vw = sourceVideoWidth.coerceAtLeast(1)
            val vh = sourceVideoHeight.coerceAtLeast(1)
            normX = ((state.x.toLong() * MAX_NORM) / vw).toInt().coerceIn(0, MAX_NORM)
            normY = ((state.y.toLong() * MAX_NORM) / vh).toInt().coerceIn(0, MAX_NORM)
            hotspotX = state.hotspotX
            hotspotY = state.hotspotY

            val rgba = state.rgba
            val hasRgba =
                !state.standardShape &&
                    state.width in 1..MAX_CURSOR_DIM &&
                    state.height in 1..MAX_CURSOR_DIM &&
                    rgba != null &&
                    state.rgbaBytes >= state.width * state.height * 4
            if (hasRgba && state.shapeGen != lastShapeGen) {
                lastShapeGen = state.shapeGen
                uploadCursorBitmap(state.width, state.height, rgba)
                useCustomBitmap = true
            } else if (!hasRgba) {
                useCustomBitmap = false
            }
            invalidate()
        }

        override fun updateVirtualMouse(
            visible: Boolean,
            xNorm: Int,
            yNorm: Int,
        ) {
            val sameState = visible == cursorVisible && !useCustomBitmap
            val sameCoords = xNorm == normX && yNorm == normY
            if (sameState && sameCoords) return
            cursorVisible = visible
            useCustomBitmap = false
            normX = xNorm.coerceIn(0, MAX_NORM)
            normY = yNorm.coerceIn(0, MAX_NORM)
            hotspotX = 0
            hotspotY = 0
            invalidate()
        }

        override fun clearCursor() {
            if (!cursorVisible) return
            cursorVisible = false
            invalidate()
        }

        private fun uploadCursorBitmap(
            w: Int,
            h: Int,
            rgba: ByteArray,
        ) {
            val existing = cursorBitmap
            val sizeMatches = existing != null && existing.width == w && existing.height == h
            val target =
                if (sizeMatches && !existing.isRecycled) {
                    existing
                } else {
                    existing?.recycle()
                    createBitmap(w, h).also { cursorBitmap = it }
                }
            target.copyPixelsFromBuffer(ByteBuffer.wrap(rgba, 0, w * h * 4))
        }

        override fun onDraw(canvas: Canvas) {
            if (!cursorVisible || width <= 0 || height <= 0) return
            val px = (normX.toFloat() / MAX_NORM.toFloat()) * width.toFloat()
            val py = (normY.toFloat() / MAX_NORM.toFloat()) * height.toFloat()
            val bmp = cursorBitmap
            if (useCustomBitmap && bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, px - hotspotX, py - hotspotY, bitmapPaint)
                return
            }
            drawDefaultArrow(canvas, px, py)
        }

        private fun drawDefaultArrow(
            canvas: Canvas,
            x: Float,
            y: Float,
        ) {
            val unit = arrowUnit
            arrowPath.rewind()
            arrowPath.moveTo(x, y)
            arrowPath.lineTo(x, y + 18f * unit)
            arrowPath.lineTo(x + 4.5f * unit, y + 14f * unit)
            arrowPath.lineTo(x + 8.5f * unit, y + 21f * unit)
            arrowPath.lineTo(x + 11.2f * unit, y + 19.5f * unit)
            arrowPath.lineTo(x + 7.2f * unit, y + 12.5f * unit)
            arrowPath.lineTo(x + 13f * unit, y + 12.5f * unit)
            arrowPath.close()
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, strokePaint)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            cursorBitmap?.recycle()
            cursorBitmap = null
        }

        private companion object {
            const val MAX_NORM = 65_535
            const val HALF_NORM = 32_768
            const val MAX_CURSOR_DIM = 128
            const val ARROW_UNIT_DIVISOR = 20f
        }
    }
