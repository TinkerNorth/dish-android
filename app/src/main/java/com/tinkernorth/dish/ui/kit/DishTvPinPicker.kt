// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

const val TV_PIN_LENGTH: Int = 4

/**
 * Pure immutable state for the 4-cell TV remote PIN picker (`docs/components/pin-cells.md#on-a-tv-d-92`).
 * Unlike Leanback's deprecated `PinPicker` (which starts every column at `0` and stops at ends),
 * Dish's cells start empty (`null`), wrap `9 -> 0` and `0 -> 9`, and show muted neighbour digits
 * above and below the focused cell instead of arrows.
 */
@Immutable
data class TvPinPickerState(
    val digits: List<Int?> = List(TV_PIN_LENGTH) { null },
    val activeCell: Int = 0,
) {
    init {
        require(digits.size == TV_PIN_LENGTH) { "PIN picker expects $TV_PIN_LENGTH cells" }
    }

    val isComplete: Boolean get() = digits.all { it != null }

    val pinString: String?
        get() = if (isComplete) digits.joinToString(separator = "") { it.toString() } else null

    fun firstEmptyIndex(): Int? = digits.indexOfFirst { it == null }.takeIf { it >= 0 }
}

sealed interface TvPinPickerKeyAction {
    data object Up : TvPinPickerKeyAction

    data object Down : TvPinPickerKeyAction

    data object Left : TvPinPickerKeyAction

    data object Right : TvPinPickerKeyAction

    data object Select : TvPinPickerKeyAction

    data object Backspace : TvPinPickerKeyAction

    data class Digit(
        val value: Int,
    ) : TvPinPickerKeyAction
}

data class TvPinPickerKeyOutcome(
    val state: TvPinPickerState,
    val consumed: Boolean,
    val submitPin: String? = null,
    val moveFocusPastEnd: Boolean = false,
)

/** Returns the neighbour digit shown above a focused cell: `9` above empty, else `(d + 9) % 10`. */
fun tvPinNeighbourAbove(digit: Int?): Int = if (digit == null) 9 else (digit + 9) % 10

/** Returns the neighbour digit shown below a focused cell: `0` below empty, else `(d + 1) % 10`. */
fun tvPinNeighbourBelow(digit: Int?): Int = if (digit == null) 0 else (digit + 1) % 10

/**
 * Pure key reducer for [DishTvPinPicker] matching every rule in `pin-cells.md#on-a-tv-d-92`:
 * - Down: next larger digit (empty -> 0, 9 -> 0 wrap).
 * - Up: next smaller digit (empty -> 9, 0 -> 9 wrap).
 * - Left: previous cell (stays on cell 0).
 * - Right: next cell, or [TvPinPickerKeyOutcome.moveFocusPastEnd] from cell 3.
 * - Select: on empty cell does nothing; on filled cell 0..2 advances right; on cell 3 submits if
 *   all 4 are filled, else jumps to the first empty cell.
 * - Digit 0..9: writes the digit into the active cell and advances/submits like Select.
 */
fun reduceTvPinPickerKey(
    state: TvPinPickerState,
    action: TvPinPickerKeyAction,
): TvPinPickerKeyOutcome {
    val idx = state.activeCell.coerceIn(0, TV_PIN_LENGTH - 1)
    val current = state.digits[idx]
    return when (action) {
        TvPinPickerKeyAction.Down -> {
            val nextDigit = tvPinNeighbourBelow(current)
            TvPinPickerKeyOutcome(
                state = state.copy(digits = state.digits.mapIndexed { i, d -> if (i == idx) nextDigit else d }),
                consumed = true,
            )
        }
        TvPinPickerKeyAction.Up -> {
            val nextDigit = tvPinNeighbourAbove(current)
            TvPinPickerKeyOutcome(
                state = state.copy(digits = state.digits.mapIndexed { i, d -> if (i == idx) nextDigit else d }),
                consumed = true,
            )
        }
        TvPinPickerKeyAction.Left ->
            TvPinPickerKeyOutcome(
                state = state.copy(activeCell = (idx - 1).coerceAtLeast(0)),
                consumed = true,
            )
        TvPinPickerKeyAction.Right ->
            if (idx < TV_PIN_LENGTH - 1) {
                TvPinPickerKeyOutcome(state = state.copy(activeCell = idx + 1), consumed = true)
            } else {
                TvPinPickerKeyOutcome(state = state, consumed = true, moveFocusPastEnd = true)
            }
        TvPinPickerKeyAction.Select -> advanceOrSubmitFrom(state, idx)
        TvPinPickerKeyAction.Backspace -> backspacePinCell(state, idx, current)
        is TvPinPickerKeyAction.Digit -> {
            val digit = action.value.coerceIn(0, 9)
            val updated = state.copy(digits = state.digits.mapIndexed { i, d -> if (i == idx) digit else d })
            advanceOrSubmitFrom(updated, idx)
        }
    }
}

