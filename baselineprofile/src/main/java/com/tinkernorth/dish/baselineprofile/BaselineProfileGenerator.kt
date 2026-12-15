// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates separated cold-startup (`startup-prof.txt`) and full-journey (`baseline-prof.txt`)
 * ART profiles for Dish 1.0 across all navigation tabs, detail panes, and modal sheets.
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
}

private fun MacrobenchmarkScope.collectStartupProfile() {
    pressHome()
    startActivityAndWait()
    dismissOnboardingIfShown()
    device.waitForIdle()
}

private fun MacrobenchmarkScope.collectScrollAndSheetJourneys() {
    pressHome()
    startActivityAndWait()
    dismissOnboardingIfShown()
    exerciseHomeJourney()
    exerciseControllersJourney()
    exerciseConnectionsAndSheetsJourney()
    exerciseSettingsJourney()
}

private fun MacrobenchmarkScope.exerciseHomeJourney() {
    waitForObject(By.text(LABEL_DISH), LABEL_DISH)
    flingScrollable(passes = 1)
}

private fun MacrobenchmarkScope.exerciseControllersJourney() {
    navigateToTab(LABEL_CONTROLLERS, By.text(LABEL_ADD))
    flingScrollable(passes = 1)
    val firstCard = device.findObject(By.text(LABEL_SENDS_TO)) ?: return
    firstCard.click()
    device.waitForIdle()
    flingScrollable(passes = 1)
    if (device.findObject(By.desc(LABEL_BACK)) != null) {
        val backedOut = device.pressBack()
        if (!backedOut) {
            device.findObject(By.desc(LABEL_BACK))?.click()
        }
        waitForObject(By.text(LABEL_ADD), LABEL_CONTROLLERS)
    }
    device.waitForIdle()
}

private fun MacrobenchmarkScope.exerciseConnectionsAndSheetsJourney() {
    navigateToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH))
    flingScrollable(passes = 1)
    openAndExerciseBluetoothSheet(exerciseBackStep = true)
    openAndDismissCustomConnectionSheet()
}

private fun MacrobenchmarkScope.exerciseSettingsJourney() {
    navigateToTab(LABEL_SETTINGS, By.text(LABEL_DEVICE_NAME))
    flingScrollable(passes = SETTINGS_FLING_PASSES)
}
