// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.StreamingService
import org.junit.Assert.assertEquals
import org.junit.Test

class TileActionLookTest {
    @Test
    fun `the tile's Stop wears the stop glyph, not the close Android's own menu already shows`() {
        assertEquals(R.drawable.ic_stop, tileActionLookFor(TileAction.STOP).iconRes)
    }

    @Test
    fun `the tile's Stop ends every stream`() {
        assertEquals(StreamingService.ACTION_STOP_ALL, tileActionLookFor(TileAction.STOP).serviceAction)
    }
}
