// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneExpansionAnchor
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
class DishTopAppBarAndListDetailTest {
    @Test
    fun `MediumTopAppBar is strictly gated OFF in CompactHeight and when title is suppressed`() {
        val portraitPhone = dishWindowMetricsFor(width = 390.dp, height = 844.dp)
        val landscapePhone = dishWindowMetricsFor(width = 850.dp, height = 390.dp)
        val tablet = dishWindowMetricsFor(width = 1024.dp, height = 768.dp)

        assertTrue(dishUsesMediumTopAppBar(portraitPhone, showTitle = true))
        assertFalse(dishUsesMediumTopAppBar(portraitPhone, showTitle = false))
        assertFalse(dishUsesMediumTopAppBar(landscapePhone, showTitle = true))
        assertTrue(dishUsesMediumTopAppBar(tablet, showTitle = true))
    }

    @Test
    fun `zero-resize medium top bar collapse fraction and title alphas interpolate smoothly across scroll`() {
        assertEquals(0f, dishTopBarCollapseFraction(0, 0, thresholdPx = 120f), 1e-5f)
        assertEquals(0.5f, dishTopBarCollapseFraction(0, 60, thresholdPx = 120f), 1e-5f)
        assertEquals(1f, dishTopBarCollapseFraction(0, 120, thresholdPx = 120f), 1e-5f)
        assertEquals(1f, dishTopBarCollapseFraction(1, 0, thresholdPx = 120f), 1e-5f)

        assertEquals(0f, dishCollapsedTitleAlpha(0f), 1e-5f)
        assertEquals(0f, dishCollapsedTitleAlpha(0.4f), 1e-5f)
        assertEquals(1f, dishCollapsedTitleAlpha(1f), 1e-5f)

        assertEquals(1f, dishExpandedTitleAlpha(0f), 1e-5f)
        assertEquals(0f, dishExpandedTitleAlpha(0.75f), 1e-5f)
        assertEquals(0f, dishExpandedTitleAlpha(1f), 1e-5f)
    }

    @Test
    fun `DishOverlayTopBarState translates in CompactHeight and stays pinned in regular height`() {
        val compactState = DishOverlayTopBarState(collapsible = true).apply { barHeightPx = 192f }
        compactState.onPreScrollDelta(-80f)
        assertEquals(-80f, compactState.barOffsetPx.floatValue, 1e-4f)
        compactState.onPreScrollDelta(-200f)
        assertEquals(-192f, compactState.barOffsetPx.floatValue, 1e-4f)
        compactState.onPreScrollDelta(50f)
        assertEquals(-142f, compactState.barOffsetPx.floatValue, 1e-4f)
        compactState.onPostScroll(consumedY = -120f, availableY = 0f)
        assertEquals(-120f, compactState.contentScrollPx.floatValue, 1e-4f)
        compactState.onPostScroll(consumedY = 0f, availableY = 24f)
        assertEquals(0f, compactState.contentScrollPx.floatValue, 1e-4f)
        assertEquals(0f, compactState.barOffsetPx.floatValue, 1e-4f)

        val pinnedState = DishOverlayTopBarState(collapsible = false).apply { barHeightPx = 192f }
        pinnedState.onPreScrollDelta(-100f)
        assertEquals(0f, pinnedState.barOffsetPx.floatValue, 1e-4f)
    }

    @Test
    fun `dishPaneScaffoldDirective enforces 2D two-pane gate, 380dp preferred width, and book hinge avoidance`() {
        val phone = dishWindowMetricsFor(width = 412.dp, height = 915.dp)
        val landscapePhone = dishWindowMetricsFor(width = 880.dp, height = 412.dp)
        val bookFoldable = dishWindowMetricsFor(width = 900.dp, height = 720.dp)
        val hinge = dishBookHingeBounds(isBookPosture = true, leftPx = 440f, topPx = 0f, rightPx = 460f, bottomPx = 720f)

        val phoneDirective = dishPaneScaffoldDirective(phone, hinge)
        assertEquals(1, phoneDirective.maxHorizontalPartitions)
        assertEquals(emptyList<Rect>(), phoneDirective.excludedBounds)

        val landscapeDirective = dishPaneScaffoldDirective(landscapePhone, hinge)
        assertEquals(1, landscapeDirective.maxHorizontalPartitions)
        assertEquals(emptyList<Rect>(), landscapeDirective.excludedBounds)

        val foldableDirective = dishPaneScaffoldDirective(bookFoldable, hinge)
        assertEquals(2, foldableDirective.maxHorizontalPartitions)
        assertEquals(380.dp, foldableDirective.defaultPanePreferredWidth)
        assertEquals(hinge.rects, foldableDirective.excludedBounds)
    }

