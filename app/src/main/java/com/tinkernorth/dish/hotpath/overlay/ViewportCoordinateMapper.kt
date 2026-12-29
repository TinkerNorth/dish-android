// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import kotlin.math.roundToInt

/**
 * Zero-allocation aspect-fit + pinch-zoom coordinate mapper between Android viewport coordinates
 * and normalized PC desktop coordinates `[0..65535]` (D-106).
 *
 * Also computes inverse-transformed clip bounds (`computeSurfaceClipBounds`) for `SurfaceView`
 * so zoomed video never bleeds past its container on API 24–32 (`A-8`).
 */
class ViewportCoordinateMapper {
    var viewW: Float = 0f
        private set
    var viewH: Float = 0f
        private set
    var videoW: Int = 0
        private set
    var videoH: Int = 0
        private set
    var fitX: Float = 0f
        private set
    var fitY: Float = 0f
        private set
    var fitW: Float = 0f
        private set
    var fitH: Float = 0f
        private set
    var scale: Float = MIN_SCALE
        private set
    var panX: Float = 0f
        private set
    var panY: Float = 0f
        private set

    val isZoomed: Boolean get() = scale > ZOOMED_EPSILON

    fun setViewport(
        widthPx: Float,
        heightPx: Float,
    ) {
        viewW = widthPx.coerceAtLeast(0f)
        viewH = heightPx.coerceAtLeast(0f)
        recomputeFitRect()
        clampPan()
    }

    fun setVideoSize(
        width: Int,
        height: Int,
    ) {
        videoW = width.coerceAtLeast(0)
        videoH = height.coerceAtLeast(0)
        recomputeFitRect()
        clampPan()
    }

    fun resetZoom() {
        scale = MIN_SCALE
        panX = 0f
        panY = 0f
    }

