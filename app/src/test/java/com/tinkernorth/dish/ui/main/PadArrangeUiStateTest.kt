// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import org.junit.Assert.assertEquals
import org.junit.Test

// What the arranger's title bar says and offers, from what is picked.
class PadArrangeUiStateTest {
    private val nothingPicked = PadArrangeUiState(skin = GamepadSkin.Switch, arrangement = PadArrangement())

    private fun picked(
        hidden: Boolean = false,
        canGrow: Boolean = true,
        canShrink: Boolean = true,
    ) = nothingPicked.copy(
        selection =
            PadSelection(
                control = PadControl.RT,
                sizePercent = 130,
                hidden = hidden,
                canGrow = canGrow,
                canShrink = canShrink,
            ),
    )

    @Test
    fun `with nothing picked the title bar names the style and says how to start`() {
        assertEquals(PadArrangeSubtitle.Pick(GamepadSkin.Switch), nothingPicked.subtitle)
    }

    @Test
    fun `with nothing picked there is nothing to size or hide`() {
        assertEquals(PadArrangeActions(shown = false, canShrink = false, canGrow = false, showsAgain = false), nothingPicked.actions)
    }

    @Test
    fun `a picked control is named with the size it is drawn at`() {
        assertEquals(PadArrangeSubtitle.Sized(PadControl.RT, 130), picked().subtitle)
    }

    @Test
    fun `a picked hidden control is named as hidden, and its action shows it again`() {
        val hidden = picked(hidden = true)

        assertEquals(PadArrangeSubtitle.Hidden(PadControl.RT), hidden.subtitle)
        assertEquals(true, hidden.actions.showsAgain)
    }

    @Test
    fun `the size actions are offered only where the control can change`() {
        val atTheLargest = picked(canGrow = false).actions
        val atTheSmallest = picked(canShrink = false).actions

        assertEquals(PadArrangeActions(shown = true, canShrink = true, canGrow = false, showsAgain = false), atTheLargest)
        assertEquals(PadArrangeActions(shown = true, canShrink = false, canGrow = true, showsAgain = false), atTheSmallest)
    }
}
