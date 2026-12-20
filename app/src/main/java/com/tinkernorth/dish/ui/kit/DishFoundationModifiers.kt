// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishSize
import kotlin.math.roundToInt

/**
 * Reserves at least [minSize] (`48 dp` by default) of layout bounds for accessibility touch-target
 * compliance while centering a slimmer visual control inside, matching Material 3's
 * `minimumInteractiveComponentSize` without Material 3 dependencies.
 */
fun Modifier.dishMinTouchTarget(minSize: Dp = DishSize.target): Modifier = this.then(DishMinTouchTargetElement(minSize))

/**
 * Lightweight D-pad / hardware-keyboard focus ring backed by [FocusEventModifierNode] and
 * [DrawModifierNode] with cached [Outline] and [Stroke] (zero per-frame allocations).
 */
fun Modifier.dishFocusRing(
    shape: Shape,
    color: Color,
    strokeWidth: Dp = FOCUS_RING_STROKE_WIDTH,
): Modifier = this.then(DishFocusRingElement(shape = shape, color = color, strokeWidth = strokeWidth))

/**
 * Consumes all pointer input events on the `Main` pass without launching any coroutine or adding
 * synthetic click semantics, preventing touch passthrough on modal scrims.
 */
fun Modifier.dishConsumeAllPointers(): Modifier = this.then(ConsumeAllPointersModifier)

/**
 * Paints a rounded fill and optional inset border inside a single `drawWithCache` pass without
 * creating a `.clip()` `GraphicsLayer`.
 */
internal fun Modifier.drawDishSurface(
    shape: Shape,
    fillColor: Color,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier =
    drawWithCache {
        val fillOutline = if (fillColor.alpha > 0f) shape.createOutline(size, layoutDirection, this) else null
        val borderStrokePx = if (borderColor != null) borderWidth.toPx() else 0f
        val borderHalf = borderStrokePx / 2f
        val borderOutline =
            if (borderColor != null && borderStrokePx > 0f) {
                val insetSize =
                    Size(
                        width = (size.width - borderStrokePx).coerceAtLeast(0f),
                        height = (size.height - borderStrokePx).coerceAtLeast(0f),
                    )
                shape.createOutline(insetSize, layoutDirection, this)
            } else {
                null
            }
        val borderStroke = if (borderOutline != null) Stroke(width = borderStrokePx) else null
        onDrawBehind {
            if (fillOutline != null) {
                drawOutline(outline = fillOutline, color = fillColor)
            }
            if (borderColor != null && borderOutline != null && borderStroke != null) {
                translate(left = borderHalf, top = borderHalf) {
                    drawOutline(outline = borderOutline, color = borderColor, style = borderStroke)
                }
            }
        }
    }

private data class DishMinTouchTargetElement(
    val minSize: Dp,
) : ModifierNodeElement<DishMinTouchTargetNode>() {
    override fun create(): DishMinTouchTargetNode = DishMinTouchTargetNode(minSize)

    override fun update(node: DishMinTouchTargetNode) {
        node.minSize = minSize
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishMinTouchTarget"
        properties["minSize"] = minSize
    }
}

private class DishMinTouchTargetNode(
    var minSize: Dp,
) : Modifier.Node(),
    LayoutModifierNode {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val minPx = minSize.roundToPx()
        val width = maxOf(placeable.width, minPx)
        val height = maxOf(placeable.height, minPx)
        val offsetX = ((width - placeable.width) / 2f).roundToInt()
        val offsetY = ((height - placeable.height) / 2f).roundToInt()
        return layout(width, height) {
            placeable.place(offsetX, offsetY)
        }
    }
}

private data class DishFocusRingElement(
    val shape: Shape,
    val color: Color,
    val strokeWidth: Dp,
) : ModifierNodeElement<DishFocusRingNode>() {
    override fun create(): DishFocusRingNode = DishFocusRingNode(shape = shape, color = color, strokeWidth = strokeWidth)

    override fun update(node: DishFocusRingNode) {
        node.updateParams(shape = shape, color = color, strokeWidth = strokeWidth)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishFocusRing"
        properties["shape"] = shape
        properties["color"] = color
        properties["strokeWidth"] = strokeWidth
    }
}

private class DishFocusRingNode(
    private var shape: Shape,
    private var color: Color,
    private var strokeWidth: Dp,
) : Modifier.Node(),
    FocusEventModifierNode,
    DrawModifierNode {
    private var isFocused = false
    private var cachedOutline: Outline? = null
    private var cachedSize: Size = Size.Unspecified
    private var cachedDirection: LayoutDirection? = null
    private var cachedShape: Shape? = null
    private var cachedStrokePx = -1f
    private var cachedStroke: Stroke? = null

    fun updateParams(
        shape: Shape,
        color: Color,
        strokeWidth: Dp,
    ) {
        val changed = this.shape != shape || this.color != color || this.strokeWidth != strokeWidth
        this.shape = shape
        this.color = color
        this.strokeWidth = strokeWidth
        if (changed) {
            cachedOutline = null
            if (isFocused) invalidateDraw()
        }
    }

    override fun onFocusEvent(focusState: FocusState) {
        val next = focusState.isFocused
        if (isFocused != next) {
            isFocused = next
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!isFocused) return
        val strokePx = strokeWidth.toPx()
        val half = strokePx / 2f
        val insetSize =
            Size(
                width = (size.width - strokePx).coerceAtLeast(0f),
                height = (size.height - strokePx).coerceAtLeast(0f),
            )
        val outline = resolveOutline(insetSize, layoutDirection, this)
        val stroke = resolveStroke(strokePx)
        translate(left = half, top = half) {
            drawOutline(outline = outline, color = color, style = stroke)
        }
    }

    private fun resolveOutline(
        insetSize: Size,
        direction: LayoutDirection,
        density: Density,
    ): Outline {
        val existing = cachedOutline
        if (existing != null && matchesCache(insetSize, direction)) return existing
        val created = shape.createOutline(insetSize, direction, density)
        cachedOutline = created
        cachedSize = insetSize
        cachedDirection = direction
        cachedShape = shape
        return created
    }

    private fun matchesCache(
        insetSize: Size,
        direction: LayoutDirection,
    ): Boolean = cachedSize == insetSize && cachedDirection == direction && cachedShape == shape

    private fun resolveStroke(strokePx: Float): Stroke {
        val existing = cachedStroke
        if (existing != null && cachedStrokePx == strokePx) return existing
        val created = Stroke(width = strokePx)
        cachedStrokePx = strokePx
        cachedStroke = created
        return created
    }
}

private class DishConsumePointersElement : ModifierNodeElement<DishConsumePointersNode>() {
    override fun create(): DishConsumePointersNode = DishConsumePointersNode()

    override fun update(node: DishConsumePointersNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "dishConsumeAllPointers"
    }

    override fun equals(other: Any?): Boolean = other is DishConsumePointersElement

    override fun hashCode(): Int = CONSUME_POINTERS_HASH
}

private class DishConsumePointersNode :
    Modifier.Node(),
    PointerInputModifierNode {
    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass == PointerEventPass.Main) {
            pointerEvent.changes.forEach(PointerInputChange::consume)
        }
    }

    override fun onCancelPointerInput() = Unit
}

private val ConsumeAllPointersModifier: Modifier = DishConsumePointersElement()

private val FOCUS_RING_STROKE_WIDTH = 2.dp
private const val CONSUME_POINTERS_HASH = 0x44495348
