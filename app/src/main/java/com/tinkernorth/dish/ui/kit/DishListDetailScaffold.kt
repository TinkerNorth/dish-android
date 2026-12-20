// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Foundation two-pane directive derived from [DishWindowMetrics] and any active book-foldable
 * vertical hinge bounds (D-80 Law 2 + A4).
 */
@Immutable
data class DishPaneScaffoldDirective(
    val maxHorizontalPartitions: Int,
    val horizontalPartitionSpacerSize: Dp,
    val defaultPanePreferredWidth: Dp,
    val excludedBounds: DishHingeBounds = EmptyDishHingeBounds,
)

/** Visibility state for one pane in [DishListDetailScaffoldValue]. */
@Immutable
enum class DishPaneAdaptedValue {
    Expanded,
    Hidden,
}

/** Deterministic list/detail pane visibility derived from [DishPaneScaffoldDirective] and selection. */
@Immutable
data class DishListDetailScaffoldValue(
    val primary: DishPaneAdaptedValue,
    val secondary: DishPaneAdaptedValue,
)

/** Resize snap point for the two-pane vertical split divider. */
@Immutable
sealed interface DishPaneExpansionAnchor {
    @Immutable
    data class OffsetFromStart(
        val offset: Dp,
    ) : DishPaneExpansionAnchor

    @Immutable
    data class Proportion(
        val proportion: Float,
    ) : DishPaneExpansionAnchor
}

/** Pure measured horizontal layout bounds for the two-pane split scaffold. */
@Immutable
internal data class DishTwoPaneBounds(
    val listWidthPx: Int,
    val detailStartPx: Int,
    val detailWidthPx: Int,
    val dividerCenterPx: Int,
    val hingeLocked: Boolean,
)

/**
 * Deterministic [DishPaneScaffoldDirective] derived from [DishWindowMetrics] and any active
 * book-foldable vertical hinge bounds (D-80 Law 2 + A4).
 *
 * Keeps `maxHorizontalPartitions = 1` on compact/landscape phones (`< 840 dp` or `< 480 dp`),
 * opens `2` side-by-side partitions on tablets/unfolded foldables (`>= 840 × >= 480 dp`), sets
 * `defaultPanePreferredWidth = 380 dp`, and passes book hinge bounds as `excludedBounds`.
 */
fun dishPaneScaffoldDirective(
    metrics: DishWindowMetrics,
    bookHingeBounds: DishHingeBounds = EmptyDishHingeBounds,
): DishPaneScaffoldDirective =
    DishPaneScaffoldDirective(
        maxHorizontalPartitions = if (metrics.supportsTwoPane) 2 else 1,
        horizontalPartitionSpacerSize = if (metrics.supportsTwoPane) DishSpace.s4 else DishSpace.s0,
        defaultPanePreferredWidth = DISH_LIST_PANE_PREFERRED_WIDTH,
        excludedBounds = if (metrics.supportsTwoPane) bookHingeBounds else EmptyDishHingeBounds,
    )

/**
 * Deterministic [DishListDetailScaffoldValue] driven by the shell's active selection state
 * (`selectedSlotId` / `selectedConnectionId`) and [directive].
 */
fun dishListDetailScaffoldValue(
    directive: DishPaneScaffoldDirective,
    hasSelection: Boolean,
): DishListDetailScaffoldValue =
    when {
        directive.maxHorizontalPartitions >= 2 ->
            DishListDetailScaffoldValue(
                primary = DishPaneAdaptedValue.Expanded,
                secondary = DishPaneAdaptedValue.Expanded,
            )
        hasSelection ->
            DishListDetailScaffoldValue(
                primary = DishPaneAdaptedValue.Expanded,
                secondary = DishPaneAdaptedValue.Hidden,
            )
        else ->
            DishListDetailScaffoldValue(
                primary = DishPaneAdaptedValue.Hidden,
                secondary = DishPaneAdaptedValue.Expanded,
            )
    }

