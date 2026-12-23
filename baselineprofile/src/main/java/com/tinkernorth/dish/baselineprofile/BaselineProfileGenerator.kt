// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CONTEXT_MENU_SETTLE_MS = 3_000L
private const val PULL_TO_REFRESH_PERCENT = 0.4f
private const val PULL_TO_REFRESH_SPEED = 1_500

/**
 * Generates separated returning-user cold-startup (`startup-prof.txt`) and full populated +
 * empty-state journey (`baseline-prof.txt`) ART profiles for Dish 1.0 across all navigation tabs,
 * detail panes, context menus, pull-to-refresh, and modal sheets.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generateStartup() =
        rule.collect(
            packageName = PACKAGE_NAME,
            includeInStartupProfile = true,
        ) {
            collectStartupProfile()
        }

    @Test
    fun generateScrollAndSheetJourneys() =
        rule.collect(
            packageName = PACKAGE_NAME,
            includeInStartupProfile = false,
        ) {
            collectScrollAndSheetJourneys()
        }

    @Test
    fun generateEmptyStateJourney() =
        rule.collect(
            packageName = PACKAGE_NAME,
            includeInStartupProfile = false,
        ) {
            collectEmptyStateJourney()
        }

    private fun MacrobenchmarkScope.collectStartupProfile() {
        pressHome()
        startWithBenchFixture(STARTUP_LAUNCH)
        waitForObject(By.text(LABEL_DISH), LABEL_DISH)
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.collectScrollAndSheetJourneys() {
        pressHome()
        startWithBenchFixture(REALISTIC_LAUNCH)
        exercisePopulatedHomeJourney()
        exerciseControllersJourney()
        exerciseConnectionsAndSheetsJourney()
        exerciseSettingsJourney()
        exerciseLandscapeRailJourney()
    }

    private fun MacrobenchmarkScope.collectEmptyStateJourney() {
        pressHome()
        startWithBenchFixture(STARTUP_LAUNCH)
        waitForObject(By.text(LABEL_DISH), LABEL_DISH)
        waitForObject(By.text(LABEL_NO_ACTIVE_BINDINGS), LABEL_NO_ACTIVE_BINDINGS)
        flingScrollable(passes = 1)
        navigateToTab(LABEL_CONTROLLERS, By.text(LABEL_NO_CONTROLLERS_YET))
        flingScrollable(passes = 1)
        navigateToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH))
        flingScrollable(passes = 1)
    }

    private fun MacrobenchmarkScope.exercisePopulatedHomeJourney() {
        waitForObject(By.text(LABEL_DISH), LABEL_DISH)
        waitForObject(By.text(LABEL_EMULATE_AS), LABEL_EMULATE_AS)
        openAndDismissCardContextMenu()
        openAndCloseDetail(BINDING_DETAIL_SPEC)
        flingScrollable(passes = REALISTIC_FLING_PASSES)
        performPullToRefreshAtTop()
    }

    private fun MacrobenchmarkScope.exerciseLandscapeRailJourney() {
        navigateToTab(LABEL_HOME, By.text(LABEL_DISH))
        try {
            device.setOrientationLeft()
            device.waitForIdle()
            waitForObject(By.text(LABEL_EMULATE_AS), LABEL_EMULATE_AS)
            flingScrollable(passes = 1)
        } finally {
            device.setOrientationNatural()
            device.waitForIdle()
            device.unfreezeRotation()
            device.waitForIdle()
        }
    }

    private fun MacrobenchmarkScope.exerciseControllersJourney() {
        navigateToTab(LABEL_CONTROLLERS, By.text(LABEL_ADD))
        waitForObject(By.text(LABEL_BINDING), LABEL_BINDING)
        flingScrollable(passes = REALISTIC_FLING_PASSES)
        openAndCloseDetail(CONTROLLER_DETAIL_SPEC)
    }

    private fun MacrobenchmarkScope.exerciseConnectionsAndSheetsJourney() {
        navigateToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH))
        waitForObject(By.text(LABEL_SESSION), LABEL_SESSION)
        flingScrollable(passes = REALISTIC_FLING_PASSES)
        openAndCloseDetail(PC_DETAIL_SPEC)
        openAndExerciseBluetoothSheet(exerciseBackStep = true)
        openAndDismissCustomConnectionSheet()
    }

    private fun MacrobenchmarkScope.exerciseSettingsJourney() {
        navigateToTab(LABEL_SETTINGS, By.text(LABEL_DEVICE_NAME))
        exerciseSettingsSegmentedChoice()
        flingScrollable(passes = SETTINGS_FLING_PASSES)
    }

    private fun MacrobenchmarkScope.performPullToRefreshAtTop() {
        val scrollable = device.findObject(By.scrollable(true)) ?: return
        scrollable.setGestureMargin(device.displayWidth / GESTURE_MARGIN_DIVISOR)
        scrollable.swipe(Direction.DOWN, PULL_TO_REFRESH_PERCENT, PULL_TO_REFRESH_SPEED)
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.openAndDismissCardContextMenu() {
        val card = By.pkg(PACKAGE_NAME).longClickable(true).hasDescendant(By.text(LABEL_EMULATE_AS))
        waitForObject(card, "Home binding card")
        checkNotNull(device.findObject(card)) { "Missing Home binding card" }.longClick()
        check(device.wait(Until.hasObject(By.text(LABEL_OPEN)), CONTEXT_MENU_SETTLE_MS)) { "Binding menu did not open" }
        // A Compose popup can disappear without UiAutomator receiving a window-change event.
        val backReported = device.pressBack()
        check(backReported || !device.hasObject(By.text(LABEL_OPEN))) { "Back failed to dismiss the binding menu" }
        waitUntilGone(By.text(LABEL_OPEN), "Binding menu")
        waitForObject(card, "Home binding card")
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.exerciseSettingsSegmentedChoice() {
        val darkOption = device.findObject(By.text(LABEL_THEME_DARK)) ?: return
        darkOption.click()
        waitForObject(By.text(LABEL_THEME_SYSTEM), LABEL_THEME_SYSTEM)
        device.findObject(By.text(LABEL_THEME_SYSTEM))?.click()
        waitForObject(By.text(LABEL_DEVICE_NAME), LABEL_DEVICE_NAME)
        device.waitForIdle()
    }
}