    /**
     * Zooms smoothly around viewport focus `(focusX, focusY)` by multiplying scale by [scaleFactor]
     * and translating by `(panDx, panDy)`. Clamped strictly to `[1.0x..4.0x]` and video bounds.
     */
    fun applyZoomPan(
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        panDx: Float,
        panDy: Float,
    ) {
        if (fitW <= 0f || fitH <= 0f) return
        val oldScale = scale
        val nextScale = (oldScale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        val cx = fitX + fitW * 0.5f
        val cy = fitY + fitH * 0.5f
        val ratio = nextScale / oldScale
        val nextPanX = (panX + panDx) * ratio + (focusX - cx) * (1f - ratio)
        val nextPanY = (panY + panDy) * ratio + (focusY - cy) * (1f - ratio)
        scale = nextScale
        panX = nextPanX
        panY = nextPanY
        clampPan()
    }

    fun panBy(
        dx: Float,
        dy: Float,
    ) {
        if (scale <= ZOOMED_EPSILON) return
        panX += dx
        panY += dy
        clampPan()
    }

    /**
     * Inverse-maps viewport point `(tx, ty)` into normalized `[0..65535]` PC coords written to
     * `outNorm2`. When [clampDuringDrag] is `false`, points farther than [bezelGuardPx] outside
     * the visible fitted video return `false` so letterbox taps don't click edge pixels.
     */
    fun inverseTouchToNorm(
        tx: Float,
        ty: Float,
        bezelGuardPx: Float,
        clampDuringDrag: Boolean,
        outNorm2: IntArray,
    ): Boolean {
        if (fitW <= 0f || fitH <= 0f) return false
        val cx = fitX + fitW * 0.5f
        val cy = fitY + fitH * 0.5f
        val unscaledX = ((tx - cx - panX) / scale) + cx
        val unscaledY = ((ty - cy - panY) / scale) + cy
        if (!clampDuringDrag) {
            val outsideX = unscaledX < fitX - bezelGuardPx || unscaledX > fitX + fitW + bezelGuardPx
            val outsideY = unscaledY < fitY - bezelGuardPx || unscaledY > fitY + fitH + bezelGuardPx
            if (outsideX || outsideY) return false
        }
        val u = ((unscaledX - fitX) / fitW).coerceIn(0f, 1f)
        val v = ((unscaledY - fitY) / fitH).coerceIn(0f, 1f)
        outNorm2[0] = (u * MAX_NORM_F).roundToInt().coerceIn(0, MAX_NORM)
        outNorm2[1] = (v * MAX_NORM_F).roundToInt().coerceIn(0, MAX_NORM)
        return true
    }

    /** Forward-maps normalized `[0..65535]` PC coords into viewport `(px, py)` written to `outView2`. */
    fun forwardNormToView(
        normX: Int,
        normY: Int,
        outView2: FloatArray,
    ) {
        if (fitW <= 0f || fitH <= 0f) {
            outView2[0] = 0f
            outView2[1] = 0f
            return
        }
        val u = normX.coerceIn(0, MAX_NORM).toFloat() / MAX_NORM_F
        val v = normY.coerceIn(0, MAX_NORM).toFloat() / MAX_NORM_F
        val baseX = fitX + u * fitW
        val baseY = fitY + v * fitH
        val cx = fitX + fitW * 0.5f
        val cy = fitY + fitH * 0.5f
        outView2[0] = cx + (baseX - cx) * scale + panX
        outView2[1] = cy + (baseY - cy) * scale + panY
    }

    /**
     * Computes inverse-transformed clip bounds `[left, top, right, bottom]` in `SurfaceView`-local
     * coordinates (`0..surfaceW`, `0..surfaceH`) clamped to the parent viewport (`A-8`).
     */
    fun computeSurfaceClipBounds(
        surfaceW: Int,
        surfaceH: Int,
        outRect4: IntArray,
    ) {
        val hasSurface = surfaceW > 0 && surfaceH > 0
        val hasView = viewW > 0f && viewH > 0f
        if (!hasSurface || !hasView) {
            outRect4[0] = 0
            outRect4[1] = 0
            outRect4[2] = surfaceW.coerceAtLeast(0)
            outRect4[3] = surfaceH.coerceAtLeast(0)
            return
        }
        val sx = surfaceW * 0.5f
        val sy = surfaceH * 0.5f
        val cx = viewW * 0.5f
        val cy = viewH * 0.5f
        val left = (sx + ((0f - cx - panX) / scale)).toInt().coerceIn(0, surfaceW)
        val top = (sy + ((0f - cy - panY) / scale)).toInt().coerceIn(0, surfaceH)
        val right = (sx + ((viewW - cx - panX) / scale)).roundToInt().coerceIn(left, surfaceW)
        val bottom = (sy + ((viewH - cy - panY) / scale)).roundToInt().coerceIn(top, surfaceH)
        outRect4[0] = left
        outRect4[1] = top
        outRect4[2] = right
        outRect4[3] = bottom
    }

    private fun recomputeFitRect() {
        if (viewW <= 0f || viewH <= 0f) {
            fitX = 0f
            fitY = 0f
            fitW = 0f
            fitH = 0f
            return
        }
        if (videoW <= 0 || videoH <= 0) {
            fitX = 0f
            fitY = 0f
            fitW = viewW
            fitH = viewH
            return
        }
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = viewW / viewH
        if (videoAspect > viewAspect) {
            fitW = viewW
            fitH = viewW / videoAspect
            fitX = 0f
            fitY = (viewH - fitH) * 0.5f
        } else {
            fitH = viewH
            fitW = viewH * videoAspect
            fitX = (viewW - fitW) * 0.5f
            fitY = 0f
        }
    }

    private fun clampPan() {
        if (scale <= ZOOMED_EPSILON) {
            scale = MIN_SCALE
            panX = 0f
            panY = 0f
            return
        }
        val maxPanX = ((fitW * scale - viewW) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((fitH * scale - viewH) * 0.5f).coerceAtLeast(0f)
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
    }

    private companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 4.0f
        const val ZOOMED_EPSILON = 1.01f
        const val MAX_NORM = 65_535
        const val MAX_NORM_F = 65_535f
    }
}
