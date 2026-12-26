// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import androidx.compose.ui.input.key.Key
import com.tinkernorth.dish.ui.kit.TvPinPickerKeyAction
import com.tinkernorth.dish.ui.kit.TvPinPickerState
import com.tinkernorth.dish.ui.kit.reduceTvPinPickerKey
import com.tinkernorth.dish.ui.kit.tvPinKeyActionFor
import com.tinkernorth.dish.ui.kit.tvPinNeighbourAbove
import com.tinkernorth.dish.ui.kit.tvPinNeighbourBelow
import com.tinkernorth.dish.ui.screens.shouldOpenTvDrawerOnLeft
import com.tinkernorth.dish.ui.tv.TvHomeFocusTarget
import com.tinkernorth.dish.ui.tv.TvLaneActionKind
import com.tinkernorth.dish.ui.tv.TvLaneFocusSpec
import com.tinkernorth.dish.ui.tv.TvLaneTileSpec
import com.tinkernorth.dish.ui.tv.reconcileTvHomeFocus
import com.tinkernorth.dish.ui.tv.reconcileTvMenuFocus
import com.tinkernorth.dish.ui.tv.tvHomeStart
import com.tinkernorth.dish.ui.tv.tvLaneOrder
import com.tinkernorth.dish.ui.tv.tvLaneStart
import com.tinkernorth.dish.ui.tv.tvScrolledOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvHomeFocusAndPinPickerTest {
    private fun tile(
        id: String,
        name: String = id,
        enabled: Boolean = true,
        allApps: Boolean = false,
    ): TvLaneTileSpec = TvLaneTileSpec(id = id, name = name, isAllApps = allApps, enabled = enabled)

    @Test
    fun `tvLaneOrder walks header then tiles including disabled then bar action`() {
        val lane =
            TvLaneFocusSpec(
                id = "pc-1",
                tiles = listOf(tile("desktop", "Desktop", enabled = false), tile("bp", "Steam Big Picture", enabled = false)),
                hasFix = true,
            )
        assertEquals(
            listOf(
                TvHomeFocusTarget.LaneHeader("pc-1"),
                TvHomeFocusTarget.LaneTile("pc-1", 0, "desktop"),
                TvHomeFocusTarget.LaneTile("pc-1", 1, "bp"),
                TvHomeFocusTarget.LaneAction("pc-1", TvLaneActionKind.FIX),
            ),
            tvLaneOrder(lane),
        )
    }

    @Test
    fun `tvLaneStart prefers first enabled tile then fix then header`() {
        val playable =
            TvLaneFocusSpec(
                id = "pc-1",
                tiles = listOf(tile("desktop", "Desktop"), tile("bp", "Steam Big Picture")),
                hasFix = false,
                hasStop = true,
            )
        assertEquals(TvHomeFocusTarget.LaneTile("pc-1", 0, "desktop"), tvLaneStart(playable))

        val needsFix =
            TvLaneFocusSpec(
                id = "pc-2",
                tiles = listOf(tile("desktop", "Desktop", enabled = false)),
                hasFix = true,
            )
        assertEquals(TvHomeFocusTarget.LaneAction("pc-2", TvLaneActionKind.FIX), tvLaneStart(needsFix))

        val offline =
            TvLaneFocusSpec(
                id = "pc-3",
                tiles = listOf(tile("desktop", "Desktop", enabled = false)),
                hasFix = false,
            )
        assertEquals(TvHomeFocusTarget.LaneHeader("pc-3"), tvLaneStart(offline))
    }

    @Test
    fun `tvHomeStart prioritizes primer then first playable lane then first fix then first header then empty A0`() {
        val offline = TvLaneFocusSpec("pc-off", listOf(tile("desktop", enabled = false)), hasFix = false)
        val needsFix = TvLaneFocusSpec("pc-fix", emptyList(), hasFix = true)
        val ready = TvLaneFocusSpec("pc-ok", listOf(tile("desktop", enabled = true)), hasFix = false)

        assertEquals(TvHomeFocusTarget.Primer, tvHomeStart(listOf(ready), primerVisible = true))
        assertEquals(TvHomeFocusTarget.Primer, tvHomeStart(emptyList(), primerVisible = true))
        assertEquals(TvHomeFocusTarget.EmptyAction, tvHomeStart(emptyList(), primerVisible = false))
        assertEquals(TvHomeFocusTarget.LaneTile("pc-ok", 0, "desktop"), tvHomeStart(listOf(offline, needsFix, ready)))
        assertEquals(TvHomeFocusTarget.LaneAction("pc-fix", TvLaneActionKind.FIX), tvHomeStart(listOf(offline, needsFix)))
        assertEquals(TvHomeFocusTarget.LaneHeader("pc-off"), tvHomeStart(listOf(offline)))
    }

    @Test
    fun `reconcileTvHomeFocus retains Stop focus across updates regardless of locale`() {
        val activeLane =
            TvLaneFocusSpec(
                id = "pc-1",
                tiles = listOf(tile("desktop", "Desktop"), tile("bp", "Steam Big Picture")),
                hasFix = false,
                hasStop = true,
            )
        val stopTarget = TvHomeFocusTarget.LaneAction("pc-1", TvLaneActionKind.STOP)
        assertTrue(stopTarget in tvLaneOrder(activeLane))
        assertEquals(
            stopTarget,
            reconcileTvHomeFocus(
                before = listOf(activeLane),
                after = listOf(activeLane),
                current = stopTarget,
                userPressedKey = true,
            ),
        )
        // Once Stop disappears, focus returns to the lane's start tile.
        assertEquals(
            TvHomeFocusTarget.LaneTile("pc-1", 0, "desktop"),
            reconcileTvHomeFocus(
                before = listOf(activeLane),
                after = listOf(activeLane.copy(hasStop = false)),
                current = stopTarget,
                userPressedKey = true,
            ),
        )
    }

    @Test
    fun `reconcileTvHomeFocus re-evaluates before first key and holds position by identity after key`() {
        val offline = TvLaneFocusSpec("pc-1", emptyList(), hasFix = false)
        val online = TvLaneFocusSpec("pc-1", listOf(tile("desktop", "Desktop"), tile("bp", "Steam Big Picture")), hasFix = false)
        val reordered = TvLaneFocusSpec("pc-1", listOf(tile("bp", "Steam Big Picture"), tile("desktop", "Desktop")), hasFix = false)

        // Before user presses any key, when PC finishes answering, focus moves to first tile.
        assertEquals(
            TvHomeFocusTarget.LaneTile("pc-1", 0, "desktop"),
            reconcileTvHomeFocus(
                before = listOf(offline),
                after = listOf(online),
                current = TvHomeFocusTarget.LaneHeader("pc-1"),
                userPressedKey = false,
            ),
        )

        // After user pressed a key and landed on Steam Big Picture, focus follows it if its index shifts.
        assertEquals(
            TvHomeFocusTarget.LaneTile("pc-1", 0, "bp"),
            reconcileTvHomeFocus(
                before = listOf(online),
                after = listOf(reordered),
                current = TvHomeFocusTarget.LaneTile("pc-1", 1, "bp"),
                userPressedKey = true,
            ),
        )

        // If the focused tile disappears (e.g. PC goes offline with no apps), stay in the same lane's start.
        assertEquals(
            TvHomeFocusTarget.LaneHeader("pc-1"),
            reconcileTvHomeFocus(
                before = listOf(online),
                after = listOf(offline),
                current = TvHomeFocusTarget.LaneTile("pc-1", 1, "bp"),
                userPressedKey = true,
            ),
        )

        // If the whole lane is forgotten, fall back to tvHomeStart.
        assertEquals(
            TvHomeFocusTarget.EmptyAction,
            reconcileTvHomeFocus(
                before = listOf(online),
                after = emptyList(),
                current = TvHomeFocusTarget.LaneTile("pc-1", 0, "desktop"),
                userPressedKey = true,
            ),
        )
    }

    @Test
    fun `reconcileTvMenuFocus keeps existing row or moves to next remaining or previous when last`() {
        val before = listOf("Sound here", "Picture", "Close app")
        assertEquals("Picture", reconcileTvMenuFocus(before, listOf("Picture", "Close app"), "Picture"))
        assertEquals("Picture", reconcileTvMenuFocus(before, listOf("Picture", "Close app"), "Sound here"))
        assertEquals("Picture", reconcileTvMenuFocus(before, listOf("Sound here", "Picture"), "Close app"))
        assertNull(reconcileTvMenuFocus(before, emptyList(), "Picture"))
    }

    @Test
    fun `tvScrolledOffset keeps lane whole with minimal scroll and top-aligns tall lanes`() {
        assertEquals(0, tvScrolledOffset(top = 48, bottom = 346, room = 486))
        assertEquals(172, tvScrolledOffset(top = 360, bottom = 658, room = 486))
        assertEquals(100, tvScrolledOffset(top = 100, bottom = 700, room = 486))
    }

    @Test
    fun `TV PIN picker starts empty, wraps 9 and 0, never submits empty, and handles Right past cell 3`() {
        var state = TvPinPickerState()
        assertFalse(state.isComplete)
        assertEquals(9, tvPinNeighbourAbove(null))
        assertEquals(0, tvPinNeighbourBelow(null))
        assertEquals(9, tvPinNeighbourAbove(0))
        assertEquals(0, tvPinNeighbourBelow(9))
        assertEquals(3, tvPinNeighbourAbove(4))
        assertEquals(5, tvPinNeighbourBelow(4))

        // Stray Select on an empty cell does nothing.
        val straySelect = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Select)
        assertTrue(straySelect.consumed)
        assertNull(straySelect.submitPin)
        assertEquals(0, straySelect.state.activeCell)
        assertNull(straySelect.state.digits[0])

        // Down on empty gives 0; Up on 0 wraps to 9; Down on 9 wraps to 0.
        state = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Down).state
        assertEquals(0, state.digits[0])
        state = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Up).state
        assertEquals(9, state.digits[0])
        state = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Down).state
        assertEquals(0, state.digits[0])

        // Select on filled cell 0 advances to cell 1.
        state = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Select).state
        assertEquals(1, state.activeCell)

        // Digit keys fill and advance; 4th digit submits complete PIN.
        val d1 = reduceTvPinPickerKey(state, TvPinPickerKeyAction.Digit(4))
        assertEquals(2, d1.state.activeCell)
        val d2 = reduceTvPinPickerKey(d1.state, TvPinPickerKeyAction.Digit(8))
        assertEquals(3, d2.state.activeCell)
        val d3 = reduceTvPinPickerKey(d2.state, TvPinPickerKeyAction.Digit(2))
        assertEquals("0482", d3.submitPin)

        // Right from cell 3 moves focus out to Try again / Cancel.
        val pastEnd = reduceTvPinPickerKey(d2.state, TvPinPickerKeyAction.Right)
        assertTrue(pastEnd.moveFocusPastEnd)
        assertEquals(3, pastEnd.state.activeCell)

        // Select on filled cell 3 when cell 1 is empty jumps back to first empty cell (1) instead of submitting.
        val gapState = TvPinPickerState(digits = listOf(1, null, 3, 4), activeCell = 3)
        val gapOutcome = reduceTvPinPickerKey(gapState, TvPinPickerKeyAction.Select)
        assertNull(gapOutcome.submitPin)
        assertEquals(1, gapOutcome.state.activeCell)

        // Backspace and Delete map cleanly and clear the active cell, or step left and clear when empty.
        assertEquals(TvPinPickerKeyAction.Backspace, tvPinKeyActionFor(Key.Backspace))
        assertEquals(TvPinPickerKeyAction.Backspace, tvPinKeyActionFor(Key.Delete))
        val clearedCurrent =
            reduceTvPinPickerKey(
                TvPinPickerState(digits = listOf(4, 2, null, null), activeCell = 1),
                TvPinPickerKeyAction.Backspace,
            )
        assertEquals(listOf(4, null, null, null), clearedCurrent.state.digits)
        assertEquals(1, clearedCurrent.state.activeCell)
        val steppedBack = reduceTvPinPickerKey(clearedCurrent.state, TvPinPickerKeyAction.Backspace)
        assertEquals(listOf(null, null, null, null), steppedBack.state.digits)
        assertEquals(0, steppedBack.state.activeCell)
        val atZero = reduceTvPinPickerKey(steppedBack.state, TvPinPickerKeyAction.Backspace)
        assertEquals(0, atZero.state.activeCell)
    }

    @Test
    fun `shouldOpenTvDrawerOnLeft blocks drawer while drawer is already open or editing text`() {
        assertTrue(shouldOpenTvDrawerOnLeft(drawerExpanded = false, textFieldFocused = false))
        assertFalse(shouldOpenTvDrawerOnLeft(drawerExpanded = true, textFieldFocused = false))
        assertFalse(shouldOpenTvDrawerOnLeft(drawerExpanded = false, textFieldFocused = true))
        assertFalse(shouldOpenTvDrawerOnLeft(drawerExpanded = true, textFieldFocused = true))
    }
}
