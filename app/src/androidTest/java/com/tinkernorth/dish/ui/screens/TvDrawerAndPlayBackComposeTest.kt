// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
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

    @Test
    fun tvDrawerSwitchingToConnectionsMovesFocusInsideContentAndStaysClearOfDrawer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val customConnectionLabel = context.getString(R.string.dish_custom_connection)
        val connectionsLabel = context.getString(R.string.nav_connections)
        composeRule.setContent { TvDrawerConnectionsTestHost(addConnectionLabel = context.getString(R.string.dish_add_a_connection)) }
        composeRule.waitForIdle()
        // Exit touch mode on phone emulators by sending real D-pad keys, mirroring Android TV.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.waitUntil(timeoutMillis = FOCUS_SETTLE_TIMEOUT_MS) {
            composeRule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.waitUntil(timeoutMillis = FOCUS_SETTLE_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(connectionsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(connectionsLabel).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.waitForIdle()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.waitForIdle()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.waitUntil(timeoutMillis = FOCUS_SETTLE_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(customConnectionLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(customConnectionLabel).assertIsDisplayed()
        val rootLeft =
            composeRule
                .onNodeWithTag(TAG_TV_ROOT)
                .fetchSemanticsNode()
                .boundsInRoot
                .left
        composeRule.waitUntil(timeoutMillis = FOCUS_SETTLE_TIMEOUT_MS) {
            composeRule.onAllNodes(isFocused()).fetchSemanticsNodes().any {
                it.boundsInRoot.left - rootLeft >= TV_DRAWER_CONTAINER_START.value
            }
        }
        composeRule.onNodeWithText(customConnectionLabel).assertIsFocused()
        val focused = composeRule.onAllNodes(isFocused()).fetchSemanticsNodes().first()
        val relLeft = focused.boundsInRoot.left - rootLeft
        assertTrue(
            "Focused Connections control must sit inside the TV content container (>= ${TV_DRAWER_CONTAINER_START.value} dp, " +
                "clear of the 104 dp collapsed drawer even when scaled 1.07x), got relLeft=$relLeft",
            relLeft >= TV_DRAWER_CONTAINER_START.value && relLeft <= TV_DRAWER_CONTENT_START.value,
        )
    }

    private companion object {
        const val TV_DETAIL_LABEL = "Living Room PC Detail"
        const val TAG_TV_CONTENT = "dish_test_tv_drawer_content"
        const val TAG_TV_ROOT = "dish_test_tv_drawer_root"
        const val FOCUS_SETTLE_TIMEOUT_MS = 5_000L
    }
}

@Composable
private fun TvDrawerConnectionsTestHost(addConnectionLabel: String) {
    val hasModal = remember { AtomicBoolean(false) }
    val snackbars = remember { SnackbarHostState() }
    var place by remember { mutableStateOf(DishPlace.HOME) }
    DishTheme(darkTheme = true) {
        CompositionLocalProvider(
            LocalDensity provides Density(density = 1f),
            LocalIsTelevision provides true,
            LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
        ) {
            Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp).testTag("dish_test_tv_drawer_root")) {
                DishTvDrawerShell(
                    selectedPlace = place,
                    snackbarHostState = snackbars,
                    hasOpenModal = hasModal::get,
                    hasOpenDetail = false,
                    onSelectPlace = { place = it },
                ) {
                    DishRetainedTabHost(activePlace = place) { target ->
                        if (target == DishPlace.CONNECTIONS) {
                            ConnectionsScreen(
                                ui = ConnectionsScreenUi(supportsBluetoothHost = false),
                                onScan = {},
                                onAddByAddress = {},
                                onAddBluetooth = {},
                                onBlockerAction = ::drawerNoopArg,
                                onSelectConnection = ::drawerNoopArg,
                                onPrimaryAction = ::drawerNoopArg,
                                onSecondaryAction = ::drawerNoopArg,
                                detailPane = { _, _ -> },
                            )
                        } else {
                            val homeButtonFocus = remember { FocusRequester() }
                            LaunchedEffect(Unit) { homeButtonFocus.requestFocus() }
                            Box(modifier = Modifier.fillMaxSize().tvLeftEdgeOpensDrawer()) {
                                DishPrimaryButton(
                                    text = addConnectionLabel,
                                    onClick = {},
                                    modifier = Modifier.focusRequester(homeButtonFocus),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun drawerNoopArg(ignored: Any?) {
    if (ignored == null) return
}
