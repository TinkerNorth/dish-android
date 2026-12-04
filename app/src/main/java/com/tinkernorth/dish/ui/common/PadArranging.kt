// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

// The room the pad has on screen: everything its layout needs besides the skin and the arrangement.
internal data class PadFrame(
    val width: Int,
    val height: Int,
    val density: Float,
    val insets: EdgeInsets,
) {
    val safeArea: Box get() = padSafeArea(width, height, density, insets)
}

// A finger on the pad while it is being arranged, in view pixels.
internal sealed interface ArrangeTouch {
    data class Press(
        val x: Float,
        val y: Float,
    ) : ArrangeTouch

    data class Drag(
        val x: Float,
        val y: Float,
    ) : ArrangeTouch

    data object Release : ArrangeTouch
}
