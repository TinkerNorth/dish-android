// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishHingeBounds
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.EmptyDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class DishListDetailScaffoldUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val resizeDescription: String
        get() = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.tooltip_resize_panes)

    @Test
    fun rtlDragTracksPointerDirectionAndHandleIsScopedToTargetSize() {
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 600.dp),
                    LocalDishHingeBounds provides EmptyDishHingeBounds,
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 600.dp)) {
                        DishTwoPaneListDetailScaffold(
                            hasSelection = true,
                            listPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_LIST)) },
                            detailPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_DETAIL)) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val handleBounds =
            composeRule
                .onNodeWithContentDescription(resizeDescription)
                .fetchSemanticsNode()
                .boundsInRoot
        assertEquals(DishSize.target.value, handleBounds.width, TOLERANCE_PX)
        assertEquals(DishSize.target.value, handleBounds.height, TOLERANCE_PX)

        val initialListWidth = listPaneWidth()
        assertEquals(380f, initialListWidth, TOLERANCE_PX)

        // In RTL the list pane sits on the right edge, so dragging left widens it toward the 50% anchor (480px).
        composeRule.onNodeWithContentDescription(resizeDescription).performTouchInput {
            down(center)
            moveBy(Offset(-120f, 0f))
            up()
        }
        composeRule.waitForIdle()

        val widenedListWidth = listPaneWidth()
        assertTrue(
            "Expected RTL leftward drag to widen list pane from $initialListWidth, got $widenedListWidth",
            widenedListWidth > initialListWidth + 40f,
        )
    }

    @Test
    fun rtlBookFoldableHingeExcludesPhysicalHingeRect() {
        val hingeLeftPx = 480f
        val hingeRightPx = 500f
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 900.dp, height = 600.dp),
                    LocalDishHingeBounds provides DishHingeBounds(listOf(Rect(hingeLeftPx, 0f, hingeRightPx, 600f))),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 900.dp, height = 600.dp)) {
                        DishTwoPaneListDetailScaffold(
                            hasSelection = true,
                            listPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_LIST)) },
                            detailPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_DETAIL)) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val listBounds = composeRule.onNodeWithTag(TAG_LIST).fetchSemanticsNode().boundsInWindow
        val detailBounds = composeRule.onNodeWithTag(TAG_DETAIL).fetchSemanticsNode().boundsInWindow

        assertTrue(
            "RTL list pane [${listBounds.left}, ${listBounds.right}] must stay clear of hinge [$hingeLeftPx, $hingeRightPx]",
            listBounds.left >= hingeRightPx - TOLERANCE_PX,
        )
        assertTrue(
            "RTL detail pane [${detailBounds.left}, ${detailBounds.right}] must stay clear of hinge [$hingeLeftPx, $hingeRightPx]",
            detailBounds.right <= hingeLeftPx + TOLERANCE_PX,
        )
    }

    @Test
    fun handleClickCyclesCleanlyAt759dpTabletWidth() {
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 840.dp, height = 600.dp),
                    LocalDishHingeBounds provides EmptyDishHingeBounds,
                ) {
                    Box(modifier = Modifier.requiredSize(width = 759.dp, height = 600.dp)) {
                        DishTwoPaneListDetailScaffold(
                            hasSelection = true,
                            listPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_LIST)) },
                            detailPane = { Box(modifier = Modifier.fillMaxSize().testTag(TAG_DETAIL)) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val startWidth = listPaneWidth()
        assertEquals(380f, startWidth, TOLERANCE_PX)

        composeRule.onNodeWithContentDescription(resizeDescription).performClick()
        composeRule.waitForIdle()
        val afterFirstClick = listPaneWidth()
        assertTrue(
            "Expected click at 759dp to toggle to 360dp, got $afterFirstClick",
            abs(afterFirstClick - 360f) <= TOLERANCE_PX,
        )

        composeRule.onNodeWithContentDescription(resizeDescription).performClick()
        composeRule.waitForIdle()
        val afterSecondClick = listPaneWidth()
        assertTrue(
            "Expected second click at 759dp to toggle back to 380dp, got $afterSecondClick",
            abs(afterSecondClick - 380f) <= TOLERANCE_PX,
        )
    }

    private fun listPaneWidth(): Float =
        composeRule
            .onNodeWithTag(TAG_LIST)
            .fetchSemanticsNode()
            .boundsInRoot
            .width

    private companion object {
        const val TAG_LIST = "dish_test_list_pane"
        const val TAG_DETAIL = "dish_test_detail_pane"
        const val TOLERANCE_PX = 1.5f
    }
}
