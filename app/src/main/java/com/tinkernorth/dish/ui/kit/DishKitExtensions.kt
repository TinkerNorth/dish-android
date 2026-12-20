// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

/**
 * Zero-coroutine secondary-click (mouse right-click) handler backed directly by
 * [PointerInputModifierNode] on [PointerEventPass.Main]. Updates [onSecondaryClick] in place
 * without restarting coroutines and performs [HapticFeedbackType.LongPress] before dispatch.
 */
fun Modifier.dishSecondaryClick(onSecondaryClick: () -> Unit): Modifier = this.then(DishSecondaryClickElement(onSecondaryClick))

/**
 * Long-press-only modifier for cards with `onClick == null && onLongClick != null` so no bogus
 * `onClick = {}` action is registered in semantics and zero coroutines run while idle.
 */
internal fun Modifier.dishLongPressOnly(
    onLongClick: () -> Unit,
    onLongClickLabel: String? = null,
): Modifier = this.then(DishLongPressOnlyElement(onLongClick = onLongClick, onLongClickLabel = onLongClickLabel))

@Composable
internal fun DishCardContextMenu(
    expanded: Boolean,
    items: DishList<DishCardMenuItem>,
    onDismiss: () -> Unit,
    onSelectItem: (String) -> Unit,
) {
    if (!expanded || items.isEmpty()) return
    val colors = DishTheme.colors
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceFloating,
        shape = DishShape.card,
    ) {
        var previousGroup: Int? = null
        for (item in items) {
            if (previousGroup != null && previousGroup != item.group) {
                DishDivider(color = colors.outlineSubtle)
            }
            previousGroup = item.group
            DropdownMenuItem(
                text = {
                    DishText(
                        text = item.label,
                        style = DishType.detail,
                        color = if (item.destructive) colors.error else colors.onSurface,
                    )
                },
                onClick = { dispatchCardMenuItem(item.id, onDismiss, onSelectItem) },
            )
        }
    }
}

private data class DishSecondaryClickElement(
    val onSecondaryClick: () -> Unit,
) : ModifierNodeElement<DishSecondaryClickNode>() {
    override fun create(): DishSecondaryClickNode = DishSecondaryClickNode(onSecondaryClick)

    override fun update(node: DishSecondaryClickNode) {
        node.onSecondaryClick = onSecondaryClick
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishSecondaryClick"
    }
}

private class DishSecondaryClickNode(
    var onSecondaryClick: () -> Unit,
) : Modifier.Node(),
    PointerInputModifierNode,
    CompositionLocalConsumerModifierNode {
    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        val isSecondaryPress =
            pass == PointerEventPass.Main &&
                pointerEvent.type == PointerEventType.Press &&
                pointerEvent.buttons.isSecondaryPressed &&
                pointerEvent.changes.any { !it.isConsumed }
        if (!isSecondaryPress) return
        pointerEvent.changes.forEach(PointerInputChange::consume)
        currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.LongPress)
        onSecondaryClick()
    }

    override fun onCancelPointerInput() = Unit
}

private data class DishLongPressOnlyElement(
    val onLongClick: () -> Unit,
    val onLongClickLabel: String?,
) : ModifierNodeElement<DishLongPressOnlyNode>() {
    override fun create(): DishLongPressOnlyNode =
        DishLongPressOnlyNode(
            onLongClick = onLongClick,
            onLongClickLabel = onLongClickLabel,
        )

    override fun update(node: DishLongPressOnlyNode) {
        node.updateParams(onLongClick = onLongClick, onLongClickLabel = onLongClickLabel)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishLongPressOnly"
        properties["onLongClickLabel"] = onLongClickLabel
    }
}

private class DishLongPressOnlyNode(
    private var onLongClick: () -> Unit,
    private var onLongClickLabel: String?,
) : Modifier.Node(),
    PointerInputModifierNode,
    CompositionLocalConsumerModifierNode,
    SemanticsModifierNode {
    private var longPressJob: Job? = null
    private var downPosition: Offset = Offset.Zero
    private var consumeUntilAllUp: Boolean = false

    fun updateParams(
        onLongClick: () -> Unit,
        onLongClickLabel: String?,
    ) {
        val labelChanged = this.onLongClickLabel != onLongClickLabel
        this.onLongClick = onLongClick
        this.onLongClickLabel = onLongClickLabel
        if (labelChanged) invalidateSemantics()
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        onLongClick(label = onLongClickLabel, action = ::invokeLongClickForSemantics)
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass != PointerEventPass.Main) return
        if (consumeUntilAllUp) {
            pointerEvent.changes.forEach(PointerInputChange::consume)
            if (pointerEvent.changes.none { it.pressed }) {
                consumeUntilAllUp = false
            }
            return
        }
        when (pointerEvent.type) {
            PointerEventType.Press -> handlePress(pointerEvent)
            PointerEventType.Move -> handleMove(pointerEvent)
            PointerEventType.Release -> cancelPending()
            else -> Unit
        }
    }

    override fun onCancelPointerInput() {
        consumeUntilAllUp = false
        cancelPending()
    }

    override fun onDetach() {
        consumeUntilAllUp = false
        cancelPending()
    }

    private fun handlePress(pointerEvent: PointerEvent) {
        val change = pointerEvent.changes.firstOrNull()
        val eligible =
            change != null &&
                !change.isConsumed &&
                !pointerEvent.buttons.isSecondaryPressed
        if (!eligible) return
        cancelPending()
        downPosition = change.position
        val timeoutMs = currentValueOf(LocalViewConfiguration).longPressTimeoutMillis
        longPressJob =
            coroutineScope.launch {
                delay(timeoutMs)
                fireLongPress()
            }
    }

    private fun handleMove(pointerEvent: PointerEvent) {
        if (longPressJob == null) return
        val change = pointerEvent.changes.firstOrNull()
        val touchSlop = currentValueOf(LocalViewConfiguration).touchSlop
        val movedTooFar =
            change == null ||
                change.isConsumed ||
                (change.position - downPosition).getDistance() > touchSlop
        if (movedTooFar) cancelPending()
    }

    private fun fireLongPress() {
        longPressJob = null
        if (!isAttached) return
        consumeUntilAllUp = true
        currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.LongPress)
        onLongClick()
    }

    private fun invokeLongClickForSemantics(): Boolean {
        onLongClick()
        return true
    }

    private fun cancelPending() {
        longPressJob?.cancel()
        longPressJob = null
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