/**
 * Pure `compose.foundation` two-pane list/detail scaffold with book-foldable vertical hinge
 * avoidance and a draggable `48 dp`-target vertical split handle whose minimum anchor honors
 * Dish's `328 dp` card width floor (`360 dp` pane = `328 dp` card + `2 × 16 dp` pane inset).
 *
 * Reading split offsets strictly inside [DishTwoPaneMeasurePolicy.measure] keeps divider drags at
 * **0 recompositions** and avoids all `material3-adaptive` applier/DEX overhead.
 */
@Composable
fun DishTwoPaneListDetailScaffold(
    hasSelection: Boolean,
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val bookHingeBounds = LocalDishHingeBounds.current
    val directive =
        remember(metrics, bookHingeBounds) {
            dishPaneScaffoldDirective(metrics = metrics, bookHingeBounds = bookHingeBounds)
        }
    val scaffoldValue =
        remember(directive, hasSelection) {
            dishListDetailScaffoldValue(directive = directive, hasSelection = hasSelection)
        }
    val containerModifier = modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize()
    if (directive.maxHorizontalPartitions < 2) {
        Box(modifier = containerModifier) {
            if (scaffoldValue.primary == DishPaneAdaptedValue.Expanded) {
                detailPane()
            } else {
                listPane()
            }
        }
        return
    }
    DishSplitTwoPaneLayout(
        directive = directive,
        listPane = listPane,
        detailPane = detailPane,
        modifier = containerModifier,
    )
}

@Composable
private fun DishSplitTwoPaneLayout(
    directive: DishPaneScaffoldDirective,
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val splitState = remember { DishTwoPaneSplitState() }
    val windowLeftPxState = remember { mutableFloatStateOf(Float.NaN) }
    val measurePolicy =
        remember(directive, splitState, windowLeftPxState) {
            DishTwoPaneMeasurePolicy(
                directive = directive,
                splitState = splitState,
                windowLeftPxState = windowLeftPxState,
            )
        }
    val hasHinge = directive.excludedBounds.rects.isNotEmpty()
    val layoutModifier =
        if (hasHinge) {
            modifier.onGloballyPositioned(measurePolicy::onHostPositioned)
        } else {
            modifier
        }
    Layout(
        content = {
            Box(modifier = Modifier.layoutId(SLOT_LIST_PANE).fillMaxHeight()) {
                listPane()
            }
            Box(modifier = Modifier.layoutId(SLOT_DETAIL_PANE).fillMaxHeight()) {
                detailPane()
            }
            if (!hasHinge) {
                DishPaneDragHandle(
                    splitState = splitState,
                    modifier = Modifier.layoutId(SLOT_DRAG_HANDLE),
                )
            }
        },
        measurePolicy = measurePolicy,
        modifier = layoutModifier,
    )
}

@Composable
private fun DishPaneDragHandle(
    splitState: DishTwoPaneSplitState,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val reverseDirection = splitState.isDragReversed(LocalLayoutDirection.current)
    val dragState = rememberDraggableState(splitState::onDragDelta)
    val resizeLabel = stringResource(id = R.string.tooltip_resize_panes)
    val colors = DishTheme.colors
    val active = isDragged || isPressed || isFocused
    val pillColor = if (active) colors.primary else colors.outline
    val pillWidth = if (active) DRAG_HANDLE_ACTIVE_WIDTH else DRAG_HANDLE_REST_WIDTH

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxHeight(),
    ) {
        DishTooltip(text = resizeLabel) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(DishSize.target)
                        .dishFocusRing(shape = DishShape.pill, color = colors.primary)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClickLabel = resizeLabel,
                            onClick = splitState::cycleAnchor,
                        ).draggable(
                            orientation = Orientation.Horizontal,
                            state = dragState,
                            reverseDirection = reverseDirection,
                            interactionSource = interactionSource,
                            onDragStopped = { splitState.snapToNearestAnchor() },
                        ).semantics { contentDescription = resizeLabel },
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(width = pillWidth, height = DRAG_HANDLE_HEIGHT)
                            .clip(DishShape.pill)
                            .background(pillColor),
                )
            }
        }
    }
}

