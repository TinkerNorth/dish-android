// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val BENCHMARK_ITERATIONS = 5

/**
 * Macrobenchmarks measuring cold startup and Compose frame timing across Dish's realistic
 * populated dashboard, 100-card stress lists, live-telemetry ticks, settings, and modal sheets.
 */
@RunWith(AndroidJUnit4::class)
class ScrollPerformanceBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startupColdCompiled() = measureColdStartup(CompilationMode.Partial())

    @Test
    fun startupColdUncompiled() = measureColdStartup(CompilationMode.None())

    @Test
    fun scrollSettings() = measureSettingsScroll(CompilationMode.Partial())

    @Test
    fun scrollSettingsUncompiled() = measureSettingsScroll(CompilationMode.None())

    @Test
    fun scrollRealisticDashboard() = measureRealisticDashboard(CompilationMode.Partial())

    @Test
    fun scrollRealisticDashboardUncompiled() = measureRealisticDashboard(CompilationMode.None())

    @Test
    fun scrollStressHome100Cards() = measureStressHome(CompilationMode.Partial(), STRESS_100_LAUNCH)

    @Test
    fun scrollStressHome100CardsUncompiled() = measureStressHome(CompilationMode.None(), STRESS_100_LAUNCH)

    @Test
    fun scrollStressHomeLiveTelemetry() = measureStressHome(CompilationMode.Partial(), STRESS_LIVE_TELEMETRY_LAUNCH)

    @Test
    fun scrollStressHomeLiveTelemetryUncompiled() = measureStressHome(CompilationMode.None(), STRESS_LIVE_TELEMETRY_LAUNCH)

    @Test
    fun scrollConnectionsAndBluetoothSheet() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH), REALISTIC_LAUNCH) },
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
            setupBlock = { launchToHome(REALISTIC_LAUNCH) },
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

    private fun measureColdStartup(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilationMode,
            iterations = BENCHMARK_ITERATIONS,
            startupMode = StartupMode.COLD,
            setupBlock = {
                if (iteration == 0) {
                    // Clear any bench fixtures persisted by earlier suites and persist onboarding=true
                    // before StartupMode.COLD kills the process for the measured cold launches.
                    startWithBenchFixture(STARTUP_LAUNCH)
                    waitForObject(By.text(LABEL_DISH), LABEL_DISH)
                }
                pressHome()
            },
            measureBlock = {
                startWithBenchFixture(STARTUP_LAUNCH)
                waitForObject(By.text(LABEL_DISH), LABEL_DISH)
            },
        )

    private fun measureSettingsScroll(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToTab(LABEL_SETTINGS, By.text(LABEL_DEVICE_NAME), STARTUP_LAUNCH) },
            measureBlock = { flingScrollable(passes = SETTINGS_FLING_PASSES) },
        )

    private fun measureRealisticDashboard(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            iterations = BENCHMARK_ITERATIONS,
            setupBlock = { launchToHome(REALISTIC_LAUNCH, waitForSelector = By.text(LABEL_EMULATE_AS)) },
            measureBlock = {
                flingScrollable(passes = REALISTIC_FLING_PASSES)
                navigateToTab(LABEL_CONTROLLERS, By.text(LABEL_ADD))
                flingScrollable(passes = REALISTIC_FLING_PASSES)
                openAndCloseDetail(CONTROLLER_DETAIL_SPEC)
                navigateToTab(LABEL_CONNECTIONS, By.text(LABEL_PAIR_BLUETOOTH))
                flingScrollable(passes = REALISTIC_FLING_PASSES)
                openAndCloseDetail(PC_DETAIL_SPEC)
                navigateToTab(LABEL_HOME, By.text(LABEL_DISH))
            },
        )

    private fun measureStressHome(
        compilationMode: CompilationMode,
        launchConfig: BenchLaunchConfig,
    ) = rule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = compilationMode,
        iterations = BENCHMARK_ITERATIONS,
        setupBlock = { launchToHome(launchConfig, waitForSelector = By.text(LABEL_EMULATE_AS)) },
        measureBlock = { flingScrollable(passes = STRESS_FLING_PASSES) },
    )
}

private fun MacrobenchmarkScope.launchToHome(
    config: BenchLaunchConfig,
    waitForSelector: BySelector = By.text(LABEL_DISH),
) {
    pressHome()
    startWithBenchFixture(config)
    waitForObject(By.pkg(PACKAGE_NAME).text(LABEL_HOME), LABEL_HOME)
    if (device.findObject(By.text(LABEL_DISH)) == null) {
        navigateToTab(LABEL_HOME, By.text(LABEL_DISH))
    }
    if (device.findObject(waitForSelector) == null) {
        flingScrollable(passes = 1)
    }
    waitForObject(waitForSelector, LABEL_HOME)
    device.waitForIdle()
}

private fun MacrobenchmarkScope.launchToTab(
    tabLabel: String,
    readySelector: BySelector,
    config: BenchLaunchConfig,
) {
    pressHome()
    startWithBenchFixture(config)
    waitForObject(By.text(LABEL_HOME), LABEL_HOME)
    if (device.findObject(readySelector) == null) {
        navigateToTab(tabLabel, readySelector)
    }
    device.waitForIdle()
}
