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
    fun `when enabled absorbs vertical post-scroll delta after inner scroll and preserves horizontal delta`() {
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
    fun `when enabled absorbs vertical post-fling velocity after inner scroll and preserves horizontal velocity`() =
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
    fun `fresh downward drag from offset zero passes through to ModalBottomSheet for swipe-to-dismiss`() =
        runTest {
            val barrier = DishSheetScrollBarrier(enabled = { true })

            assertEquals(
                Offset.Zero,
                barrier.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(x = 4f, y = 64f),
                    source = NestedScrollSource.UserInput,
                ),
            )
            assertEquals(
                Velocity.Zero,
                barrier.onPostFling(
                    consumed = Velocity.Zero,
                    available = Velocity(x = 0f, y = 1600f),
                ),
            )
        }

    @Test
    fun `mid-scroll drag hitting top absorbs overflow and fling bounce then resets for next fresh drag`() =
        runTest {
            val barrier = DishSheetScrollBarrier(enabled = { true })

            // Inner list scrolls back toward top.
            assertEquals(
                Offset.Zero,
                barrier.onPostScroll(
                    consumed = Offset(x = 0f, y = 40f),
                    available = Offset.Zero,
                    source = NestedScrollSource.UserInput,
                ),
            )
            // Continued drag in the same gesture hits offset 0 -> absorbed so sheet does not bounce.
            assertEquals(
                Offset(x = 0f, y = 90f),
                barrier.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(x = 12f, y = 90f),
                    source = NestedScrollSource.UserInput,
                ),
            )
            // Fling bounce from that same drag is also absorbed and clears drag state.
            assertEquals(
                Velocity(x = 0f, y = 1800f),
                barrier.onPostFling(
                    consumed = Velocity.Zero,
                    available = Velocity(x = 60f, y = 1800f),
                ),
            )

            // Next fresh downward drag starting at offset 0 passes straight to ModalBottomSheet.
            assertEquals(
                Offset.Zero,
                barrier.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(x = 0f, y = 72f),
                    source = NestedScrollSource.UserInput,
                ),
            )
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

    @Test
    fun `interrupted fling without onPostFling resets barrier for next fresh downward drag`() {
        val barrier = DishSheetScrollBarrier(enabled = { true })

        // User drags inner list, then releases into a fling (SideEffect) that is interrupted before onPostFling.
        assertEquals(
            Offset.Zero,
            barrier.onPostScroll(
                consumed = Offset(x = 0f, y = 32f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            ),
        )
        assertEquals(
            Offset(x = 0f, y = 24f),
            barrier.onPostScroll(
                consumed = Offset(x = 0f, y = 16f),
                available = Offset(x = 0f, y = 24f),
                source = NestedScrollSource.SideEffect,
            ),
        )

        // Fresh UserInput downward drag starting at offset 0 passes through to ModalBottomSheet.
        assertEquals(
            Offset.Zero,
            barrier.onPostScroll(
                consumed = Offset.Zero,
                available = Offset(x = 0f, y = 64f),
                source = NestedScrollSource.UserInput,
            ),
        )
    }
}
