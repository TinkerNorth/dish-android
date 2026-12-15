// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DishAdaptiveLayoutTest {
    @Test
    fun `2D window classification resolves width and height classes across canonical viewports`() {
        val portraitPhone = dishWindowMetricsFor(360.dp, 800.dp)
        assertEquals(DishWidthClass.COMPACT, portraitPhone.widthClass)
        assertEquals(DishHeightClass.MEDIUM, portraitPhone.heightClass)
        assertEquals(DishNavChromeKind.BOTTOM_BAR, portraitPhone.navChromeKind)
        assertFalse(portraitPhone.isCompactHeight)

        val landscapeSmall = dishWindowMetricsFor(640.dp, 360.dp)
        assertEquals(DishWidthClass.MEDIUM, landscapeSmall.widthClass)
        assertEquals(DishHeightClass.COMPACT, landscapeSmall.heightClass)
        assertEquals(DishNavChromeKind.NAVIGATION_RAIL, landscapeSmall.navChromeKind)
        assertTrue(landscapeSmall.isCompactHeight)

        val landscapePixel = dishWindowMetricsFor(892.dp, 412.dp)
        assertEquals(DishWidthClass.EXPANDED, landscapePixel.widthClass)
        assertEquals(DishHeightClass.COMPACT, landscapePixel.heightClass)
        assertEquals(DishNavChromeKind.NAVIGATION_RAIL, landscapePixel.navChromeKind)
        assertTrue(landscapePixel.isCompactHeight)

        val splitScreen = dishWindowMetricsFor(360.dp, 400.dp)
        assertEquals(DishWidthClass.COMPACT, splitScreen.widthClass)
        assertEquals(DishHeightClass.COMPACT, splitScreen.heightClass)
        assertEquals(DishNavChromeKind.COMPACT_BOTTOM_BAR, splitScreen.navChromeKind)

        val unfoldedFoldable = dishWindowMetricsFor(673.dp, 841.dp)
        assertEquals(DishWidthClass.MEDIUM, unfoldedFoldable.widthClass)
        assertEquals(DishHeightClass.MEDIUM, unfoldedFoldable.heightClass)
        assertEquals(DishNavChromeKind.NAVIGATION_RAIL, unfoldedFoldable.navChromeKind)

        val tablet = dishWindowMetricsFor(1280.dp, 800.dp)
        assertEquals(DishWidthClass.LARGE, tablet.widthClass)
        assertEquals(DishHeightClass.MEDIUM, tablet.heightClass)
        assertEquals(DishNavChromeKind.NAVIGATION_RAIL, tablet.navChromeKind)

        val desktopWide = dishWindowMetricsFor(1600.dp, 1000.dp)
        assertEquals(DishWidthClass.XLARGE, desktopWide.widthClass)
        assertEquals(DishHeightClass.EXPANDED, desktopWide.heightClass)
    }

    @Test
    fun `Law 1 content-space grid columns never crush cards below 328 dp`() {
        assertEquals(1, dishGridColumnsFor(availableContentWidth = 360.dp, maxColumns = 2))
        assertEquals(1, dishGridColumnsFor(availableContentWidth = 600.dp, maxColumns = 2))
        assertEquals(1, dishGridColumnsFor(availableContentWidth = 667.dp, maxColumns = 2))
        assertEquals(2, dishGridColumnsFor(availableContentWidth = 668.dp, maxColumns = 2))

        // Unfolded foldable (673 dp minus 80 dp NavigationRail and 40 dp page insets = 553 dp) stays 1-column.
        assertEquals(1, dishGridColumnsFor(availableContentWidth = 553.dp, maxColumns = 2))

        // Tablet 1024 dp minus rail and insets (~904 dp) cleanly fits 2 columns.
        assertEquals(2, dishGridColumnsFor(availableContentWidth = 904.dp, maxColumns = 2))

        // Ultrawide caps available canvas at contentMaxGrid (1440 dp): floor((1440 + 12) / (328 + 12)) = 4.
        assertEquals(4, dishGridColumnsFor(availableContentWidth = 2400.dp, maxColumns = 6))
    }

    @Test
    fun `Law 2 strict 2D two-pane gate rejects phone landscape and enables tablets`() {
        assertFalse(dishWindowMetricsFor(892.dp, 412.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(915.dp, 412.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(932.dp, 430.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(640.dp, 360.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(673.dp, 841.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(839.dp, 480.dp).supportsTwoPane)
        assertFalse(dishWindowMetricsFor(840.dp, 479.dp).supportsTwoPane)

        assertTrue(dishWindowMetricsFor(840.dp, 480.dp).supportsTwoPane)
        assertTrue(dishWindowMetricsFor(900.dp, 600.dp).supportsTwoPane)
        assertTrue(dishWindowMetricsFor(1024.dp, 520.dp).supportsTwoPane)
        assertTrue(dishWindowMetricsFor(1024.dp, 768.dp).supportsTwoPane)
        assertTrue(dishWindowMetricsFor(1280.dp, 800.dp).supportsTwoPane)
    }

    @Test
    fun `two-pane split list column uses 16 dp pageInset so cards in 360 to 380 dp panes stay above 328 dp`() {
        val compactPhone = dishWindowMetricsFor(360.dp, 800.dp)
        assertEquals(DishSpace.pageInset, compactPhone.listPanePageInset)

        val singlePaneMedium = dishWindowMetricsFor(673.dp, 841.dp)
        assertFalse(singlePaneMedium.supportsTwoPane)
        assertEquals(DishSpace.pageInsetMedium, singlePaneMedium.listPanePageInset)

        val landscapePhone = dishWindowMetricsFor(932.dp, 430.dp)
        assertFalse(landscapePhone.supportsTwoPane)
        assertEquals(DishSpace.pageInsetMedium, landscapePhone.listPanePageInset)

        val splitTablet = dishWindowMetricsFor(1024.dp, 520.dp)
        assertTrue(splitTablet.supportsTwoPane)
        assertEquals(DishSpace.pageInset, splitTablet.listPanePageInset)
        assertTrue((360.dp - splitTablet.listPanePageInset * 2) >= DishLayout.cardMinWidth)
        assertTrue((380.dp - splitTablet.listPanePageInset * 2) >= DishLayout.cardMinWidth)
    }

    @Test
    fun `Law 4 pairing modal switches side-by-side only in wide compact height`() {
        assertTrue(dishWindowMetricsFor(640.dp, 360.dp).supportsSideBySidePairing)
        assertTrue(dishWindowMetricsFor(892.dp, 412.dp).supportsSideBySidePairing)
        assertFalse(dishWindowMetricsFor(360.dp, 400.dp).supportsSideBySidePairing)
        assertFalse(dishWindowMetricsFor(360.dp, 800.dp).supportsSideBySidePairing)
        assertFalse(dishWindowMetricsFor(1024.dp, 768.dp).supportsSideBySidePairing)
    }

    @Test
    fun `CompactHeight non-scrolling vertical chrome stays within 28 percent budget across viewports`() {
        val compactViewports: List<Pair<Dp, Dp>> =
            listOf(
                640.dp to 360.dp,
                844.dp to 390.dp,
                892.dp to 412.dp,
                915.dp to 412.dp,
                360.dp to 400.dp,
            )
        for ((w, h) in compactViewports) {
            val metrics = dishWindowMetricsFor(w, h)
            assertTrue("Expected compact height for ${w}x$h", metrics.isCompactHeight)
            for (sessionVisible in listOf(false, true)) {
                for (updateVisible in listOf(false, true)) {
                    val chrome =
                        dishNonScrollingVerticalChromeHeight(
                            metrics = metrics,
                            sessionBarVisible = sessionVisible,
                            updateChipVisible = updateVisible,
                        )
                    val ratio = chrome.value / h.value
                    assertTrue(
                        "Chrome budget exceeded on ${w}x$h (session=$sessionVisible, update=$updateVisible): " +
                            "$chrome / $h = ${ratio * 100f}% > ${COMPACT_HEIGHT_CHROME_BUDGET_RATIO * 100f}%",
                        ratio <= COMPACT_HEIGHT_CHROME_BUDGET_RATIO,
                    )
                }
            }
        }
    }

    @Test
    fun `bounded sheet max height subtracts safe insets, IME bottom, and 24 dp top clearance`() {
        assertEquals(
            688.dp,
            dishBoundedSheetMaxHeight(
                viewportHeight = 800.dp,
                topSafeInset = 40.dp,
                bottomSafeInset = 48.dp,
                imeBottomInset = 0.dp,
            ),
        )
        assertEquals(
            436.dp,
            dishBoundedSheetMaxHeight(
                viewportHeight = 800.dp,
                topSafeInset = 40.dp,
                bottomSafeInset = 48.dp,
                imeBottomInset = 300.dp,
            ),
        )
        assertEquals(
            120.dp,
            dishBoundedSheetMaxHeight(
                viewportHeight = 360.dp,
                topSafeInset = 24.dp,
                bottomSafeInset = 24.dp,
                imeBottomInset = 260.dp,
            ),
        )
        assertEquals(
            640.dp,
            dishBoundedSheetMaxHeight(
                viewportHeight = 800.dp,
                topSafeInset = 40.dp,
                bottomSafeInset = 48.dp,
                imeBottomInset = 0.dp,
                dragHandleHeight = SHEET_DRAG_HANDLE_HEIGHT,
            ),
        )
    }
}
