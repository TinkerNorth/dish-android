// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DishDispatchersAndClockTest {
    @Test
    fun `DishDispatchers carries io, main, and default dispatchers and ZeroElapsedClock returns 0`() {
        val bundle = DishDispatchers(io = Dispatchers.IO, main = Dispatchers.Unconfined, default = Dispatchers.Default)
        assertSame(Dispatchers.IO, bundle.io)
        assertSame(Dispatchers.Unconfined, bundle.main)
        assertSame(Dispatchers.Default, bundle.default)
        assertEquals(0L, ZeroElapsedClock().elapsedRealtimeMs())
    }
}
