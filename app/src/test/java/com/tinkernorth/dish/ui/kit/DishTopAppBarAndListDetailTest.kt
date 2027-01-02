// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertEquals(emptyList<Rect>(), phoneDirective.excludedBounds.rects)

        val landscapeDirective = dishPaneScaffoldDirective(landscapePhone, hinge)
        assertEquals(1, landscapeDirective.maxHorizontalPartitions)
        assertEquals(emptyList<Rect>(), landscapeDirective.excludedBounds.rects)

        val foldableDirective = dishPaneScaffoldDirective(bookFoldable, hinge)
        assertEquals(2, foldableDirective.maxHorizontalPartitions)
        assertEquals(380.dp, foldableDirective.defaultPanePreferredWidth)
        assertEquals(hinge.rects, foldableDirective.excludedBounds.rects)
    }

    @Test
    fun `dishListDetailScaffoldValue reflects two-pane and single-pane selection cleanly`() {
        val singleDir = dishPaneScaffoldDirective(dishWindowMetricsFor(400.dp, 800.dp))
        val twoDir = dishPaneScaffoldDirective(dishWindowMetricsFor(960.dp, 720.dp))

        val singleList = dishListDetailScaffoldValue(singleDir, hasSelection = false)
        assertEquals(DishPaneAdaptedValue.Hidden, singleList.primary)
        assertEquals(DishPaneAdaptedValue.Expanded, singleList.secondary)

        val singleDetail = dishListDetailScaffoldValue(singleDir, hasSelection = true)
        assertEquals(DishPaneAdaptedValue.Expanded, singleDetail.primary)
        assertEquals(DishPaneAdaptedValue.Hidden, singleDetail.secondary)

        val twoPane = dishListDetailScaffoldValue(twoDir, hasSelection = false)
        assertEquals(DishPaneAdaptedValue.Expanded, twoPane.primary)
        assertEquals(DishPaneAdaptedValue.Expanded, twoPane.secondary)
    }

    @Test
    fun `pane drag anchor floor and initial anchor honor Dish 328dp card minimum at 840dp`() {
        assertTrue(DISH_LIST_PANE_MIN_WIDTH >= DishLayout.cardMinWidth)
        assertEquals(360.dp, DISH_LIST_PANE_MIN_WIDTH)
        assertEquals(DishPaneExpansionAnchor.OffsetFromStart(360.dp), DISH_PANE_EXPANSION_ANCHORS[0])
        assertEquals(DishPaneExpansionAnchor.OffsetFromStart(380.dp), DISH_PANE_EXPANSION_ANCHORS[1])
        assertEquals(DishPaneExpansionAnchor.Proportion(0.50f), DISH_PANE_EXPANSION_ANCHORS[2])

        val postRailViewport = 760.dp
        val fullViewport = 840.dp
        for (anchor in DISH_PANE_EXPANSION_ANCHORS) {
            val postRailInner = (dishListPaneWidthForAnchor(anchor, postRailViewport) - DishSpace.pageInset * 2).coerceAtLeast(0.dp)
            val fullInner = (dishListPaneWidthForAnchor(anchor, fullViewport) - DishSpace.pageInset * 2).coerceAtLeast(0.dp)
            assertTrue("Expected >= 328dp at 760dp post-rail, got $postRailInner", postRailInner >= DishLayout.cardMinWidth)
            assertTrue("Expected >= 328dp at 840dp viewport, got $fullInner", fullInner >= DishLayout.cardMinWidth)
        }
    }

    @Test
    fun `pure Foundation two-pane bounds clamp drag splits, snap anchors, and avoid book hinges`() {
        val standard =
            dishResolveTwoPaneBounds(
                totalWidthPx = 1000,
                spacerPx = 16,
                minListWidthPx = 360,
                maxListWidthPx = 500,
                preferredListWidthPx = 380,
            )
        assertFalse(standard.hingeLocked)
        assertEquals(380, standard.listWidthPx)
        assertEquals(396, standard.detailStartPx)
        assertEquals(604, standard.detailWidthPx)
        assertEquals(388, standard.dividerCenterPx)

        val clampedLow =
            dishResolveTwoPaneBounds(
                totalWidthPx = 1000,
                spacerPx = 16,
                minListWidthPx = 360,
                maxListWidthPx = 500,
                preferredListWidthPx = 200,
            )
        assertEquals(360, clampedLow.listWidthPx)

        val clampedHigh =
            dishResolveTwoPaneBounds(
                totalWidthPx = 1000,
                spacerPx = 16,
                minListWidthPx = 360,
                maxListWidthPx = 500,
                preferredListWidthPx = 720,
            )
        assertEquals(500, clampedHigh.listWidthPx)

        val hinged =
            dishResolveTwoPaneBounds(
                totalWidthPx = 900,
                spacerPx = 16,
                minListWidthPx = 360,
                maxListWidthPx = 450,
                preferredListWidthPx = 380,
                hingeLocalLeftPx = 440,
                hingeLocalRightPx = 460,
            )
        assertTrue(hinged.hingeLocked)
        assertEquals(440, hinged.listWidthPx)
        assertEquals(460, hinged.detailStartPx)
        assertEquals(440, hinged.detailWidthPx)

        val anchors = intArrayOf(360, 380, 500)
        assertEquals(360, dishNearestAnchorWidthPx(365, anchors))
        assertEquals(380, dishNearestAnchorWidthPx(410, anchors))
        assertEquals(500, dishNearestAnchorWidthPx(460, anchors))
    }

    @Test
    fun `DishPaneDragHandle reverses horizontal drag in RTL so divider tracks finger direction`() {
        val splitState = DishTwoPaneSplitState()
        splitState.updateConstraints(
            defaultPx = 380,
            minPx = 360,
            maxPx = 500,
            anchorsPx = intArrayOf(360, 380, 500),
        )
        assertFalse(splitState.isDragReversed(LayoutDirection.Ltr))
        assertTrue(splitState.isDragReversed(LayoutDirection.Rtl))

        // In RTL the list pane sits on the physical right edge: dragging left (negative physical X)
        // widens the list pane, and dragging right (positive physical X) narrows it.
        splitState.onPhysicalDragDelta(physicalDeltaPx = -40f, layoutDirection = LayoutDirection.Rtl)
        assertEquals(420, splitState.currentPreferredWidthPx(380))

        splitState.onPhysicalDragDelta(physicalDeltaPx = 60f, layoutDirection = LayoutDirection.Rtl)
        assertEquals(360, splitState.currentPreferredWidthPx(380))

        // In LTR dragging right widens the list pane.
        splitState.onPhysicalDragDelta(physicalDeltaPx = 50f, layoutDirection = LayoutDirection.Ltr)
        assertEquals(410, splitState.currentPreferredWidthPx(380))
    }

    @Test
    fun `book-foldable hinge avoidance excludes the physical hinge rect in RTL`() {
        // Asymmetric RTL hinge: 980px window with 80px rail on the physical right -> scaffold spans
        // physical [0, 900] while physical vertical hinge lies at [480, 500].
        val totalWidth = 900
        val physicalHingeLeft = 480
        val physicalHingeRight = 500
        val bounds =
            dishResolveTwoPaneBounds(
                totalWidthPx = totalWidth,
                spacerPx = 16,
                minListWidthPx = 360,
                maxListWidthPx = 450,
                preferredListWidthPx = 380,
                hingeLocalLeftPx = physicalHingeLeft,
                hingeLocalRightPx = physicalHingeRight,
                layoutDirection = LayoutDirection.Rtl,
            )
        assertTrue(bounds.hingeLocked)
        assertEquals(400, bounds.listWidthPx)
        assertEquals(420, bounds.detailStartPx)
        assertEquals(480, bounds.detailWidthPx)

        // Compose placeRelative mirrors start-relative coordinates in RTL:
        // physicalLeft = totalWidth - startOffset - width, physicalRight = totalWidth - startOffset.
        val listPhysicalLeft = totalWidth - 0 - bounds.listWidthPx
        val listPhysicalRight = totalWidth - 0
        val detailPhysicalLeft = totalWidth - bounds.detailStartPx - bounds.detailWidthPx
        val detailPhysicalRight = totalWidth - bounds.detailStartPx

        assertEquals(500, listPhysicalLeft)
        assertEquals(900, listPhysicalRight)
        assertEquals(0, detailPhysicalLeft)
        assertEquals(480, detailPhysicalRight)
        assertTrue("RTL list pane must start at or after physical hinge right", listPhysicalLeft >= physicalHingeRight)
        assertTrue("RTL detail pane must end at or before physical hinge left", detailPhysicalRight <= physicalHingeLeft)
    }

    @Test
    fun `DishTwoPaneSplitState cycleAnchor normalizes clamped anchors at 759dp and 740dp without looping`() {
        // 840dp tablet minus 80dp rail and 1dp hairline = 759dp: raw anchors [360, 380, 380] -> [360, 380].
        val split759 = DishTwoPaneSplitState()
        split759.updateConstraints(
            defaultPx = 380,
            minPx = 360,
            maxPx = 380,
            anchorsPx = intArrayOf(360, 380, 380),
        )
        assertEquals(listOf(360, 380), split759.currentAnchorWidthsPx().toList())
        assertEquals(380, split759.currentPreferredWidthPx(380))
        split759.cycleAnchor()
        assertEquals(360, split759.currentPreferredWidthPx(380))
        split759.cycleAnchor()
        assertEquals(380, split759.currentPreferredWidthPx(380))
        split759.cycleAnchor()
        assertEquals(360, split759.currentPreferredWidthPx(380))

        // 740dp scaffold width: raw anchors [360, 380, 370] clamped to 360..370 -> [360, 370].
        val split740 = DishTwoPaneSplitState()
        split740.updateConstraints(
            defaultPx = 380,
            minPx = 360,
            maxPx = 370,
            anchorsPx = intArrayOf(360, 380, 370),
        )
        assertEquals(listOf(360, 370), split740.currentAnchorWidthsPx().toList())
        assertEquals(370, split740.currentPreferredWidthPx(370))
        split740.cycleAnchor()
        assertEquals(360, split740.currentPreferredWidthPx(370))
        split740.cycleAnchor()
        assertEquals(370, split740.currentPreferredWidthPx(370))
        split740.cycleAnchor()
        assertEquals(360, split740.currentPreferredWidthPx(370))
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

    @Test
    fun `DishBottomClearedPaddingValues reads dock height dynamically in layout phase without reallocation`() {
        val dockHeightPx = mutableIntStateOf(0)
        val clearance = DishBottomChromeClearance(dockHeightPx)
        val padding =
            DishBottomClearedPaddingValues(
                start = 16.dp,
                top = 8.dp,
                end = 20.dp,
                baseBottom = 24.dp,
                clearance = clearance,
                density = Density(density = 2f),
            )
        assertEquals(16.dp, padding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(20.dp, padding.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(20.dp, padding.calculateLeftPadding(LayoutDirection.Rtl))
        assertEquals(16.dp, padding.calculateRightPadding(LayoutDirection.Rtl))
        assertEquals(8.dp, padding.calculateTopPadding())
        assertEquals(24.dp, padding.calculateBottomPadding())

        dockHeightPx.intValue = 160
        assertEquals(104.dp, padding.calculateBottomPadding())

        dockHeightPx.intValue = 0
        assertEquals(24.dp, padding.calculateBottomPadding())
    }
}
