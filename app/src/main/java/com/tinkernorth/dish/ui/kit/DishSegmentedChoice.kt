// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Computes the effective detail-pane container width for a screen rendered inside Dish's
 * adaptive list/detail layout, accounting for the `80 dp` navigation rail and `380 dp` list pane
 * in two-pane mode.
 */
fun dishDetailPaneMaxWidth(metrics: DishWindowMetrics): Dp {
    val contentWidth =
        if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
            (metrics.width - NAVIGATION_RAIL_WIDTH).coerceAtLeast(0.dp)
        } else {
            metrics.width
        }
    if (!metrics.supportsTwoPane) return minOf(contentWidth, DishLayout.contentMaxReading)
    return (contentWidth - DISH_LIST_PANE_PREFERRED_WIDTH - DishSpace.s4)
        .coerceAtLeast(0.dp)
        .coerceAtMost(DishLayout.contentMaxReading)
}

/**
 * Single-pass foundation adaptive segmented choice backed by [DishSegmentOptions]:
 * measures each option once via intrinsic width inspection and lays out as equal-width joined
 * segments when 2–3 options fit on one row, or wraps seamlessly into chip rows in the exact same
 * measure pass under narrow widths, `en-XA` expansion, `4+` options, or `200%` font scales.
 * Zero Material 3 `SegmentedButton`/`FilterChip` idle coroutines and zero character-width heuristics.
 */
@Composable
fun <T> DishSegmentedChoice(
    options: DishSegmentOptions<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val colors = DishTheme.colors
    val haptics = LocalHapticFeedback.current
    val selectedIndex = remember(options, selected) { options.indexOfFirst { it.value == selected } }
    val initialJoined = options.size in MIN_SEGMENT_OPTIONS..MAX_SEGMENT_OPTIONS
    val geometry = remember { AdaptiveSegmentGeometry(initialJoined = initialJoined) }
    val palette =
        remember(colors, enabled) {
            SegmentChoicePalette(
                activeFill = if (enabled) colors.primaryFill else colors.disabledFill,
                inactiveFill = if (enabled) colors.surfaceDim else colors.disabledFill,
                activeText = if (enabled) colors.onPrimaryFill else colors.disabled,
                inactiveText = if (enabled) colors.onSurface else colors.disabled,
                border = if (enabled) colors.outlineStrong else colors.outline,
                selectedChipBorder = if (enabled) colors.primary else colors.outline,
            )
        }
    val measurePolicy = remember(geometry) { AdaptiveSegmentMeasurePolicy(geometry) }
    val painter = remember { SegmentChoicePainter() }
    val activeRipple = remember(palette.activeText) { DishColorRipple(color = palette.activeText) }
    val inactiveRipple = remember(palette.inactiveText) { DishColorRipple(color = palette.inactiveText) }
    val isJoined = geometry.joinedState.value
    val optionCount = options.size

    Layout(
        content = {
            for (index in 0 until optionCount) {
                val option = options[index]
                val isSelected = option.value == selected
                SegmentOptionItem(
                    label = option.label,
                    selected = isSelected,
                    enabled = enabled,
                    shape = dishSegmentShapeFor(joined = isJoined, index = index, count = optionCount),
                    textColor = if (isSelected) palette.activeText else palette.inactiveText,
                    focusColor = colors.primary,
                    ripple = if (isSelected) activeRipple else inactiveRipple,
                    onClick = { selectOptionWithHaptic(option.value, selected, onSelect, haptics::dishSegmentTick) },
                )
            }
        },
        modifier =
            modifier
                .fillMaxWidth()
                .selectableGroup()
                .drawWithContent {
                    if (geometry.hasVisibleSegments()) {
                        painter.drawBackgrounds(this, geometry = geometry, selectedIndex = selectedIndex, palette = palette)
                    }
                    drawContent()
                    if (geometry.hasVisibleSegments()) {
                        painter.drawBorders(this, geometry = geometry, selectedIndex = selectedIndex, palette = palette)
                    }
                },
        measurePolicy = measurePolicy,
    )
}

internal fun dishSegmentShapeFor(
    joined: Boolean,
    index: Int,
    count: Int,
): Shape =
    when {
        !joined || count <= 1 -> DishShape.control
        index == 0 -> SegmentJoinedStartShape
        index == count - 1 -> SegmentJoinedEndShape
        else -> RectangleShape
    }

