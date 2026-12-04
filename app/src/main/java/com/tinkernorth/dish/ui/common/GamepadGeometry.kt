// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import kotlin.math.hypot

// One drawn control's outline: where it sits and whether a finger is on it.
internal sealed interface PadShape {
    val bounds: Box

    fun holds(
        x: Float,
        y: Float,
    ): Boolean
}

// A rectangle in view pixels with RectF's shape, kept off android.graphics so the pad's geometry
// can be computed and pinned on the JVM, where RectF is a stub that keeps no coordinates.
internal data class Box(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) : PadShape {
    override val bounds: Box get() = this

    override fun holds(
        x: Float,
        y: Float,
    ): Boolean = contains(x, y)

    val width: Float get() = right - left

    val height: Float get() = bottom - top

    val centerX: Float get() = (left + right) / 2f

    val centerY: Float get() = (top + bottom) / 2f

    // RectF.contains: the right and bottom edges are outside, and an empty box holds nothing.
    fun contains(
        x: Float,
        y: Float,
    ): Boolean {
        val isNotEmpty = left < right && top < bottom
        val insideX = x >= left && x < right
        val insideY = y >= top && y < bottom
        return isNotEmpty && insideX && insideY
    }
}

// A round control in view pixels: a stick, a stick click or one of the centre buttons.
internal data class Circle(
    val cx: Float,
    val cy: Float,
    val radius: Float,
) : PadShape {
    override val bounds: Box get() = Box(cx - radius, cy - radius, cx + radius, cy + radius)

    override fun holds(
        x: Float,
        y: Float,
    ): Boolean = reaches(x, y, reach = 1f)

    // Whether (x, y) lies within [reach] radii of the centre, the halo a finger is forgiven in.
    fun reaches(
        x: Float,
        y: Float,
        reach: Float,
    ): Boolean {
        val distance = hypot(x - cx, y - cy)
        return distance < radius * reach
    }
}

// The system-bar and display-cutout insets the pad keeps its controls clear of.
internal data class EdgeInsets(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

internal val NO_INSETS = EdgeInsets(left = 0, top = 0, right = 0, bottom = 0)
