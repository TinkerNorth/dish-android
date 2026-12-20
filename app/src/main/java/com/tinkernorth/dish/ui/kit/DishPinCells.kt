// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Four discrete PIN cells backed by one input field (D-68).
 * Uses `outlineStrong` (>= 3:1 contrast) on resting cells, highlights the active cell in `primary`,
 * and invokes [onComplete] automatically once digit 4 lands.
 */
@Composable
fun DishPinCells(
    value: String,
    onValueChange: (String) -> Unit,
    onComplete: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
) {
    val sanitized = sanitizePinDigits(value)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current
    val primaryColor = DishTheme.colors.primary
    val cursorBrush = remember(primaryColor) { SolidColor(primaryColor) }
    BasicTextField(
        value = sanitized,
        onValueChange = { incoming ->
            dispatchPinInput(incoming, sanitized, onValueChange, onComplete, haptics::dishConfirm)
        },
        enabled = enabled,
        singleLine = true,
        cursorBrush = cursorBrush,
        keyboardOptions = PinKeyboardOptions,
        keyboardActions =
            KeyboardActions(
                onDone = {
                    completePinOnImeDone(
                        digits = sanitized,
                        onComplete = onComplete,
                        dismissKeyboard = {
                            dismissPinKeyboard(focusManager::clearFocus, keyboard)
                        },
                    )
                },
            ),
        modifier = modifier,
        decorationBox = { PinCellRow(digits = sanitized, isError = isError) },
    )
}

@Composable
private fun PinCellRow(
    digits: String,
    isError: Boolean,
) {
    val colors = DishTheme.colors
    val activeIndex = digits.length.coerceAtMost(PIN_CELL_COUNT - 1)
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
        for (i in 0 until PIN_CELL_COUNT) {
            val ch = digits.getOrNull(i)?.toString().orEmpty()
            val isFocusedCell = i == activeIndex && digits.length < PIN_CELL_COUNT
            val borderColor =
                when {
                    isError -> colors.error
                    isFocusedCell -> colors.primary
                    else -> colors.outlineStrong
                }
            val borderWidth = if (isFocusedCell || isError) 2.dp else 1.dp
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .widthIn(min = DishSize.target)
                        .height(PIN_CELL_HEIGHT)
                        .drawDishSurface(
                            shape = DishShape.control,
                            fillColor = colors.surfaceDim,
                            borderColor = borderColor,
                            borderWidth = borderWidth,
                        ),
            ) {
                DishText(
                    text = ch,
                    style = DishType.numeric,
                    color = colors.onSurface,
                )
            }
        }
    }
}

private fun dispatchPinInput(
    incoming: String,
    previous: String,
    onValueChange: (String) -> Unit,
    onComplete: (String) -> Unit,
    onConfirmHaptic: () -> Unit,
) {
    val cleaned = sanitizePinDigits(incoming)
    onValueChange(cleaned)
    if (cleaned.length == PIN_CELL_COUNT && cleaned != previous) {
        onConfirmHaptic()
        onComplete(cleaned)
    }
}

private fun completePinOnImeDone(
    digits: String,
    onComplete: (String) -> Unit,
    dismissKeyboard: () -> Unit,
) {
    if (digits.length == PIN_CELL_COUNT) {
        onComplete(digits)
    }
    dismissKeyboard()
}

private fun dismissPinKeyboard(
    clearFocus: () -> Unit,
    keyboard: SoftwareKeyboardController?,
) {
    clearFocus()
    keyboard?.hide()
}

internal fun sanitizePinDigits(raw: String): String = raw.filter(Char::isDigit).take(PIN_CELL_COUNT)

private val PinKeyboardOptions =
    KeyboardOptions(
        keyboardType = KeyboardType.NumberPassword,
        imeAction = ImeAction.Done,
    )

private val PIN_CELL_HEIGHT = 56.dp
private const val PIN_CELL_COUNT = 4
