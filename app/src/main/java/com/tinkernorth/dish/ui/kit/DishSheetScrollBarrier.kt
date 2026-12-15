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
 * (D-84.1): absorbs unconsumed vertical post-scroll deltas and post-fling velocity so scrolling or
 * flinging back to the top of a sheet list never leaks into the outer sheet's swipe-to-dismiss
 * `AnchoredDraggable` (preventing top-edge bounce/oscillation loops). Dragging the sheet's drag
 * handle, pinned header, or pinned footer outside this barrier continues to dismiss the sheet.
 */
internal class DishSheetScrollBarrier(
    private val enabled: () -> Boolean = { true },
) : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = if (enabled()) Offset(x = 0f, y = available.y) else Offset.Zero

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = if (enabled()) Velocity(x = 0f, y = available.y) else Velocity.Zero
}

/**
 * Isolates vertical scroll and fling overflow from an enclosing `ModalBottomSheet` while
 * preserving horizontal nested scroll and allowing the drag handle and pinned chrome to dismiss.
 */
@Composable
fun Modifier.dishIsolateSheetScroll(enabled: () -> Boolean = { true }): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val connection = remember { DishSheetScrollBarrier { currentEnabled() } }
    return this.nestedScroll(connection)
}
