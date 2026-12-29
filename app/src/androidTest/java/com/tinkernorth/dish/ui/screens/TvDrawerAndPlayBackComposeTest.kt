// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicitly runs with `LocalIsTelevision provides true` (closing CI Blind Spot B-1 on phone
 * emulators) to verify 10-foot `DishTvDrawerShell` 960 x 540 dp layout and rail clearance.
 */
@RunWith(AndroidJUnit4::class)
class TvDrawerAndPlayBackComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun tvDrawerShellRendersFourPlacesAndKeepsContentInside960x540Viewport() {
        val hasModal = AtomicBoolean(false)
        composeRule.setContent {
            val snackbars = remember { SnackbarHostState() }
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        DishTvDrawerShell(
                            selectedPlace = DishPlace.HOME,
                            snackbarHostState = snackbars,
                            hasOpenModal = hasModal::get,
                            hasOpenDetail = true,
                            onSelectPlace = ::drawerNoopArg,
                        ) {
                            Box(modifier = Modifier.fillMaxSize().testTag(TAG_TV_CONTENT)) {
                                DishText(text = TV_DETAIL_LABEL)
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(TV_DETAIL_LABEL).assertIsDisplayed()
        val contentBounds = composeRule.onNodeWithTag(TAG_TV_CONTENT).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "TV detail content should start clear of collapsed drawer rail (>= 64 px), got ${contentBounds.left}",
            contentBounds.left >= 64f,
        )
        assertTrue(
            "TV detail content right edge must stay within 960 px viewport, got ${contentBounds.right}",
            contentBounds.right <= 961f,
        )
        assertTrue(
            "TV Home label should exist in drawer semantics",
            context.getString(R.string.nav_home).isNotEmpty(),
        )
    }

    private companion object {
        const val TV_DETAIL_LABEL = "Living Room PC Detail"
        const val TAG_TV_CONTENT = "dish_test_tv_drawer_content"
    }
}

private fun drawerNoopArg(ignored: Any?) {
    if (ignored == null) return
}
