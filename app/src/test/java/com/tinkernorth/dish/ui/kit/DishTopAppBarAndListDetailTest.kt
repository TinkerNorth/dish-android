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
    fun `pane drag anchor floor honors Dish 328dp card minimum plus pane insets`() {
        assertTrue(DISH_LIST_PANE_MIN_WIDTH >= DishLayout.cardMinWidth)
        assertEquals(360.dp, DISH_LIST_PANE_MIN_WIDTH)
        assertTrue(DISH_PANE_EXPANSION_ANCHORS.first() is PaneExpansionAnchor.Offset)
    }

    @Test
    fun `DishSegmentedChoice wraps on 4+ options, large font scale, and en-XA expanded labels`() {
        assertFalse(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 6, availableWidthDp = 360f, fontScale = 1.0f))
        assertFalse(dishShouldWrapSegmentedChoice(optionCount = 2, maxLabelChars = 11, availableWidthDp = 360f, fontScale = 1.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 5, maxLabelChars = 5, availableWidthDp = 600f, fontScale = 1.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 6, availableWidthDp = 600f, fontScale = 2.0f))
        assertTrue(dishShouldWrapSegmentedChoice(optionCount = 3, maxLabelChars = 18, availableWidthDp = 340f, fontScale = 1.0f))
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
