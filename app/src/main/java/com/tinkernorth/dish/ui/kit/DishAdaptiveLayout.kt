// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace

@Immutable
enum class DishWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
    LARGE,
    XLARGE,
}

@Immutable
enum class DishHeightClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

@Immutable
enum class DishNavChromeKind {
    BOTTOM_BAR,
    COMPACT_BOTTOM_BAR,
    NAVIGATION_RAIL,
}

/**
 * D-080 2D adaptive viewport model derived from actual window dp bounds (`WidthClass × HeightClass`).
 */
@Immutable
data class DishWindowMetrics(
    val width: Dp,
    val height: Dp,
    val widthClass: DishWidthClass,
    val heightClass: DishHeightClass,
) {
    val isCompactHeight: Boolean get() = heightClass == DishHeightClass.COMPACT

    val navChromeKind: DishNavChromeKind
        get() =
            when {
                widthClass != DishWidthClass.COMPACT -> DishNavChromeKind.NAVIGATION_RAIL
                isCompactHeight -> DishNavChromeKind.COMPACT_BOTTOM_BAR
                else -> DishNavChromeKind.BOTTOM_BAR
            }

    val supportsTwoPane: Boolean
        get() = dishSupportsTwoPane(width, height)

    val supportsSideBySidePairing: Boolean
        get() = isCompactHeight && width >= DishLayout.windowMedium

    val pageInset: Dp
        get() = if (widthClass == DishWidthClass.COMPACT) DishSpace.pageInset else DishSpace.pageInsetMedium

    /**
     * Horizontal inset for list panes in master-detail screens (D-080 Law 1/Law 2):
     * keeps `16 dp` (`DishSpace.pageInset`) inside two-pane split list columns so cards in
     * `~360–380 dp` columns stay `>= 328 dp` (`DishLayout.cardMinWidth`).
     */
    val listPanePageInset: Dp
        get() = if (supportsTwoPane) DishSpace.pageInset else pageInset
}

val LocalDishWindowMetrics = compositionLocalOf<DishWindowMetrics?> { null }

/**
 * True when running on a television form factor (Google TV, Android TV, Fire TV) per D-92.
 * Supplied at each Activity Compose root so screens and kit controls adapt without changing
 * baseline-profiled composable signatures.
 */
val LocalIsTelevision = compositionLocalOf { false }

/**
 * Measured vertical space occluded by the overlaid floating bottom session dock (D-82) so
 * scrollable lists clear it completely at rest while scrolling right behind it mid-scroll.
 */
val LocalDishBottomChromeClearance = compositionLocalOf { ZeroDishBottomChromeClearance }

/**
 * Measured post-rail, post-cutout inner content canvas width published by `DishChromeMeasurePolicy`
 * so multi-column grids compute breakpoints from actual available space (LH-AND-09) without
 * recomposing the shell chrome provider.
 */
val LocalDishCanvasWidth = compositionLocalOf { UnmeasuredDishCanvasWidth }

/**
 * Window-space vertical hinge rectangles for book-posture foldables (provided from
 * `FoldAwareSession` when `Posture.Book` is active) wrapped in immutable [DishHingeBounds] so
 * `DishTwoPaneListDetailScaffold` avoids placing content across the physical fold.
 */
val LocalDishHingeBounds = compositionLocalOf { EmptyDishHingeBounds }

/**
 * Pure conversion from vertical book-posture hinge pixel bounds to [DishHingeBounds] passed to
 * `DishPaneScaffoldDirective.excludedBounds`.
 */
fun dishBookHingeBounds(
    isBookPosture: Boolean,
    leftPx: Float,
    topPx: Float,
    rightPx: Float,
    bottomPx: Float,
): DishHingeBounds =
    if (isBookPosture && rightPx > leftPx && bottomPx > topPx) {
        DishHingeBounds(listOf(Rect(left = leftPx, top = topPx, right = rightPx, bottom = bottomPx)))
    } else {
        EmptyDishHingeBounds
    }

/**
 * Resolves [DishWindowMetrics] from actual window width and height in dp (D-080).
 */
