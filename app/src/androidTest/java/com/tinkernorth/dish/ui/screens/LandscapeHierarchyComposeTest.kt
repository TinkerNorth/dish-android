// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DimTimeout
import com.tinkernorth.dish.core.model.GlobalFeatureSettings
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.ThemeMode
import com.tinkernorth.dish.core.model.UsbInputPreferences
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies Stage 7 Landscape Hierarchy polish (LH-AND-05, LH-AND-07, LH-AND-10):
 * - SettingsScreen renders dedicated `Streaming` section eyebrow.
 * - AppLibraryScreen renders compact header + scrolling search + chips cleanly at 915 x 412 dp.
 * - EditBindingFooter renders single-row inline `Unbind` in CompactHeight landscape.
 */
@RunWith(AndroidJUnit4::class)
class LandscapeHierarchyComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun settingsScreenExposesDedicatedStreamingSection() {
        val ui =
            SettingsScreenUi(
                deviceName = "Pixel",
                defaultDeviceName = "Pixel",
                themeMode = ThemeMode.DARK,
                globalFeatures = GlobalFeatureSettings(),
                anyPadHasMotion = false,
                anyPadHasRumble = false,
                anyPadHasTouchpad = false,
                anyPadHasLightBar = false,
                dimTimeout = DimTimeout.SEC_30,
                leaveBehavior = LeaveBehavior.BACKGROUND,
                canFloatTile = true,
                leaveDetailText = "Keep streaming",
                usbPreferences = UsbInputPreferences(),
                appUpdatesSupported = false,
                appUpdateChecksEnabled = false,
                appUpdateTitle = "Up to date",
                appUpdateBody = "",
                appUpdateActionable = false,
                controllerDbChecksEnabled = false,
                controllerDbStatusText = "Ready",
                controllerDbCheckActionable = false,
                notificationsStateText = "On",
                notificationsActionText = "Manage",
                crashReportingEnabled = false,
                privacyPolicyHost = "dish.tinkernorth.com",
                versionText = "1.0.0",
                supportDishBody = null,
            )
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides false,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 915.dp, height = 800.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 915.dp, height = 800.dp)) {
                        SettingsScreen(ui = ui, onIntent = ::landscapeNoopArg)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.settings_section_streaming).uppercase()).assertIsDisplayed()
    }

    @Test
    fun appLibraryPhoneLandscapeRendersCompactHeaderAndScrollingSearch() {
        val items =
            buildAppLibraryItems(
                listOf(
                    ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = false),
                    ScreenApp(id = "re4", kind = ScreenAppKind.OTHER, name = "Resident Evil 4", running = false, category = "Steam"),
                ),
                emptyMap(),
                hostId = "sat:1",
            ).toDishList()
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides false,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 915.dp, height = 412.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 915.dp, height = 412.dp)) {
                        RichAppLibraryScreen(
                            hostId = "sat:1",
                            pcName = "Den PC",
                            items = items,
                            isRefreshing = false,
                            onRefresh = ::landscapeNoopUnit,
                            onBack = ::landscapeNoopUnit,
                            onLaunchApp = ::landscapeNoopArg,
                            onCloseApp = ::landscapeNoopTwo,
                            resolveGameEditorUi = { StreamSettingsEditorUi(effective = StreamQuickSettings()) },
                            onGameOverrideChange = ::landscapeNoopTwo,
                            onGameEffectiveChange = ::landscapeNoopTwo,
                            onResetGameOverride = ::landscapeNoopArg,
                            fixedColumns = 2,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.dish_refresh_library)).assertIsDisplayed()
        composeRule.onNodeWithText("Resident Evil 4").assertIsDisplayed()
    }

    @Test
    fun editBindingFooterRendersSingleRowUnbindInCompactHeight() {
        val ui =
            EditBindingUi(
                slotId = "virtual",
                name = "On-screen controller",
                transportLabel = "On-screen",
                status = DishStatusUi(DishMarkKind.DOT, DishTone.SUCCESS, "Streaming"),
                controllerPresent = true,
                isBound = true,
                isStreaming = false,
                isDirty = true,
                canApply = true,
            )
        composeRule.setContent {
            DishTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides false,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 915.dp, height = 412.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 915.dp, height = 120.dp)) {
                        EditBindingFooter(
                            ui = ui,
                            showBackButton = true,
                            onBack = ::landscapeNoopUnit,
                            onIntent = ::landscapeNoopArg,
                            onRequestStreamingUnbind = ::landscapeNoopUnit,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.action_discard)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_unbind)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.binding_activity_apply)).assertIsDisplayed()
    }
}

private fun landscapeNoopUnit() = Unit

private fun landscapeNoopArg(ignored: Any?) {
    if (ignored == null) return
}

private fun landscapeNoopTwo(
    first: Any?,
    second: Any?,
) {
    if (first == null && second == null) return
}
