// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val BENCHMARK_ITERATIONS = 5

/**
 * Macrobenchmarks measuring frame timing across Dish's hottest Compose scroll and sheet journeys.
 */
@RunWith(AndroidJUnit4::class)
class ScrollPerformanceBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scrollSettings() = measureSettingsScroll(CompilationMode.Partial())

    @Test
    fun scrollSettingsUncompiled() = measureSettingsScroll(CompilationMode.None())

    @Test
    fun scrollConnectionsAndBluetoothSheet() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH)) },
            measureBlock = {
                flingScrollable(passes = 1)
                openAndExerciseBluetoothSheet(exerciseBackStep = false)
            },
        )

    @Test
    fun scrollHomeAndSwitchTabs() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToHome() },
            measureBlock = {
                flingScrollable(passes = 1)
                navigateToTab(LABEL_CONTROLLERS, By.text(LABEL_ADD))
                flingScrollable(passes = 1)
                navigateToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH))
                flingScrollable(passes = 1)
                navigateToTab(LABEL_SETTINGS, By.text(LABEL_DEVICE_NAME))
                flingScrollable(passes = 1)
                navigateToTab(LABEL_HOME, By.text(LABEL_DISH))
            },
        )

    private fun measureSettingsScroll(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToTab(LABEL_SETTINGS, By.text(LABEL_DEVICE_NAME)) },
            measureBlock = { flingScrollable(passes = SETTINGS_FLING_PASSES) },
        )
}

private fun MacrobenchmarkScope.launchToHome() {
    pressHome()
    startActivityAndWait()
    dismissOnboardingIfShown()
    if (device.findObject(By.text(LABEL_DISH)) == null) {
        navigateToTab(LABEL_HOME, By.text(LABEL_DISH))
    }
    device.waitForIdle()
}

private fun MacrobenchmarkScope.launchToTab(
    tabLabel: String,
    readySelector: BySelector,
) {
    pressHome()
    startActivityAndWait()
    dismissOnboardingIfShown()
    if (device.findObject(readySelector) == null) {
        navigateToTab(tabLabel, readySelector)
    }
    device.waitForIdle()
}
