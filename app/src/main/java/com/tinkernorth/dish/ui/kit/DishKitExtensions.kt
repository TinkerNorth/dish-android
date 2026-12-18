// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure draw-phase geometry transform produced by a live predictive-back gesture (K-5).
 */
@Immutable
data class DishPredictiveBackTransform(
    val scale: Float = 1f,
    val translationX: Float = 0f,
    val alpha: Float = 1f,
    val cornerRadiusDp: Float = 0f,
)

/**
 * One selectable option for [DishSegmentedChoice].
 */
@Immutable
data class DishSegmentOption<T>(
    val value: T,
    val label: String,
)

/**
 * Position of a [DishCard] inside a segmented-corner grouped section (e.g., Settings rows).
 * Keeps every row a separate fine-grained `LazyColumn` item while visually grouping adjacent rows.
 */
@Immutable
enum class DishCardGroupPosition {
    SINGLE,
    TOP,
    MIDDLE,
    BOTTOM,
}

/**
 * Pure immutable menu item displayed in a card's long-press / right-click [DropdownMenu].
 */
@Immutable
data class DishCardMenuItem(
    val id: String,
    val label: String,
    val group: Int = 0,
    val destructive: Boolean = false,
)

fun dishCardShapeFor(position: DishCardGroupPosition): Shape =
    when (position) {
        DishCardGroupPosition.SINGLE -> DishShape.card
        DishCardGroupPosition.TOP -> CardGroupTopShape
        DishCardGroupPosition.MIDDLE -> CardGroupMiddleShape
        DishCardGroupPosition.BOTTOM -> CardGroupBottomShape
    }

internal fun Modifier.secondaryClickPointer(onSecondaryClick: () -> Unit): Modifier =
    pointerInput(onSecondaryClick) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    onSecondaryClick()
                }
            }
        }
    }

@Composable
internal fun DishCardContextMenu(
    expanded: Boolean,
    items: List<DishCardMenuItem>,
    onDismiss: () -> Unit,
    onSelectItem: (String) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = DishTheme.colors.surfaceFloating,
        shape = DishShape.card,
    ) {
        var previousGroup: Int? = null
        for (item in items) {
            if (previousGroup != null && previousGroup != item.group) {
                HorizontalDivider(color = DishTheme.colors.outlineSubtle)
            }
            previousGroup = item.group
            DropdownMenuItem(
                text = {
                    Text(
                        text = item.label,
                        style = DishType.detail,
                        color = if (item.destructive) DishTheme.colors.error else DishTheme.colors.onSurface,
                    )
                },
                onClick = { dispatchCardMenuItem(item.id, onDismiss, onSelectItem) },
            )
        }
    }
}

private fun dispatchCardMenuItem(
    itemId: String,
    dismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    dismiss()
    onSelect(itemId)
}

private val CARD_OUTER_RADIUS = 12.dp
private val CARD_GROUP_INNER_RADIUS = 4.dp
private val CardGroupTopShape =
    RoundedCornerShape(
        topStart = CARD_OUTER_RADIUS,
        topEnd = CARD_OUTER_RADIUS,
        bottomStart = CARD_GROUP_INNER_RADIUS,
        bottomEnd = CARD_GROUP_INNER_RADIUS,
    )
private val CardGroupMiddleShape = RoundedCornerShape(CARD_GROUP_INNER_RADIUS)
private val CardGroupBottomShape =
    RoundedCornerShape(
        topStart = CARD_GROUP_INNER_RADIUS,
        topEnd = CARD_GROUP_INNER_RADIUS,
        bottomStart = CARD_OUTER_RADIUS,
        bottomEnd = CARD_OUTER_RADIUS,
    )