@Stable
internal class DishTwoPaneSplitState {
    private val widthPxState: MutableFloatState = mutableFloatStateOf(Float.NaN)
    private var defaultWidthPx: Int = 0
    private var minWidthPx: Int = 0
    private var maxWidthPx: Int = 0
    private var anchorWidthsPx: IntArray = IntArray(0)

    fun updateConstraints(
        defaultPx: Int,
        minPx: Int,
        maxPx: Int,
        anchorsPx: IntArray,
    ) {
        val safeMax = maxOf(minPx, maxPx)
        minWidthPx = minPx
        maxWidthPx = safeMax
        defaultWidthPx = defaultPx.coerceIn(minPx, safeMax)
        anchorWidthsPx = dishNormalizedAnchorWidthsPx(anchorsPx, minPx, safeMax)
    }

    fun currentAnchorWidthsPx(): IntArray = anchorWidthsPx.copyOf()

    fun isDragReversed(layoutDirection: LayoutDirection): Boolean = layoutDirection == LayoutDirection.Rtl

    fun currentPreferredWidthPx(defaultPx: Int): Int {
        val raw = widthPxState.floatValue
        return if (raw.isNaN()) defaultPx else raw.roundToInt()
    }

    fun onDragDelta(deltaPx: Float) {
        if (maxWidthPx <= minWidthPx) return
        val base = if (widthPxState.floatValue.isNaN()) defaultWidthPx.toFloat() else widthPxState.floatValue
        widthPxState.floatValue = (base + deltaPx).coerceIn(minWidthPx.toFloat(), maxWidthPx.toFloat())
    }

    fun onPhysicalDragDelta(
        physicalDeltaPx: Float,
        layoutDirection: LayoutDirection,
    ) {
        val logicalDelta = if (isDragReversed(layoutDirection)) -physicalDeltaPx else physicalDeltaPx
        onDragDelta(logicalDelta)
    }

    fun snapToNearestAnchor() {
        val raw = widthPxState.floatValue
        if (raw.isNaN() || anchorWidthsPx.isEmpty()) return
        widthPxState.floatValue = dishNearestAnchorWidthPx(raw.roundToInt(), anchorWidthsPx).toFloat()
    }

    fun cycleAnchor() {
        if (anchorWidthsPx.isEmpty()) return
        val current = currentPreferredWidthPx(defaultWidthPx)
        val nearest = dishNearestAnchorWidthPx(current, anchorWidthsPx)
        val currentIndex = anchorWidthsPx.indexOfFirst { it == nearest }.coerceAtLeast(0)
        val nextIndex = (currentIndex + 1) % anchorWidthsPx.size
        widthPxState.floatValue = anchorWidthsPx[nextIndex].toFloat()
    }
}

