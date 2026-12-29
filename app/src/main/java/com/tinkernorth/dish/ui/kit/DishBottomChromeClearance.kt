// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/**
 * Layout-phase holder for the vertical space occluded by the overlaid floating bottom session dock
 * (D-82). Provided once via [LocalDishBottomChromeClearance] so dock height transitions trigger
 * **0 recompositions** across screens and update `LazyColumn` / footer layout directly in measure.
 */
@Stable
class DishBottomChromeClearance(
    private val heightPxState: IntState,
) {
    val heightPx: Int get() = heightPxState.intValue
}

private val ZeroClearanceState: IntState = mutableIntStateOf(0)
val ZeroDishBottomChromeClearance: DishBottomChromeClearance = DishBottomChromeClearance(ZeroClearanceState)

/**
 * Stable layout-phase holder for the measured post-rail, post-cutout inner content canvas width
 * (LH-AND-09) so `BottomChromeClearanceProvider` never reads the [IntState] during composition.
 */
@Stable
class DishCanvasWidth(
    private val widthPxState: IntState,
) {
    val widthPx: Int get() = widthPxState.intValue
}

private val UnmeasuredCanvasWidthState: IntState = mutableIntStateOf(0)
val UnmeasuredDishCanvasWidth: DishCanvasWidth = DishCanvasWidth(UnmeasuredCanvasWidthState)

@Composable
internal fun rememberInitialCanvasWidthPxState(
    contentWindowInsets: WindowInsets,
    railWidth: Dp,
): MutableIntState {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val metrics = currentDishWindowMetrics()
    val initialWidthPx =
        with(density) {
            val rail = if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) railWidth else 0.dp
            val insetsPx =
                contentWindowInsets.getLeft(density, layoutDirection) +
                    contentWindowInsets.getRight(density, layoutDirection)
            ((metrics.width - rail).roundToPx() - insetsPx).coerceAtLeast(0)
        }
    return remember { mutableIntStateOf(initialWidthPx) }
}

/**
 * Layout-phase [PaddingValues] that adds [DishBottomChromeClearance.heightPx] to [baseBottom]
 * strictly when `LazyColumn`'s `MeasurePolicy` invokes [calculateBottomPadding], avoiding screen
 * recomposition when the floating dock appears, disappears, or resizes.
 */
@Stable
class DishBottomClearedPaddingValues(
    private val start: Dp,
    private val top: Dp,
    private val end: Dp,
    private val baseBottom: Dp,
    private val clearance: DishBottomChromeClearance,
    private val density: Density,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) start else end

    override fun calculateTopPadding(): Dp = top

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) end else start

    override fun calculateBottomPadding(): Dp {
        val extraPx = clearance.heightPx
        return if (extraPx > 0) baseBottom + with(density) { extraPx.toDp() } else baseBottom
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DishBottomClearedPaddingValues) return false
        return start == other.start &&
            top == other.top &&
            end == other.end &&
            baseBottom == other.baseBottom &&
            clearance === other.clearance &&
            density == other.density
    }

    override fun hashCode(): Int {
        var result = start.hashCode()
        result = 31 * result + top.hashCode()
        result = 31 * result + end.hashCode()
        result = 31 * result + baseBottom.hashCode()
        result = 31 * result + System.identityHashCode(clearance)
        result = 31 * result + density.hashCode()
        return result
    }
}

@Composable
fun rememberDishClearedContentPadding(
    start: Dp,
    top: Dp,
    end: Dp,
    baseBottom: Dp,
): PaddingValues {
    val clearance = LocalDishBottomChromeClearance.current
    val density = LocalDensity.current
    return remember(start, top, end, baseBottom, clearance, density) {
        DishBottomClearedPaddingValues(
            start = start,
            top = top,
            end = end,
            baseBottom = baseBottom,
            clearance = clearance,
            density = density,
        )
    }
}

/**
 * Layout-phase bottom padding matching [LocalDishBottomChromeClearance] without reading the dock
 * height during composition.
 */
@Composable
fun Modifier.dishBottomChromePadding(): Modifier {
    val clearance = LocalDishBottomChromeClearance.current
    return this.then(DishBottomChromePaddingElement(clearance))
}

private data class DishBottomChromePaddingElement(
    val clearance: DishBottomChromeClearance,
) : ModifierNodeElement<DishBottomChromePaddingNode>() {
    override fun create(): DishBottomChromePaddingNode = DishBottomChromePaddingNode(clearance)

    override fun update(node: DishBottomChromePaddingNode) {
        node.clearance = clearance
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishBottomChromePadding"
    }
}

private class DishBottomChromePaddingNode(
    var clearance: DishBottomChromeClearance,
) : Modifier.Node(),
    LayoutModifierNode {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val bottomPx = clearance.heightPx.coerceAtLeast(0)
        val placeable = measurable.measure(constraints.offset(vertical = -bottomPx))
        val width = constraints.constrainWidth(placeable.width)
        val height = constraints.constrainHeight(placeable.height + bottomPx)
        return layout(width, height) {
            placeable.placeRelative(0, 0)
        }
    }
}