fun dishWindowMetricsFor(
    width: Dp,
    height: Dp,
): DishWindowMetrics {
    val widthClass =
        when {
            width < DishLayout.windowMedium -> DishWidthClass.COMPACT
            width < DishLayout.windowExpanded -> DishWidthClass.MEDIUM
            width < DishLayout.windowLarge -> DishWidthClass.EXPANDED
            width < DishLayout.windowXlarge -> DishWidthClass.LARGE
            else -> DishWidthClass.XLARGE
        }
    val heightClass =
        when {
            height < DishLayout.windowHeightCompact -> DishHeightClass.COMPACT
            height < DishLayout.windowHeightMedium -> DishHeightClass.MEDIUM
            else -> DishHeightClass.EXPANDED
        }
    return DishWindowMetrics(
        width = width,
        height = height,
        widthClass = widthClass,
        heightClass = heightClass,
    )
}

/**
 * D-080 Law 2 strict 2D two-pane gate: requires both `>= 840 dp` width AND `>= 480 dp` height.
 */
fun dishSupportsTwoPane(
    availableWidth: Dp,
    availableHeight: Dp,
): Boolean = availableWidth >= DishLayout.windowExpanded && availableHeight >= DishLayout.windowHeightCompact

/**
 * D-080 Law 1 content-space grid formula derived strictly from measured available canvas width:
 * `clamp(floor((availableCanvasWidth + cardGap) / (cardMinWidth + cardGap)), 1, maxColumns)`.
 */
fun dishGridColumnsFor(
    availableContentWidth: Dp,
    maxColumns: Int,
    cardMinWidth: Dp = DishLayout.cardMinWidth,
    cardGap: Dp = DishSpace.cardGap,
): Int {
    val cappedWidth = minOf(availableContentWidth, DishLayout.contentMaxGrid)
    val track = cardMinWidth.value + cardGap.value
    if (track <= 0f) return 1
    val raw = ((cappedWidth.value + cardGap.value) / track).toInt()
    return raw.coerceIn(1, maxColumns.coerceAtLeast(1))
}

/**
 * Deterministic non-scrolling vertical chrome height for the D-080 Law 2 `<= 28%` budget check.
 * In `CompactHeight`, `DishUpdateChip` folds into the scrolling top header row (`0 dp` pinned),
 * phone landscape (`width >= 600 dp`) uses a side `NavigationRail` (`0 dp` vertical), and
 * `CompactWidth × CompactHeight` uses the `56 dp` compact bottom bar.
 */
fun dishNonScrollingVerticalChromeHeight(
    metrics: DishWindowMetrics,
    sessionBarVisible: Boolean,
    updateChipVisible: Boolean,
): Dp {
    val navBarHeight =
        when (metrics.navChromeKind) {
            DishNavChromeKind.NAVIGATION_RAIL -> 0.dp
            DishNavChromeKind.COMPACT_BOTTOM_BAR -> COMPACT_BOTTOM_BAR_HEIGHT
            DishNavChromeKind.BOTTOM_BAR -> STANDARD_BOTTOM_BAR_HEIGHT
        }
    val sessionHeight =
        if (!sessionBarVisible) {
            0.dp
        } else if (metrics.isCompactHeight) {
            COMPACT_SESSION_BAR_HEIGHT + COMPACT_DOCK_VERTICAL_PADDING
        } else {
            REGULAR_SESSION_BAR_HEIGHT + REGULAR_DOCK_VERTICAL_PADDING
        }
    val pinnedUpdateHeight =
        if (updateChipVisible && !metrics.isCompactHeight) {
            REGULAR_UPDATE_CHIP_HEIGHT
        } else {
            0.dp
        }
    return navBarHeight + sessionHeight + pinnedUpdateHeight
}

@Composable
fun currentDishWindowMetrics(
    fallbackWidth: Dp,
    fallbackHeight: Dp,
): DishWindowMetrics = LocalDishWindowMetrics.current ?: dishWindowMetricsFor(fallbackWidth, fallbackHeight)

@Composable
fun currentDishWindowMetrics(): DishWindowMetrics {
    LocalDishWindowMetrics.current?.let { return it }
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return with(density) { dishWindowMetricsFor(size.width.toDp(), size.height.toDp()) }
}

/**
 * Computes the D-84.1 maximum body height
 * (`viewportHeight - topSafeInset - max(bottomSafeInset, imeBottomInset) - topClearance - dragHandleHeight`)
 * for modal bottom sheets after bottom/cutout/IME padding has been applied.
 */
fun dishBoundedSheetMaxHeight(
    viewportHeight: Dp,
    topSafeInset: Dp,
    bottomSafeInset: Dp,
    imeBottomInset: Dp,
    topClearance: Dp = DishSpace.sectionGap,
    dragHandleHeight: Dp = 0.dp,
): Dp {
    val occludedBottom = maxOf(bottomSafeInset, imeBottomInset)
    val available = viewportHeight - topSafeInset - occludedBottom - topClearance - dragHandleHeight
    return available.coerceAtLeast(MIN_BOUNDED_SHEET_HEIGHT)
}

