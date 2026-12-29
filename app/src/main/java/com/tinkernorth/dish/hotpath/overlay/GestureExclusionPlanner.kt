// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.core.model.PlayControlMode

/**
 * Zero-allocation Android API 29+ system gesture exclusion planner enforcing Android's strict
 * `<= 200 dp` per-edge budget across all 5 Play control modes (`A-3`, D-106).
 *
 * Writes up to 4 `[left, top, right, bottom]` rectangles into a caller-owned `IntArray(16)` and
 * returns the rectangle count (`0..4`). `PlaySurfaceActivity` copies them into 4 pre-allocated
 * `android.graphics.Rect` instances so unit tests never depend on Android stub `Rect`s.
 */
class GestureExclusionPlanner {
    private var dockVisible: Boolean = false
    private var dockOnRight: Boolean = true
    private var dockTopPx: Int = 0
    private var dockBottomPx: Int = 0

    fun setDockState(
        visible: Boolean,
        onRight: Boolean,
        topPx: Int,
        bottomPx: Int,
    ) {
        dockVisible = visible
        dockOnRight = onRight
        dockTopPx = topPx
        dockBottomPx = bottomPx
    }

    fun computeBands(
        mode: PlayControlMode,
        widthPx: Int,
        heightPx: Int,
        edgeWidthPx: Int,
        maxBudgetPerSidePx: Int,
        isZoomed: Boolean,
        outRects16: IntArray,
    ): Int {
        if (!hasValidGeometry(widthPx, heightPx, edgeWidthPx, maxBudgetPerSidePx)) return 0
        val edge = edgeWidthPx.coerceAtMost(widthPx / 2)
        if (mode === PlayControlMode.NONE) return 0
        if (mode === PlayControlMode.GAMEPAD || mode === PlayControlMode.HYBRID) {
            return writeGamepadBands(widthPx, heightPx, edge, maxBudgetPerSidePx, outRects16)
        }
        return writePointerBands(
            widthPx = widthPx,
            heightPx = heightPx,
            edge = edge,
            maxBudgetPerSidePx = maxBudgetPerSidePx,
            isZoomed = isZoomed,
            out = outRects16,
        )
    }

    private fun hasValidGeometry(
        widthPx: Int,
        heightPx: Int,
        edgeWidthPx: Int,
        maxBudgetPerSidePx: Int,
    ): Boolean {
        val validArea = widthPx > 0 && heightPx > 0
        return validArea && edgeWidthPx > 0 && maxBudgetPerSidePx > 0
    }

    private fun writeGamepadBands(
        widthPx: Int,
        heightPx: Int,
        edge: Int,
        maxBudgetPx: Int,
        out: IntArray,
    ): Int {
        // Budget split per side: <= 30% top trigger band (max 60/200) + <= 70% lower thumb band (max 140/200).
        val triggerH = ((maxBudgetPx * TRIGGER_BUDGET_NUM) / BUDGET_DENOM).coerceAtMost(heightPx / 3)
        val lowerH = (maxBudgetPx - triggerH).coerceAtMost(heightPx - triggerH).coerceAtLeast(0)
        val lowerTop = (heightPx - lowerH).coerceAtLeast(triggerH)
        var count = 0
        count = putRect(out, count, 0, 0, edge, triggerH)
        count = putRect(out, count, 0, lowerTop, edge, heightPx)
        count = putRect(out, count, widthPx - edge, 0, widthPx, triggerH)
        count = putRect(out, count, widthPx - edge, lowerTop, widthPx, heightPx)
        return count
    }

    private fun writePointerBands(
        widthPx: Int,
        heightPx: Int,
        edge: Int,
        maxBudgetPerSidePx: Int,
        isZoomed: Boolean,
        out: IntArray,
    ): Int {
        if (dockVisible) {
            val dockCap = ((maxBudgetPerSidePx * DOCK_BUDGET_NUM) / BUDGET_DENOM).coerceAtLeast(1)
            val top = dockTopPx.coerceIn(0, heightPx)
            val bottom = dockBottomPx.coerceIn(top, (top + dockCap).coerceAtMost(heightPx))
            if (bottom <= top) return 0
            val left = if (dockOnRight) widthPx - edge else 0
            val right = if (dockOnRight) widthPx else edge
            return putRect(out, 0, left, top, right, bottom)
        }
        if (!isZoomed) return 0
        val panBandH = ((maxBudgetPerSidePx * ZOOM_BAND_NUM) / BUDGET_DENOM).coerceAtMost(heightPx)
        val top = ((heightPx - panBandH) / 2).coerceAtLeast(0)
        val bottom = (top + panBandH).coerceAtMost(heightPx)
        var count = 0
        count = putRect(out, count, 0, top, edge, bottom)
        count = putRect(out, count, widthPx - edge, top, widthPx, bottom)
        return count
    }

    private fun putRect(
        out: IntArray,
        index: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Int {
        if (right <= left || bottom <= top || (index + 1) * 4 > out.size) return index
        val base = index * 4
        out[base] = left
        out[base + 1] = top
        out[base + 2] = right
        out[base + 3] = bottom
        return index + 1
    }

    private companion object {
        const val BUDGET_DENOM = 100
        const val TRIGGER_BUDGET_NUM = 30
        const val DOCK_BUDGET_NUM = 80
        const val ZOOM_BAND_NUM = 60
    }
}