private class DishTwoPaneMeasurePolicy(
    private val directive: DishPaneScaffoldDirective,
    private val splitState: DishTwoPaneSplitState,
    private val windowLeftPxState: MutableFloatState,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val totalWidth = constraints.maxWidth
        val totalHeight = constraints.maxHeight
        val bounds = resolveBounds(totalWidth)
        val listPlaceable =
            measurables
                .first { it.layoutId == SLOT_LIST_PANE }
                .measure(Constraints.fixed(bounds.listWidthPx, totalHeight))
        val detailPlaceable =
            measurables
                .first { it.layoutId == SLOT_DETAIL_PANE }
                .measure(Constraints.fixed(bounds.detailWidthPx, totalHeight))
        val handlePlaceable =
            if (bounds.hingeLocked) {
                null
            } else {
                measurables
                    .firstOrNull { it.layoutId == SLOT_DRAG_HANDLE }
                    ?.measure(Constraints(minWidth = 0, maxWidth = totalWidth, minHeight = 0, maxHeight = totalHeight))
            }

        return layout(totalWidth, totalHeight) {
            listPlaceable.placeRelative(0, 0)
            detailPlaceable.placeRelative(bounds.detailStartPx, 0)
            if (handlePlaceable != null) {
                val maxHandleX = (totalWidth - handlePlaceable.width).coerceAtLeast(0)
                val handleX = (bounds.dividerCenterPx - handlePlaceable.width / 2).coerceIn(0, maxHandleX)
                handlePlaceable.placeRelative(handleX, 0)
            }
        }
    }

    fun onHostPositioned(coordinates: LayoutCoordinates) {
        val left = coordinates.positionInWindow().x
        if (windowLeftPxState.floatValue != left) {
            windowLeftPxState.floatValue = left
        }
    }

    private fun MeasureScope.resolveBounds(totalWidth: Int): DishTwoPaneBounds {
        val viewportDp = totalWidth.toDp()
        val anchorWidths =
            IntArray(DISH_PANE_EXPANSION_ANCHORS.size) { index ->
                dishListPaneWidthForAnchor(DISH_PANE_EXPANSION_ANCHORS[index], viewportDp).roundToPx()
            }
        val minListPx = DISH_LIST_PANE_MIN_WIDTH.roundToPx()
        val maxListPx = maxOf(minListPx, (totalWidth * MAX_LIST_PANE_PROPORTION).roundToInt())
        val defaultListPx = directive.defaultPanePreferredWidth.roundToPx().coerceIn(minListPx, maxListPx)
        splitState.updateConstraints(defaultListPx, minListPx, maxListPx, anchorWidths)

        val hingeRect = directive.excludedBounds.rects.firstOrNull()
        val hostLeftPx = windowLeftPxState.floatValue
        val hingeLeftPx =
            if (hingeRect != null && !hostLeftPx.isNaN()) (hingeRect.left - hostLeftPx).roundToInt() else null
        val hingeRightPx =
            if (hingeRect != null && !hostLeftPx.isNaN()) (hingeRect.right - hostLeftPx).roundToInt() else null

        return dishResolveTwoPaneBounds(
            totalWidthPx = totalWidth,
            spacerPx = directive.horizontalPartitionSpacerSize.roundToPx(),
            minListWidthPx = minListPx,
            maxListWidthPx = maxListPx,
            preferredListWidthPx = splitState.currentPreferredWidthPx(defaultListPx),
            hingeLocalLeftPx = hingeLeftPx,
            hingeLocalRightPx = hingeRightPx,
            layoutDirection = layoutDirection,
        )
    }
}

internal fun dishResolveTwoPaneBounds(
    totalWidthPx: Int,
    spacerPx: Int,
    minListWidthPx: Int,
    maxListWidthPx: Int,
    preferredListWidthPx: Int,
    hingeLocalLeftPx: Int? = null,
    hingeLocalRightPx: Int? = null,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
): DishTwoPaneBounds {
    val safeTotal = totalWidthPx.coerceAtLeast(0)
    val hingeStartPx =
        if (hingeLocalLeftPx != null && hingeLocalRightPx != null) {
            if (layoutDirection == LayoutDirection.Rtl) safeTotal - hingeLocalRightPx else hingeLocalLeftPx
        } else {
            null
        }
    val hingeEndPx =
        if (hingeLocalLeftPx != null && hingeLocalRightPx != null) {
            if (layoutDirection == LayoutDirection.Rtl) safeTotal - hingeLocalLeftPx else hingeLocalRightPx
        } else {
            null
        }
    val hasValidHinge =
        hingeStartPx != null &&
            hingeEndPx != null &&
            hingeStartPx > 0 &&
            hingeEndPx > hingeStartPx &&
            hingeEndPx < safeTotal
    if (hasValidHinge) {
        return DishTwoPaneBounds(
            listWidthPx = hingeStartPx,
            detailStartPx = hingeEndPx,
            detailWidthPx = (safeTotal - hingeEndPx).coerceAtLeast(0),
            dividerCenterPx = (hingeStartPx + hingeEndPx) / 2,
            hingeLocked = true,
        )
    }
    val safeSpacer = spacerPx.coerceIn(0, safeTotal)
    val available = (safeTotal - safeSpacer).coerceAtLeast(0)
    val clampedMin = minListWidthPx.coerceIn(0, available)
    val clampedMax = maxListWidthPx.coerceIn(clampedMin, available)
    val listWidth = preferredListWidthPx.coerceIn(clampedMin, clampedMax)
    val detailStart = listWidth + safeSpacer
    return DishTwoPaneBounds(
        listWidthPx = listWidth,
        detailStartPx = detailStart,
        detailWidthPx = (safeTotal - detailStart).coerceAtLeast(0),
        dividerCenterPx = listWidth + safeSpacer / 2,
        hingeLocked = false,
    )
}