/**
 * Layout-phase maximum height cap for modal bottom sheets (D-84.1).
 * Reads `WindowInsets` (`statusBars`, `navigationBars`, `displayCutout`, `ime`) strictly inside
 * [MeasureScope.measure] so IME open/close animations trigger **0 recompositions**.
 */
@Composable
fun Modifier.dishBoundedSheetHeight(hasDragHandle: Boolean = true): Modifier {
    val metrics = currentDishWindowMetrics()
    val statusBars = WindowInsets.statusBars
    val navigationBars = WindowInsets.navigationBars
    val displayCutout = WindowInsets.displayCutout
    val ime = WindowInsets.ime
    val dragHandleHeight = if (hasDragHandle) SHEET_DRAG_HANDLE_HEIGHT else 0.dp
    return this.then(
        DishBoundedSheetHeightElement(
            viewportHeight = metrics.height,
            statusBars = statusBars,
            navigationBars = navigationBars,
            displayCutout = displayCutout,
            ime = ime,
            dragHandleHeight = dragHandleHeight,
        ),
    )
}

private data class DishBoundedSheetHeightElement(
    val viewportHeight: Dp,
    val statusBars: WindowInsets,
    val navigationBars: WindowInsets,
    val displayCutout: WindowInsets,
    val ime: WindowInsets,
    val dragHandleHeight: Dp,
) : ModifierNodeElement<DishBoundedSheetHeightNode>() {
    override fun create(): DishBoundedSheetHeightNode =
        DishBoundedSheetHeightNode(
            viewportHeight = viewportHeight,
            statusBars = statusBars,
            navigationBars = navigationBars,
            displayCutout = displayCutout,
            ime = ime,
            dragHandleHeight = dragHandleHeight,
        )

    override fun update(node: DishBoundedSheetHeightNode) {
        node.viewportHeight = viewportHeight
        node.statusBars = statusBars
        node.navigationBars = navigationBars
        node.displayCutout = displayCutout
        node.ime = ime
        node.dragHandleHeight = dragHandleHeight
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dishBoundedSheetHeight"
        properties["viewportHeight"] = viewportHeight
        properties["dragHandleHeight"] = dragHandleHeight
    }
}

private class DishBoundedSheetHeightNode(
    var viewportHeight: Dp,
    var statusBars: WindowInsets,
    var navigationBars: WindowInsets,
    var displayCutout: WindowInsets,
    var ime: WindowInsets,
    var dragHandleHeight: Dp,
) : Modifier.Node(),
    LayoutModifierNode {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val topSafePx = maxOf(statusBars.getTop(this), displayCutout.getTop(this))
        val bottomSafePx = maxOf(navigationBars.getBottom(this), displayCutout.getBottom(this))
        val imeBottomPx = ime.getBottom(this)
        val maxHeightPx =
            dishBoundedSheetMaxHeight(
                viewportHeight = viewportHeight,
                topSafeInset = topSafePx.toDp(),
                bottomSafeInset = bottomSafePx.toDp(),
                imeBottomInset = imeBottomPx.toDp(),
                dragHandleHeight = dragHandleHeight,
            ).roundToPx()
        val cappedMaxHeight = minOf(constraints.maxHeight, maxHeightPx).coerceAtLeast(constraints.minHeight)
        val placeable = measurable.measure(constraints.copy(maxHeight = cappedMaxHeight))
        return layout(placeable.width, placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }
}

private val MIN_BOUNDED_SHEET_HEIGHT: Dp = 120.dp
val SHEET_DRAG_HANDLE_HEIGHT: Dp = 48.dp

val COMPACT_BOTTOM_BAR_HEIGHT: Dp = 56.dp
val STANDARD_BOTTOM_BAR_HEIGHT: Dp = 80.dp
val COMPACT_SESSION_BAR_HEIGHT: Dp = 44.dp
val COMPACT_DOCK_VERTICAL_PADDING: Dp = 4.dp
val REGULAR_SESSION_BAR_HEIGHT: Dp = 72.dp
val REGULAR_DOCK_VERTICAL_PADDING: Dp = 16.dp
val REGULAR_UPDATE_CHIP_HEIGHT: Dp = 64.dp
const val COMPACT_HEIGHT_CHROME_BUDGET_RATIO: Float = 0.28f
