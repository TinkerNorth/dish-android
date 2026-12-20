// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity

/**
 * Nested-scroll barrier placed around scrollable bodies inside Material 3 `ModalBottomSheet`s
 * (D-84.1): tracks [absorbedInnerScrollInCurrentDrag] so a fresh downward drag starting at scroll
 * offset 0 passes cleanly through to `ModalBottomSheet` for swipe-to-dismiss, while any drag or
 * fling that already scrolled inner content absorbs vertical overflow and post-fling bounce
 * velocity (preventing top-edge bounce/oscillation loops).
 */
internal class DishSheetScrollBarrier(
    private val enabled: () -> Boolean = { true },
) : NestedScrollConnection {
    private var absorbedInnerScrollInCurrentDrag = false
    private var lastSource: NestedScrollSource? = null

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        val previousSource = lastSource
        lastSource = source
        if (!enabled()) {
            absorbedInnerScrollInCurrentDrag = false
            return Offset.Zero
        }
        if (previousSource == NestedScrollSource.SideEffect && source == NestedScrollSource.UserInput) {
            absorbedInnerScrollInCurrentDrag = false
        }
        if (consumed.y != 0f) {
            absorbedInnerScrollInCurrentDrag = true
            return Offset(x = 0f, y = available.y)
        }
        val isFreshDownwardDrag =
            source == NestedScrollSource.UserInput &&
                available.y > 0f &&
                !absorbedInnerScrollInCurrentDrag
        return if (isFreshDownwardDrag) {
            Offset.Zero
        } else {
            Offset(x = 0f, y = available.y)
        }
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity {
        val shouldAbsorb =
            enabled() && (absorbedInnerScrollInCurrentDrag || consumed.y != 0f || available.y < 0f)
        absorbedInnerScrollInCurrentDrag = false
        lastSource = null
        return if (shouldAbsorb) Velocity(x = 0f, y = available.y) else Velocity.Zero
    }
}

/**
 * Isolates mid-scroll vertical overflow and fling bounce from an enclosing `ModalBottomSheet`
 * while preserving fresh swipe-to-dismiss from scroll offset 0 and horizontal nested scroll.
 */
@Composable
fun Modifier.dishIsolateSheetScroll(enabled: () -> Boolean = { true }): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val connection = remember { DishSheetScrollBarrier { currentEnabled() } }
    return this.nestedScroll(connection)
}