internal fun dishNormalizedAnchorWidthsPx(
    anchorWidthsPx: IntArray,
    minListWidthPx: Int,
    maxListWidthPx: Int,
): IntArray {
    val safeMax = maxOf(minListWidthPx, maxListWidthPx)
    return anchorWidthsPx
        .map { width -> width.coerceIn(minListWidthPx, safeMax) }
        .sorted()
        .distinct()
        .toIntArray()
}

internal fun dishNearestAnchorWidthPx(
    currentWidthPx: Int,
    anchorWidthsPx: IntArray,
): Int {
    if (anchorWidthsPx.isEmpty()) return currentWidthPx
    var best = anchorWidthsPx[0]
    var bestDist = abs(currentWidthPx - best)
    for (i in 1 until anchorWidthsPx.size) {
        val candidate = anchorWidthsPx[i]
        val dist = abs(currentWidthPx - candidate)
        if (dist < bestDist) {
            best = candidate
            bestDist = dist
        }
    }
    return best
}

val DISH_LIST_PANE_PREFERRED_WIDTH: Dp = 380.dp
val DISH_LIST_PANE_MIN_WIDTH: Dp = DishLayout.cardMinWidth + DishSpace.pageInset * 2

val DISH_PANE_EXPANSION_ANCHORS: List<DishPaneExpansionAnchor> =
    listOf(
        DishPaneExpansionAnchor.OffsetFromStart(DISH_LIST_PANE_MIN_WIDTH),
        DishPaneExpansionAnchor.OffsetFromStart(DISH_LIST_PANE_PREFERRED_WIDTH),
        DishPaneExpansionAnchor.Proportion(0.50f),
    )

internal const val INITIAL_PANE_ANCHOR_INDEX = 1

internal fun dishListPaneWidthForAnchor(
    anchor: DishPaneExpansionAnchor,
    viewportWidth: Dp,
): Dp =
    when (anchor) {
        is DishPaneExpansionAnchor.OffsetFromStart -> anchor.offset
        is DishPaneExpansionAnchor.Proportion -> viewportWidth * anchor.proportion
    }

internal fun dishListCardInnerWidth(
    paneWidth: Dp,
    pageInset: Dp = DishSpace.pageInset,
): Dp = (paneWidth - pageInset * 2).coerceAtLeast(0.dp)

private const val MAX_LIST_PANE_PROPORTION = 0.50f
private const val SLOT_LIST_PANE = "dish_two_pane_list"
private const val SLOT_DETAIL_PANE = "dish_two_pane_detail"
private const val SLOT_DRAG_HANDLE = "dish_two_pane_handle"
private val DRAG_HANDLE_REST_WIDTH = 4.dp
private val DRAG_HANDLE_ACTIVE_WIDTH = 6.dp
private val DRAG_HANDLE_HEIGHT = 48.dp