    @Test
    fun `dishListDetailScaffoldValue reflects two-pane and single-pane selection cleanly`() {
        val singleDir = dishPaneScaffoldDirective(dishWindowMetricsFor(400.dp, 800.dp))
        val twoDir = dishPaneScaffoldDirective(dishWindowMetricsFor(960.dp, 720.dp))

        val singleList = dishListDetailScaffoldValue(singleDir, hasSelection = false)
        assertEquals(PaneAdaptedValue.Hidden, singleList.primary)
        assertEquals(PaneAdaptedValue.Expanded, singleList.secondary)

        val singleDetail = dishListDetailScaffoldValue(singleDir, hasSelection = true)
        assertEquals(PaneAdaptedValue.Expanded, singleDetail.primary)
        assertEquals(PaneAdaptedValue.Hidden, singleDetail.secondary)

        val twoPane = dishListDetailScaffoldValue(twoDir, hasSelection = false)
        assertEquals(PaneAdaptedValue.Expanded, twoPane.primary)
        assertEquals(PaneAdaptedValue.Expanded, twoPane.secondary)
    }

    @Test
    fun `pane drag anchor floor and initial anchor honor Dish 328dp card minimum at 840dp`() {
        assertTrue(DISH_LIST_PANE_MIN_WIDTH >= DishLayout.cardMinWidth)
        assertEquals(360.dp, DISH_LIST_PANE_MIN_WIDTH)
        assertEquals(PaneExpansionAnchor.Offset.fromStart(360.dp), DISH_PANE_EXPANSION_ANCHORS[0])
        assertEquals(PaneExpansionAnchor.Offset.fromStart(380.dp), DISH_PANE_EXPANSION_ANCHORS[INITIAL_PANE_ANCHOR_INDEX])
        assertEquals(PaneExpansionAnchor.Proportion(0.50f), DISH_PANE_EXPANSION_ANCHORS[2])

        val postRailViewport = 760.dp
        val fullViewport = 840.dp
        for (anchor in DISH_PANE_EXPANSION_ANCHORS) {
            val postRailInner = dishListCardInnerWidth(dishListPaneWidthForAnchor(anchor, postRailViewport))
            val fullInner = dishListCardInnerWidth(dishListPaneWidthForAnchor(anchor, fullViewport))
            assertTrue("Expected >= 328dp at 760dp post-rail, got $postRailInner", postRailInner >= DishLayout.cardMinWidth)
            assertTrue("Expected >= 328dp at 840dp viewport, got $fullInner", fullInner >= DishLayout.cardMinWidth)
        }
    }