@Composable
private fun SegmentOptionItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    shape: Shape,
    textColor: Color,
    focusColor: Color,
    ripple: DishColorRipple,
    onClick: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val interactionSource = if (isTv) remember { MutableInteractionSource() } else null
    val focusModifier =
        if (interactionSource != null) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = SEGMENT_CORNER_RADIUS,
                scaleOnFocus = false,
                ringColor = focusColor,
            )
        } else {
            Modifier.dishFocusRing(shape = shape, color = focusColor)
        }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .dishMinTouchTarget()
                .defaultMinSize(minHeight = SEGMENT_VISUAL_MIN_HEIGHT)
                .then(focusModifier)
                .clip(shape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics { this.selected = selected }
                .padding(horizontal = SEGMENT_HORIZONTAL_PADDING, vertical = SEGMENT_VERTICAL_PADDING),
    ) {
        DishText(
            text = label,
            style = DishType.buttonLabel,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal data class AdaptiveSegmentPlan(
    val joined: Boolean,
    val width: Int,
    val height: Int,
    val itemX: IntArray,
    val itemY: IntArray,
    val itemW: IntArray,
    val itemH: IntArray,
)

/**
 * Pure single-pass adaptive layout solver for [DishSegmentedChoice]: decides between equal-width
 * joined segments (`2..3` options when every option's natural width fits inside an equal share of
 * [maxWidthPx]) and wrapped chip rows using actual pixel measurements (zero character heuristics).
 */
internal fun dishSolveAdaptiveSegments(
    naturalWidths: IntArray,
    itemHeights: IntArray,
    maxWidthPx: Int,
    chipHGapPx: Int,
    chipVGapPx: Int,
): AdaptiveSegmentPlan {
    val count = naturalWidths.size
    if (count == 0) {
        return AdaptiveSegmentPlan(
            joined = false,
            width = 0,
            height = 0,
            itemX = IntArray(0),
            itemY = IntArray(0),
            itemW = IntArray(0),
            itemH = IntArray(0),
        )
    }
    val maxNatural = naturalWidths.max()
    val hasBounded = maxWidthPx < Constraints.Infinity
    val canJoin =
        count in MIN_SEGMENT_OPTIONS..MAX_SEGMENT_OPTIONS &&
            (!hasBounded || maxNatural * count <= maxWidthPx)
    return if (canJoin) {
        solveJoinedSegments(
            count = count,
            maxNatural = maxNatural,
            itemHeights = itemHeights,
            totalWidth = if (hasBounded) maxWidthPx else maxNatural * count,
        )
    } else {
        solveWrappedSegments(
            naturalWidths = naturalWidths,
            itemHeights = itemHeights,
            maxWidthPx = maxWidthPx,
            chipHGapPx = chipHGapPx,
            chipVGapPx = chipVGapPx,
        )
    }
}

private fun solveJoinedSegments(
    count: Int,
    maxNatural: Int,
    itemHeights: IntArray,
    totalWidth: Int,
): AdaptiveSegmentPlan {
    val safeTotal = maxOf(totalWidth, maxNatural * count)
    val baseW = safeTotal / count
    val extra = safeTotal - baseW * count
    val rowHeight = itemHeights.max()
    val itemX = IntArray(count)
    val itemY = IntArray(count)
    val itemW = IntArray(count)
    val itemH = IntArray(count) { rowHeight }
    var x = 0
    for (i in 0 until count) {
        val w = baseW + if (i < extra) 1 else 0
        itemX[i] = x
        itemY[i] = 0
        itemW[i] = w
        x += w
    }
    return AdaptiveSegmentPlan(
        joined = true,
        width = safeTotal,
        height = rowHeight,
        itemX = itemX,
        itemY = itemY,
        itemW = itemW,
        itemH = itemH,
    )
}

private fun solveWrappedSegments(
    naturalWidths: IntArray,
    itemHeights: IntArray,
    maxWidthPx: Int,
    chipHGapPx: Int,
    chipVGapPx: Int,
): AdaptiveSegmentPlan {
    val count = naturalWidths.size
    val clampedWidths = IntArray(count) { i -> naturalWidths[i].coerceAtMost(maxWidthPx) }
    val wrap =
        dishSolveWrapRow(
            itemWidths = clampedWidths,
            itemHeights = itemHeights,
            maxWidth = maxWidthPx,
            horizontalGapPx = chipHGapPx,
            verticalGapPx = chipVGapPx,
        )
    val itemY = IntArray(count) { i -> wrap.rowY[wrap.itemRow[i]] }
    val itemH = IntArray(count) { i -> wrap.rowHeights[wrap.itemRow[i]] }
    return AdaptiveSegmentPlan(
        joined = false,
        width = wrap.width,
        height = wrap.height,
        itemX = wrap.itemX,
        itemY = itemY,
        itemW = clampedWidths,
        itemH = itemH,
    )
}

private class AdaptiveSegmentGeometry(
    initialJoined: Boolean,
) {
    var joined: Boolean = initialJoined
    var count: Int = 0
    var visualMinHeightPx: Float = 0f
    var touchMinHeightPx: Int = 0
    var itemX: IntArray = IntArray(0)
    var itemY: IntArray = IntArray(0)
    var itemW: IntArray = IntArray(0)
    var itemH: IntArray = IntArray(0)
    val clipPath: Path = Path()
    val joinedState: MutableState<Boolean> = mutableStateOf(initialJoined)
    private val revision: MutableIntState = mutableIntStateOf(0)
    private var localRevision: Int = 0

    fun update(
        plan: AdaptiveSegmentPlan,
        count: Int,
        visualMinHeightPx: Float,
        touchMinHeightPx: Int,
    ) {
        val changed =
            this.joined != plan.joined ||
                this.count != count ||
                this.visualMinHeightPx != visualMinHeightPx ||
                this.touchMinHeightPx != touchMinHeightPx ||
                !this.itemX.contentEquals(plan.itemX) ||
                !this.itemY.contentEquals(plan.itemY) ||
                !this.itemW.contentEquals(plan.itemW) ||
                !this.itemH.contentEquals(plan.itemH)
        if (this.joined != plan.joined) {
            joinedState.value = plan.joined
        }
        this.joined = plan.joined
        this.count = count
        this.visualMinHeightPx = visualMinHeightPx
        this.touchMinHeightPx = touchMinHeightPx
        this.itemX = plan.itemX
        this.itemY = plan.itemY
        this.itemW = plan.itemW
        this.itemH = plan.itemH
        if (changed) {
            localRevision++
            revision.intValue = localRevision
        }
    }

    fun clear() {
        if (count != 0) {
            count = 0
            localRevision++
            revision.intValue = localRevision
        }
    }

    fun hasVisibleSegments(): Boolean = revision.intValue >= 0 && count > 0
}

private class SegmentChoicePalette(
    val activeFill: Color,
    val inactiveFill: Color,
    val activeText: Color,
    val inactiveText: Color,
    val border: Color,
    val selectedChipBorder: Color,
)

private class AdaptiveSegmentMeasurePolicy(
    private val geometry: AdaptiveSegmentGeometry,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val count = measurables.size
        if (count == 0) {
            geometry.clear()
            return layout(constraints.minWidth, constraints.minHeight) {}
        }
        val naturalWidths = IntArray(count) { i -> measurables[i].maxIntrinsicWidth(Constraints.Infinity) }
        val maxNatural = naturalWidths.max()
        val canJoin =
            count in MIN_SEGMENT_OPTIONS..MAX_SEGMENT_OPTIONS &&
                (!constraints.hasBoundedWidth || maxNatural * count <= constraints.maxWidth)
        val placeables = measureChildren(measurables, constraints, canJoin, maxNatural)
        val plan = buildPlan(placeables, constraints, canJoin, maxNatural)
        geometry.update(plan, count, SEGMENT_VISUAL_MIN_HEIGHT.toPx(), DishSize.target.roundToPx())
        val layoutWidth = plan.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight = plan.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        return layout(layoutWidth, layoutHeight) {
            for (i in 0 until count) {
                val p = placeables[i]
                p.placeRelative(x = plan.itemX[i], y = plan.itemY[i] + (plan.itemH[i] - p.height) / 2)
            }
        }
    }

    private fun measureChildren(
        measurables: List<Measurable>,
        constraints: Constraints,
        canJoin: Boolean,
        maxNatural: Int,
    ): Array<Placeable> {
        val count = measurables.size
        if (!canJoin) {
            val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
            return Array(count) { i -> measurables[i].measure(childConstraints) }
        }
        val totalW = if (constraints.hasBoundedWidth) constraints.maxWidth else maxNatural * count
        val baseW = totalW / count
        val extra = totalW - baseW * count
        return Array(count) { i ->
            val slotW = baseW + if (i < extra) 1 else 0
            measurables[i].measure(Constraints(minWidth = slotW, maxWidth = slotW, minHeight = 0, maxHeight = constraints.maxHeight))
        }
    }

    private fun MeasureScope.buildPlan(
        placeables: Array<Placeable>,
        constraints: Constraints,
        canJoin: Boolean,
        maxNatural: Int,
    ): AdaptiveSegmentPlan {
        val widths = IntArray(placeables.size) { i -> placeables[i].width }
        val heights = IntArray(placeables.size) { i -> placeables[i].height }
        return if (canJoin) {
            solveJoinedSegments(
                count = placeables.size,
                maxNatural = maxNatural,
                itemHeights = heights,
                totalWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else widths.sum(),
            )
        } else {
            solveWrappedSegments(
                naturalWidths = widths,
                itemHeights = heights,
                maxWidthPx = constraints.maxWidth,
                chipHGapPx = DishSpace.s3.roundToPx(),
                chipVGapPx = DishSpace.s2.roundToPx(),
            )
        }
    }
}

private class SegmentChoicePainter {
    fun drawBackgrounds(
        scope: DrawScope,
        geometry: AdaptiveSegmentGeometry,
        selectedIndex: Int,
        palette: SegmentChoicePalette,
    ) {
        if (geometry.joined) {
            scope.drawJoinedBackgrounds(geometry, selectedIndex, palette)
        } else {
            scope.drawWrappedBackgrounds(geometry, selectedIndex, palette)
        }
    }

    fun drawBorders(
        scope: DrawScope,
        geometry: AdaptiveSegmentGeometry,
        selectedIndex: Int,
        palette: SegmentChoicePalette,
    ) {
        if (geometry.joined) {
            scope.drawJoinedBorders(geometry, palette)
        } else {
            scope.drawWrappedBorders(geometry, selectedIndex, palette)
        }
    }

    private fun DrawScope.drawJoinedBackgrounds(
        geometry: AdaptiveSegmentGeometry,
        selectedIndex: Int,
        palette: SegmentChoicePalette,
    ) {
        val cornerPx = SEGMENT_CORNER_RADIUS.toPx()
        val corner = CornerRadius(cornerPx, cornerPx)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val (topY, visualH) = visualBand(geometry.itemY[0], geometry.itemH[0], geometry)
        geometry.clipPath.reset()
        geometry.clipPath.addRoundRect(
            RoundRect(rect = Rect(0f, topY, size.width, topY + visualH), cornerRadius = corner),
        )
        clipPath(geometry.clipPath) {
            for (i in 0 until geometry.count) {
                val w = geometry.itemW[i].toFloat()
                val left = if (rtl) size.width - geometry.itemX[i] - w else geometry.itemX[i].toFloat()
                val fill = if (i == selectedIndex) palette.activeFill else palette.inactiveFill
                drawRect(color = fill, topLeft = Offset(left, topY), size = Size(w, visualH))
            }
        }
    }

    private fun DrawScope.drawWrappedBackgrounds(
        geometry: AdaptiveSegmentGeometry,
        selectedIndex: Int,
        palette: SegmentChoicePalette,
    ) {
        val cornerPx = SEGMENT_CORNER_RADIUS.toPx()
        val corner = CornerRadius(cornerPx, cornerPx)
        val rtl = layoutDirection == LayoutDirection.Rtl
        for (i in 0 until geometry.count) {
            val w = geometry.itemW[i].toFloat()
            val left = if (rtl) size.width - geometry.itemX[i] - w else geometry.itemX[i].toFloat()
            val (topY, visualH) = visualBand(geometry.itemY[i], geometry.itemH[i], geometry)
            val fill = if (i == selectedIndex) palette.activeFill else palette.inactiveFill
            drawRoundRect(
                color = fill,
                topLeft = Offset(left, topY),
                size = Size(w, visualH),
                cornerRadius = corner,
            )
        }
    }

    private fun DrawScope.drawJoinedBorders(
        geometry: AdaptiveSegmentGeometry,
        palette: SegmentChoicePalette,
    ) {
        val strokePx = 1.dp.toPx()
        val halfStroke = strokePx / 2f
        val stroke = Stroke(width = strokePx)
        val cornerPx = (SEGMENT_CORNER_RADIUS.toPx() - halfStroke).coerceAtLeast(0f)
        val corner = CornerRadius(cornerPx, cornerPx)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val (topY, visualH) = visualBand(geometry.itemY[0], geometry.itemH[0], geometry)
        for (i in 1 until geometry.count) {
            val rawX = geometry.itemX[i].toFloat()
            val divX = if (rtl) size.width - rawX else rawX
            drawLine(
                color = palette.border,
                start = Offset(divX, topY + halfStroke),
                end = Offset(divX, topY + visualH - halfStroke),
                strokeWidth = strokePx,
            )
        }
        drawRoundRect(
            color = palette.border,
            topLeft = Offset(halfStroke, topY + halfStroke),
            size = Size((size.width - strokePx).coerceAtLeast(0f), (visualH - strokePx).coerceAtLeast(0f)),
            cornerRadius = corner,
            style = stroke,
        )
    }

    private fun DrawScope.drawWrappedBorders(
        geometry: AdaptiveSegmentGeometry,
        selectedIndex: Int,
        palette: SegmentChoicePalette,
    ) {
        val strokePx = 1.dp.toPx()
        val halfStroke = strokePx / 2f
        val stroke = Stroke(width = strokePx)
        val cornerPx = (SEGMENT_CORNER_RADIUS.toPx() - halfStroke).coerceAtLeast(0f)
        val corner = CornerRadius(cornerPx, cornerPx)
        val rtl = layoutDirection == LayoutDirection.Rtl
        for (i in 0 until geometry.count) {
            val w = geometry.itemW[i].toFloat()
            val left = if (rtl) size.width - geometry.itemX[i] - w else geometry.itemX[i].toFloat()
            val (topY, visualH) = visualBand(geometry.itemY[i], geometry.itemH[i], geometry)
            val borderColor = if (i == selectedIndex) palette.selectedChipBorder else palette.border
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(left + halfStroke, topY + halfStroke),
                size = Size((w - strokePx).coerceAtLeast(0f), (visualH - strokePx).coerceAtLeast(0f)),
                cornerRadius = corner,
                style = stroke,
            )
        }
    }

    private fun visualBand(
        itemY: Int,
        itemH: Int,
        geometry: AdaptiveSegmentGeometry,
    ): Pair<Float, Float> {
        val visualH =
            if (itemH <= geometry.touchMinHeightPx && geometry.visualMinHeightPx < itemH) {
                geometry.visualMinHeightPx
            } else {
                itemH.toFloat()
            }
        val topY = itemY + (itemH - visualH) / 2f
        return topY to visualH
    }
}

private fun <T> selectOptionWithHaptic(
    next: T,
    current: T,
    onSelect: (T) -> Unit,
    tick: () -> Unit,
) {
    if (next != current) {
        tick()
        onSelect(next)
    }
}

private val NAVIGATION_RAIL_WIDTH = 80.dp
private val SEGMENT_VISUAL_MIN_HEIGHT = 40.dp
private val SEGMENT_CORNER_RADIUS = 10.dp
private val SEGMENT_HORIZONTAL_PADDING = 12.dp
private val SEGMENT_VERTICAL_PADDING = 10.dp
private val SegmentJoinedStartShape =
    RoundedCornerShape(
        topStart = SEGMENT_CORNER_RADIUS,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
        bottomStart = SEGMENT_CORNER_RADIUS,
    )
private val SegmentJoinedEndShape =
    RoundedCornerShape(
        topStart = 0.dp,
        topEnd = SEGMENT_CORNER_RADIUS,
        bottomEnd = SEGMENT_CORNER_RADIUS,
        bottomStart = 0.dp,
    )
private const val MIN_SEGMENT_OPTIONS = 2
private const val MAX_SEGMENT_OPTIONS = 3
