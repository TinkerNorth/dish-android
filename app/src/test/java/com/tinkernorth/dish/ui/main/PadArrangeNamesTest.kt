// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadControl
import org.junit.Assert.assertEquals
import org.junit.Test

// The arranger names the picked control and the style it shows; no two may read the same.
class PadArrangeNamesTest {
    @Test
    fun `every control has a name of its own`() {
        val names = PadControl.entries.map(::padControlNameRes)

        assertEquals(PadControl.entries.size, names.toSet().size)
    }

    @Test
    fun `every style has a name of its own`() {
        val names = GamepadSkin.entries.map(::padSkinNameRes)

        assertEquals(GamepadSkin.entries.size, names.toSet().size)
    }
}