private fun backspacePinCell(
    state: TvPinPickerState,
    idx: Int,
    current: Int?,
): TvPinPickerKeyOutcome =
    when {
        current != null ->
            TvPinPickerKeyOutcome(
                state = state.copy(digits = state.digits.mapIndexed { i, d -> if (i == idx) null else d }),
                consumed = true,
            )
        idx > 0 -> {
            val prev = idx - 1
            TvPinPickerKeyOutcome(
                state = state.copy(digits = state.digits.mapIndexed { i, d -> if (i == prev) null else d }, activeCell = prev),
                consumed = true,
            )
        }
        else -> TvPinPickerKeyOutcome(state = state, consumed = true)
    }

private fun advanceOrSubmitFrom(
    state: TvPinPickerState,
    idx: Int,
): TvPinPickerKeyOutcome {
    if (state.digits[idx] == null) {
        return TvPinPickerKeyOutcome(state = state, consumed = true)
    }
    if (idx < TV_PIN_LENGTH - 1) {
        return TvPinPickerKeyOutcome(state = state.copy(activeCell = idx + 1), consumed = true)
    }
    val pin = state.pinString
    if (pin != null) {
        return TvPinPickerKeyOutcome(state = state, consumed = true, submitPin = pin)
    }
    val firstEmpty = state.firstEmptyIndex() ?: 0
    return TvPinPickerKeyOutcome(state = state.copy(activeCell = firstEmpty), consumed = true)
}

/** Stable wrapper for the 4 TV PIN picker cell focus requesters (Compose stability gate). */
@Immutable
class TvPinFocusRequesters(
    val cells: List<FocusRequester> = List(TV_PIN_LENGTH) { FocusRequester() },
) {
    init {
        require(cells.size == TV_PIN_LENGTH) { "PIN picker expects $TV_PIN_LENGTH focus requesters" }
    }

    operator fun get(index: Int): FocusRequester = cells[index]
}

/**
 * TV remote 4-column PIN picker (`pin-cells.md#on-a-tv-d-92`).
 * Never opens an on-screen keyboard. Opens focus directly on cell 0 (via [cellFocusRequesters]).
 */
