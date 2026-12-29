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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.LocalDishCanvasWidth
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * Verifies D-113 / LH-AND-01/09 on a 915 x 412 dp landscape phone viewport:
 * DishAppChrome renders the standard 80 dp Navigation Rail (never handheld chrome), keeps the
 * session bar mounted, and publishes a post-rail canvas width smaller than the full window width.
 */
@RunWith(AndroidJUnit4::class)
class PhoneLandscapeWithGamepadComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun landscapePhoneUsesNavigationRailPublishesCanvasWidthAndMountsSessionBar() {
        val reportedCanvasWidth = AtomicReference<Dp?>(null)
        composeRule.setContent {
            val snackbars = remember { SnackbarHostState() }
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides false,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 915.dp, height = 412.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 915.dp, height = 412.dp)) {
                        DishAppChrome(
                            selectedPlace = DishPlace.HOME,
                            updateChip = null,
                            snackbarHostState = snackbars,
                            onSelectPlace = ::railNoopArg,
                            onOpenUpdate = ::railNoopUnit,
                            onDismissUpdate = ::railNoopUnit,
                            sessionBarContent = {
                                DishText(
                                    text = SESSION_BAR_LABEL,
                                    modifier = Modifier.testTag(TAG_SESSION_BAR),
                                )
                            },
                            content = {
                                val density = LocalDensity.current
                                val widthPx = LocalDishCanvasWidth.current.widthPx
                                reportedCanvasWidth.set(if (widthPx > 0) with(density) { widthPx.toDp() } else null)
                                Box(modifier = Modifier.fillMaxSize().testTag(TAG_CONTENT))
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.nav_home)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.nav_controllers)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.nav_connections)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.nav_settings)).assertIsDisplayed()
        composeRule.onNodeWithTag(TAG_SESSION_BAR).assertIsDisplayed()

        val canvasWidth = requireNotNull(reportedCanvasWidth.get()) { "LocalDishCanvasWidth should be published" }
        assertTrue("Expected canvas width < 915 dp after 80 dp rail, got $canvasWidth", canvasWidth < 900.dp)
        assertTrue("Expected canvas width >= 780 dp on 915 dp phone, got $canvasWidth", canvasWidth >= 780.dp)
    }

    private companion object {
        const val SESSION_BAR_LABEL = "Session active"
        const val TAG_SESSION_BAR = "dish_test_session_bar"
        const val TAG_CONTENT = "dish_test_rail_content"
    }
}

private fun railNoopUnit() = Unit

private fun railNoopArg(ignored: Any?) {
    if (ignored == null) return
}
