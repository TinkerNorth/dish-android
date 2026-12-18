// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneExpansionAnchor
import androidx.compose.ui.geometry.Rect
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
        assertEquals(hinge, foldableDirective.excludedBounds)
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
    fun `DishSegmentedChoice wraps cleanly using split-pane detail and modal-sheet container widths`() {
        assertFalse(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 6, availableWidthDp = 360f, fontScale = 1.0f))
        assertFalse(dishShouldWrapSegmentedChoice(optionCount = 2, maxLabelChars = 11, availableWidthDp = 360f, fontScale = 1.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 5, maxLabelChars = 5, availableWidthDp = 600f, fontScale = 1.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 6, availableWidthDp = 600f, fontScale = 2.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 18, availableWidthDp = 340f, fontScale = 1.0f))

        // Split-pane tablet (840dp): 80dp rail + 380dp list + 8dp gap leaves 372dp detail container,
        // so 3 expanded en-XA Trackpad options wrap instead of clipping against full window width.
        val tablet840 = dishWindowMetricsFor(width = 840.dp, height = 720.dp)
        val detailWidth = dishDetailPaneMaxWidth(tablet840)
        assertEquals(372.dp, detailWidth)
        val detailAvailable = dishSegmentedAvailableWidthDp(tablet840, maxContainerWidth = detailWidth)
        assertTrue(
            dishShouldWrapSegmentedChoice(
                optionCount = 3,
                maxLabelChars = 14,
                availableWidthDp = detailAvailable,
                fontScale = 1.0f,
            ),
        )

        // Modal bottom sheet on compact phone (360dp) capped at sheetMaxWidth wraps en-XA host picks.
        val phone360 = dishWindowMetricsFor(width = 360.dp, height = 800.dp)
        val sheetAvailable =
            dishSegmentedAvailableWidthDp(
                metrics = phone360,
                maxContainerWidth = DishLayout.sheetMaxWidth,
                horizontalChromeInset = 32.dp,
            )
        assertTrue(
            dishShouldWrapSegmentedChoice(
                optionCount = 2,
                maxLabelChars = 20,
                availableWidthDp = sheetAvailable,
                fontScale = 1.0f,
            ),
        )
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
}