    @Test
    fun `single-pass DishSegmentedChoice joins fitting 2-3 options and wraps wide or 4-plus options`() {
        // 3 short options fit inside 360px -> equal-width joined bar with exact width coverage.
        val joinedThree =
            dishSolveAdaptiveSegments(
                naturalWidths = intArrayOf(90, 100, 110),
                itemHeights = intArrayOf(48, 48, 48),
                maxWidthPx = 361,
                chipHGapPx = 6,
                chipVGapPx = 4,
            )
        assertTrue(joinedThree.joined)
        assertEquals(361, joinedThree.width)
        assertEquals(listOf(121, 120, 120), joinedThree.itemW.toList())
        assertEquals(listOf(0, 121, 241), joinedThree.itemX.toList())

        // 3 expanded en-XA or 200%-font options exceed equal-share width -> wrap into chip rows.
        val wrappedThree =
            dishSolveAdaptiveSegments(
                naturalWidths = intArrayOf(150, 160, 140),
                itemHeights = intArrayOf(56, 56, 56),
                maxWidthPx = 340,
                chipHGapPx = 8,
                chipVGapPx = 6,
            )
        assertFalse(wrappedThree.joined)
        assertEquals(listOf(0, 158, 0), wrappedThree.itemX.toList())
        assertEquals(listOf(0, 0, 62), wrappedThree.itemY.toList())

        // 5 options always wrap cleanly into chip rows regardless of container width.
        val wrappedFive =
            dishSolveAdaptiveSegments(
                naturalWidths = intArrayOf(70, 70, 70, 70, 70),
                itemHeights = intArrayOf(48, 48, 48, 48, 48),
                maxWidthPx = 600,
                chipHGapPx = 8,
                chipVGapPx = 6,
            )
        assertFalse(wrappedFive.joined)
        assertEquals(0, wrappedFive.itemY.max())

        // Split-pane tablet detail width calculation stays intact.
        val tablet840 = dishWindowMetricsFor(width = 840.dp, height = 720.dp)
        assertEquals(372.dp, dishDetailPaneMaxWidth(tablet840))
    }

    @Test
    fun `dishSolveWrapRow places single-row and multi-row items with exact spacing`() {
        val singleRow =
            dishSolveWrapRow(
                itemWidths = intArrayOf(80, 90, 70),
                itemHeights = intArrayOf(40, 48, 40),
                maxWidth = 300,
                horizontalGapPx = 10,
                verticalGapPx = 8,
            )
        assertEquals(1, singleRow.rowCount)
        assertEquals(260, singleRow.width)
        assertEquals(48, singleRow.height)
        assertEquals(listOf(0, 90, 190), singleRow.itemX.toList())

        val wrapped =
            dishSolveWrapRow(
                itemWidths = intArrayOf(120, 120, 100),
                itemHeights = intArrayOf(40, 48, 44),
                maxWidth = 260,
                horizontalGapPx = 12,
                verticalGapPx = 8,
            )
        assertEquals(2, wrapped.rowCount)
        assertEquals(252, wrapped.width)
        assertEquals(100, wrapped.height)
        assertEquals(listOf(0, 132, 0), wrapped.itemX.toList())
        assertEquals(listOf(0, 0, 1), wrapped.itemRow.toList())
        assertEquals(listOf(0, 56), wrapped.rowY.take(wrapped.rowCount))
    }

    @Test
    fun `dishCardShapeFor returns cohesive segmented corners for grouped Settings cards`() {
        assertEquals(DishShape.card, dishCardShapeFor(DishCardGroupPosition.SINGLE))
        assertEquals(
            RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomEnd = 4.dp, bottomStart = 4.dp),
            dishCardShapeFor(DishCardGroupPosition.TOP),
        )
        assertEquals(RoundedCornerShape(4.dp), dishCardShapeFor(DishCardGroupPosition.MIDDLE))
        assertEquals(
            RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomEnd = 12.dp, bottomStart = 12.dp),
            dishCardShapeFor(DishCardGroupPosition.BOTTOM),
        )
    }

    @Test
    fun `dishSegmentShapeFor uses square interior corners when joined and full control radius when wrapped`() {
        assertEquals(
            RoundedCornerShape(topStart = 10.dp, topEnd = 0.dp, bottomEnd = 0.dp, bottomStart = 10.dp),
            dishSegmentShapeFor(joined = true, index = 0, count = 3),
        )
        assertEquals(RectangleShape, dishSegmentShapeFor(joined = true, index = 1, count = 3))
        assertEquals(
            RoundedCornerShape(topStart = 0.dp, topEnd = 10.dp, bottomEnd = 10.dp, bottomStart = 0.dp),
            dishSegmentShapeFor(joined = true, index = 2, count = 3),
        )
        assertEquals(DishShape.control, dishSegmentShapeFor(joined = false, index = 0, count = 3))
        assertEquals(DishShape.control, dishSegmentShapeFor(joined = false, index = 1, count = 3))
        assertEquals(DishShape.control, dishSegmentShapeFor(joined = true, index = 0, count = 1))
    }
}