@Composable
fun DishTvPinPicker(
    state: TvPinPickerState,
    onStateChange: (TvPinPickerState) -> Unit,
    onSubmit: (String) -> Unit,
    onMoveFocusPastEnd: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    autoFocusOnOpen: Boolean = true,
    cellFocusRequesters: TvPinFocusRequesters = remember { TvPinFocusRequesters() },
) {
    LaunchedEffect(autoFocusOnOpen, enabled) {
        if (autoFocusOnOpen && enabled) {
            cellFocusRequesters[0].requestFocusQuietly()
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        for (index in 0 until TV_PIN_LENGTH) {
            TvPinCellColumn(
                index = index,
                state = state,
                enabled = enabled,
                isError = isError,
                focusRequester = cellFocusRequesters[index],
                allFocusRequesters = cellFocusRequesters,
                onStateChange = onStateChange,
                onSubmit = onSubmit,
                onMoveFocusPastEnd = onMoveFocusPastEnd,
            )
        }
    }
}

@Composable
private fun TvPinCellColumn(
    index: Int,
    state: TvPinPickerState,
    enabled: Boolean,
    isError: Boolean,
    focusRequester: FocusRequester,
    allFocusRequesters: TvPinFocusRequesters,
    onStateChange: (TvPinPickerState) -> Unit,
    onSubmit: (String) -> Unit,
    onMoveFocusPastEnd: () -> Unit,
) {
    val colors = DishTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val digit = state.digits[index]
    val borderColor =
        when {
            isError -> colors.error
            isFocused -> colors.primary
            else -> colors.outlineStrong
        }
    val cellLabel = stringResource(id = CELL_LABEL_RES[index])
    val valueSpoken = digit?.toString() ?: stringResource(id = R.string.tv_pin_digit_empty)

    val keyHandler =
        remember(index, state, enabled, allFocusRequesters, onStateChange, onSubmit, onMoveFocusPastEnd) {
            TvPinCellKeyHandler(
                index = index,
                state = state,
                enabled = enabled,
                allFocusRequesters = allFocusRequesters,
                onStateChange = onStateChange,
                onSubmit = onSubmit,
                onMoveFocusPastEnd = onMoveFocusPastEnd,
            )
        }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
    ) {
        DishText(
            text = if (isFocused) tvPinNeighbourAbove(digit).toString() else " ",
            style = DishType.detail,
            color = colors.muted,
            modifier = Modifier.clearAndSetSemantics {},
        )
        TvPinCellBox(
            digit = digit,
            enabled = enabled,
            isFocused = isFocused,
            isError = isError,
            borderColor = borderColor,
            cellLabel = cellLabel,
            valueSpoken = valueSpoken,
            focusRequester = focusRequester,
            interactionSource = interactionSource,
            onFocusChanged = keyHandler::handleFocus,
            onKeyEvent = keyHandler::handle,
        )
        DishText(
            text = if (isFocused) tvPinNeighbourBelow(digit).toString() else " ",
            style = DishType.detail,
            color = colors.muted,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun TvPinCellBox(
    digit: Int?,
    enabled: Boolean,
    isFocused: Boolean,
    isError: Boolean,
    borderColor: Color,
    cellLabel: String,
    valueSpoken: String,
    focusRequester: FocusRequester,
    interactionSource: MutableInteractionSource,
    onFocusChanged: (FocusState) -> Unit,
    onKeyEvent: (KeyEvent) -> Boolean,
) {
    val colors = DishTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .width(TV_PIN_CELL_WIDTH)
                .height(TV_PIN_CELL_HEIGHT)
                .focusRequester(focusRequester)
                .onFocusChanged(onFocusChanged)
                .onPreviewKeyEvent(onKeyEvent)
                .dishTvFocusVisual(
                    interactionSource = interactionSource,
                    cornerRadius = TV_PIN_CELL_RADIUS,
                    scaleOnFocus = false,
                ).focusable(enabled = enabled, interactionSource = interactionSource)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.surfaceDim,
                    borderColor = borderColor,
                    borderWidth = if (isFocused || isError) 2.dp else 1.dp,
                ).clearAndSetSemantics {
                    contentDescription = cellLabel
                    stateDescription = valueSpoken
                }.padding(horizontal = DishSpace.s2),
    ) {
        DishText(
            text = digit?.toString().orEmpty(),
            style = DishType.numeric,
            color = if (enabled) colors.onSurface else colors.disabled,
        )
    }
}

private class TvPinCellKeyHandler(
    private val index: Int,
    private val state: TvPinPickerState,
    private val enabled: Boolean,
    private val allFocusRequesters: TvPinFocusRequesters,
    private val onStateChange: (TvPinPickerState) -> Unit,
    private val onSubmit: (String) -> Unit,
    private val onMoveFocusPastEnd: () -> Unit,
) {
    fun handleFocus(focus: FocusState) {
        if (focus.isFocused && state.activeCell != index) {
            onStateChange(state.copy(activeCell = index))
        }
    }

    fun handle(event: KeyEvent): Boolean {
        if (!enabled || event.type != KeyEventType.KeyDown) return false
        val action = tvPinKeyActionFor(event.key) ?: return false
        val current = if (state.activeCell == index) state else state.copy(activeCell = index)
        val outcome = reduceTvPinPickerKey(current, action)
        if (!outcome.consumed) return false
        onStateChange(outcome.state)
        if (outcome.moveFocusPastEnd) {
            onMoveFocusPastEnd()
        } else if (outcome.state.activeCell != index) {
            allFocusRequesters[outcome.state.activeCell].requestFocusQuietly()
        }
        outcome.submitPin?.let(onSubmit)
        return true
    }
}

internal fun tvPinKeyActionFor(key: Key): TvPinPickerKeyAction? =
    when (key) {
        Key.DirectionUp -> TvPinPickerKeyAction.Up
        Key.DirectionDown -> TvPinPickerKeyAction.Down
        Key.DirectionLeft -> TvPinPickerKeyAction.Left
        Key.DirectionRight -> TvPinPickerKeyAction.Right
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> TvPinPickerKeyAction.Select
        Key.Backspace, Key.Delete -> TvPinPickerKeyAction.Backspace
        Key.Zero, Key.NumPad0 -> TvPinPickerKeyAction.Digit(0)
        Key.One, Key.NumPad1 -> TvPinPickerKeyAction.Digit(1)
        Key.Two, Key.NumPad2 -> TvPinPickerKeyAction.Digit(2)
        Key.Three, Key.NumPad3 -> TvPinPickerKeyAction.Digit(3)
        Key.Four, Key.NumPad4 -> TvPinPickerKeyAction.Digit(4)
        Key.Five, Key.NumPad5 -> TvPinPickerKeyAction.Digit(5)
        Key.Six, Key.NumPad6 -> TvPinPickerKeyAction.Digit(6)
        Key.Seven, Key.NumPad7 -> TvPinPickerKeyAction.Digit(7)
        Key.Eight, Key.NumPad8 -> TvPinPickerKeyAction.Digit(8)
        Key.Nine, Key.NumPad9 -> TvPinPickerKeyAction.Digit(9)
        else -> null
    }

private val CELL_LABEL_RES =
    intArrayOf(
        R.string.tv_pin_digit_1,
        R.string.tv_pin_digit_2,
        R.string.tv_pin_digit_3,
        R.string.tv_pin_digit_4,
    )

private val TV_PIN_CELL_WIDTH = 56.dp
private val TV_PIN_CELL_HEIGHT = 60.dp
private val TV_PIN_CELL_RADIUS = 10.dp
