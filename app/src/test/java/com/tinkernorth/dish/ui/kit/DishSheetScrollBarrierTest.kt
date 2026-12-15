// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DishSheetScrollBarrierTest {
    @Test
    fun `when enabled absorbs vertical post-scroll delta and preserves horizontal delta`() {
        val barrier = DishSheetScrollBarrier(enabled = { true })

        val consumed =
            barrier.onPostScroll(
                consumed = Offset(x = 0f, y = 24f),
                available = Offset(x = 18f, y = 140f),
                source = NestedScrollSource.UserInput,
            )

        assertEquals(Offset(x = 0f, y = 140f), consumed)
    }

    @Test
    fun `when enabled absorbs vertical post-fling velocity and preserves horizontal velocity`() =
        runTest {
            val barrier = DishSheetScrollBarrier(enabled = { true })

            val consumed =
                barrier.onPostFling(
                    consumed = Velocity(x = 0f, y = 500f),
                    available = Velocity(x = 120f, y = 2400f),
                )

            assertEquals(Velocity(x = 0f, y = 2400f), consumed)
        }

    @Test
    fun `when disabled passes post-scroll and post-fling through to parent sheet`() =
        runTest {
            var active = false
            val barrier = DishSheetScrollBarrier(enabled = { active })

            assertEquals(
                Offset.Zero,
                barrier.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(x = 10f, y = 90f),
                    source = NestedScrollSource.UserInput,
                ),
            )
            assertEquals(
                Velocity.Zero,
                barrier.onPostFling(
                    consumed = Velocity.Zero,
                    available = Velocity(x = 10f, y = 1200f),
                ),
            )

            active = true
            assertEquals(
                Offset(x = 0f, y = 90f),
                barrier.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(x = 10f, y = 90f),
                    source = NestedScrollSource.SideEffect,
                ),
            )
        }
}
