// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import android.content.Intent
import android.util.Log
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

internal const val PACKAGE_NAME = "com.tinkernorth.dish"
internal const val UI_TIMEOUT_MS = 10_000L
internal const val SETTINGS_FLING_PASSES = 3
internal const val REALISTIC_FLING_PASSES = 2
internal const val STRESS_FLING_PASSES = 5

internal const val EXTRA_BENCH_FIXTURE = "com.tinkernorth.dish.bench.FIXTURE"
internal const val EXTRA_BENCH_CONTROLLERS = "com.tinkernorth.dish.bench.CONTROLLERS"
internal const val EXTRA_BENCH_PCS = "com.tinkernorth.dish.bench.PCS"
internal const val EXTRA_BENCH_SESSION_BAR = "com.tinkernorth.dish.bench.SESSION_BAR"
internal const val EXTRA_BENCH_TICK_MS = "com.tinkernorth.dish.bench.TICK_MS"

internal const val BENCH_FIXTURE_STARTUP = "startup"
internal const val BENCH_FIXTURE_REALISTIC = "realistic"
internal const val BENCH_FIXTURE_STRESS = "stress"

internal const val REALISTIC_CONTROLLER_COUNT = 6
internal const val REALISTIC_PC_COUNT = 6

// The fixture binds the on-screen pad and skips every fifth physical pad. 1 + 123 - 24 = 100 binding cards on Home.
internal const val STRESS_CONTROLLER_COUNT = 124
internal const val STRESS_PC_COUNT = 50
internal const val LIVE_TELEMETRY_TICK_MS = 500L

internal const val LABEL_HOME = "Home"
internal const val LABEL_CONTROLLERS = "Controllers"
internal const val LABEL_CONNECTIONS = "Connections"
internal const val LABEL_SETTINGS = "Settings"
internal const val LABEL_DISH = "DISH"
internal const val LABEL_ADD = "Add"
internal const val LABEL_BINDING = "Binding"
internal const val LABEL_EDIT_BINDING = "Edit binding"
internal const val LABEL_CONTROLLER_SETTINGS = "Controller settings"
internal const val LABEL_EMULATE_AS = "Emulate as"
internal const val LABEL_SESSION = "Session"
internal const val LABEL_OPEN = "Open"
internal const val LABEL_BACK = "Back"
internal const val LABEL_CANCEL = "Cancel"
internal const val LABEL_CONTINUE = "Continue"
internal const val LABEL_PAIR_BLUETOOTH = "Pair Bluetooth"
internal const val LABEL_CUSTOM_CONNECTION = "Custom connection"
internal const val LABEL_ADVANCED = "Advanced"
internal const val LABEL_CUSTOM_UDP_PORT = "Custom UDP port"
internal const val LABEL_MOONLIGHT_HOST = "Moonlight host"
internal const val LABEL_SATELLITE = "Satellite"
internal const val LABEL_CONNECT_TO_A_DEVICE = "Connect to a device"
internal const val LABEL_BT_STEP1_SUBTITLE = "Choose how your phone appears to your PC, console, or TV."
internal const val LABEL_MAKE_DISCOVERABLE = "Make phone discoverable"
internal const val LABEL_ALLOW_BLUETOOTH = "Allow Bluetooth"
internal const val LABEL_TURN_ON_BT = "Turn on Bluetooth"
internal const val LABEL_OPEN_SETTINGS = "Open Settings"
internal const val LABEL_BT_UNSUPPORTED = "Bluetooth HID requires Android 9+"
internal const val LABEL_DEVICE_NAME = "Device name"
internal const val LABEL_THEME_DARK = "Dark"
internal const val LABEL_THEME_SYSTEM = "System"
internal const val LABEL_INSPECT_HOST = "Inspect host"
internal const val LABEL_NO_ACTIVE_BINDINGS = "No active bindings"
internal const val LABEL_NO_CONTROLLERS_YET = "No controllers yet"
internal const val LABEL_BENCH_DUALSENSE = "DualSense Wireless"
internal const val LABEL_BENCH_GAMING_PC = "Gaming PC"

internal const val GESTURE_MARGIN_DIVISOR = 5
private const val TAB_CLICK_SETTLE_MS = 2_000L
private const val SHEET_GESTURE_MARGIN_PERCENT = 0.15f
private const val CLASS_ANDROID_BUTTON = "android.widget.Button"
private const val LOG_TAG = "BaselineProfile"

internal data class BenchLaunchConfig(
    val fixture: String,
    val controllers: Int? = null,
    val pcs: Int? = null,
    val sessionBar: Boolean? = null,
    val tickMs: Long? = null,
) {
    fun applyTo(intent: Intent) {
        intent.putExtra(EXTRA_BENCH_FIXTURE, fixture)
        if (controllers != null) intent.putExtra(EXTRA_BENCH_CONTROLLERS, controllers)
        if (pcs != null) intent.putExtra(EXTRA_BENCH_PCS, pcs)
        if (sessionBar != null) intent.putExtra(EXTRA_BENCH_SESSION_BAR, sessionBar)
        if (tickMs != null) intent.putExtra(EXTRA_BENCH_TICK_MS, tickMs)
    }
}

internal data class DetailJourneySpec(
    val primaryLabel: String,
    val fallbackLabel: String,
    val detailReady: BySelector,
    val fallbackDetailReady: BySelector,
    val detailName: String,
    val returnReady: BySelector,
    val returnName: String,
)

internal val STARTUP_LAUNCH =
    BenchLaunchConfig(fixture = BENCH_FIXTURE_STARTUP)

internal val REALISTIC_LAUNCH =
    BenchLaunchConfig(
        fixture = BENCH_FIXTURE_REALISTIC,
        controllers = REALISTIC_CONTROLLER_COUNT,
        pcs = REALISTIC_PC_COUNT,
        sessionBar = true,
    )

internal val STRESS_100_LAUNCH =
    BenchLaunchConfig(
        fixture = BENCH_FIXTURE_STRESS,
        controllers = STRESS_CONTROLLER_COUNT,
        pcs = STRESS_PC_COUNT,
        sessionBar = false,
    )

internal val STRESS_LIVE_TELEMETRY_LAUNCH =
    BenchLaunchConfig(
        fixture = BENCH_FIXTURE_STRESS,
        controllers = STRESS_CONTROLLER_COUNT,
        pcs = STRESS_PC_COUNT,
        sessionBar = true,
        tickMs = LIVE_TELEMETRY_TICK_MS,
    )

internal val BINDING_DETAIL_SPEC =
    DetailJourneySpec(
        primaryLabel = LABEL_EMULATE_AS,
        fallbackLabel = LABEL_EDIT_BINDING,
        detailReady = By.text(LABEL_CONTROLLER_SETTINGS),
        fallbackDetailReady = By.pkg(PACKAGE_NAME).desc(LABEL_BACK),
        detailName = LABEL_EDIT_BINDING,
        returnReady = By.text(LABEL_DISH),
        returnName = LABEL_HOME,
    )

internal val CONTROLLER_DETAIL_SPEC =
    DetailJourneySpec(
        primaryLabel = LABEL_BENCH_DUALSENSE,
        fallbackLabel = LABEL_BINDING,
        detailReady = By.pkg(PACKAGE_NAME).desc(LABEL_BACK),
        fallbackDetailReady = By.text(LABEL_BINDING.uppercase()),
        detailName = LABEL_CONTROLLER_SETTINGS,
        returnReady = By.text(LABEL_ADD),
        returnName = LABEL_CONTROLLERS,
    )

internal val PC_DETAIL_SPEC =
    DetailJourneySpec(
        primaryLabel = LABEL_BENCH_GAMING_PC,
        fallbackLabel = LABEL_SESSION,
        detailReady = By.pkg(PACKAGE_NAME).desc(LABEL_BACK),
        fallbackDetailReady = By.text(LABEL_INSPECT_HOST),
        detailName = LABEL_INSPECT_HOST,
        returnReady = By.text(Pattern.compile("$LABEL_PAIR_BLUETOOTH|$LABEL_SESSION")),
        returnName = LABEL_CONNECTIONS,
    )

internal fun MacrobenchmarkScope.startWithBenchFixture(config: BenchLaunchConfig) {
    startActivityAndWait(config::applyTo)
}

internal fun MacrobenchmarkScope.navigateToTab(
    tabLabel: String,
    readySelector: BySelector? = null,
) {
    val pkgText = By.pkg(PACKAGE_NAME).text(tabLabel)
    waitForObject(pkgText, tabLabel)
    val helper = BenchJourneyHelper(this)
    val tab =
        checkNotNull(helper.findTab(tabLabel)) {
            "Tab $tabLabel disappeared before click"
        }
    tab.click()
    if (readySelector != null) {
        if (!device.wait(Until.hasObject(readySelector), TAB_CLICK_SETTLE_MS)) {
            helper.findTab(tabLabel)?.click()
            waitForObject(readySelector, tabLabel)
        }
    }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.flingScrollable(
    passes: Int = 1,
    selector: BySelector = By.scrollable(true),
    useSheetMargin: Boolean = false,
) {
    if (device.findObject(selector) == null) return
    val helper = BenchJourneyHelper(this)
    helper.flingDirection(
        selector = selector,
        direction = Direction.DOWN,
        passes = passes,
        useSheetMargin = useSheetMargin,
    )
    helper.flingDirection(
        selector = selector,
        direction = Direction.UP,
        passes = passes,
        useSheetMargin = useSheetMargin,
    )
}

internal fun MacrobenchmarkScope.openAndCloseDetail(spec: DetailJourneySpec) {
    val card =
        device.findObject(By.text(spec.primaryLabel))
            ?: device.findObject(By.text(spec.fallbackLabel))
            ?: error("No card found for ${spec.detailName}")
    card.click()
    val detailOpened =
        device.wait(Until.hasObject(spec.detailReady), TAB_CLICK_SETTLE_MS) ||
            device.wait(Until.hasObject(spec.fallbackDetailReady), UI_TIMEOUT_MS)
    check(detailOpened) { "Timed out waiting for ${spec.detailName}" }
    device.waitForIdle()
    flingScrollable(passes = 1)
    if (device.findObject(By.pkg(PACKAGE_NAME).desc(LABEL_BACK)) != null) {
        val backedOut = device.pressBack()
        val returned = device.wait(Until.hasObject(spec.returnReady), TAB_CLICK_SETTLE_MS)
        if (!backedOut && !returned) {
            try {
                device.findObject(By.pkg(PACKAGE_NAME).desc(LABEL_BACK))?.click()
            } catch (e: StaleObjectException) {
                Log.d(LOG_TAG, "Back button exited during transition back to ${spec.returnName}", e)
            }
        }
        waitForObject(spec.returnReady, spec.returnName)
    }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.openAndExerciseBluetoothSheet(exerciseBackStep: Boolean = false) {
    val helper = BenchJourneyHelper(this)
    if (device.findObject(By.text(LABEL_PAIR_BLUETOOTH)) == null) {
        helper.flingDirection(
            selector = By.scrollable(true),
            direction = Direction.UP,
            passes = REALISTIC_FLING_PASSES,
        )
    }
    waitForObject(By.text(LABEL_PAIR_BLUETOOTH), LABEL_PAIR_BLUETOOTH)
    val pairButton =
        checkNotNull(device.findObject(By.text(LABEL_PAIR_BLUETOOTH))) {
            "$LABEL_PAIR_BLUETOOTH button disappeared"
        }
    pairButton.click()
    waitForObject(By.text(LABEL_BT_STEP1_SUBTITLE), LABEL_PAIR_BLUETOOTH)
    waitForObject(By.text(LABEL_CONTINUE), LABEL_CONTINUE)
    checkNotNull(device.findObject(By.text(LABEL_CONTINUE))).click()
    waitForObject(By.text(LABEL_CONNECT_TO_A_DEVICE), LABEL_CONNECT_TO_A_DEVICE)
    device.waitForIdle()
    val sheetSelector =
        By.scrollable(true).hasDescendant(
            By.text(
                Pattern.compile(
                    "$LABEL_MAKE_DISCOVERABLE|$LABEL_ALLOW_BLUETOOTH|$LABEL_TURN_ON_BT|" +
                        "$LABEL_OPEN_SETTINGS|${Pattern.quote(LABEL_BT_UNSUPPORTED)}",
                ),
            ),
        )
    flingScrollable(passes = 1, selector = sheetSelector, useSheetMargin = true)
    helper.dismissBluetoothSheet(exerciseBackStep = exerciseBackStep)
}

internal fun MacrobenchmarkScope.openAndDismissCustomConnectionSheet() {
    if (device.findObject(By.text(LABEL_CUSTOM_CONNECTION)) == null) {
        BenchJourneyHelper(this).flingDirection(
            selector = By.scrollable(true),
            direction = Direction.UP,
            passes = REALISTIC_FLING_PASSES,
        )
    }
    waitForObject(By.text(LABEL_CUSTOM_CONNECTION), LABEL_CUSTOM_CONNECTION)
    val customButton =
        checkNotNull(device.findObject(By.text(LABEL_CUSTOM_CONNECTION))) {
            "$LABEL_CUSTOM_CONNECTION button disappeared"
        }
    customButton.click()
    waitForObject(By.text(LABEL_ADVANCED), LABEL_CUSTOM_CONNECTION)
    device.findObject(By.text(LABEL_ADVANCED))?.click()
    waitForObject(By.text(LABEL_CUSTOM_UDP_PORT), LABEL_ADVANCED)
    device.findObject(By.text(LABEL_MOONLIGHT_HOST))?.click()
    device.waitForIdle()
    device.findObject(By.text(LABEL_SATELLITE))?.click()
    device.waitForIdle()
    waitForObject(By.text(LABEL_CANCEL), LABEL_CANCEL)
    checkNotNull(device.findObject(By.text(LABEL_CANCEL))).click()
    waitUntilGone(By.text(LABEL_CUSTOM_UDP_PORT), LABEL_CUSTOM_CONNECTION)
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.waitForObject(
    selector: BySelector,
    description: String,
) {
    check(device.wait(Until.hasObject(selector), UI_TIMEOUT_MS)) {
        "Timed out waiting for $description"
    }
}

internal fun MacrobenchmarkScope.waitUntilGone(
    selector: BySelector,
    description: String,
) {
    check(device.wait(Until.gone(selector), UI_TIMEOUT_MS)) {
        "Timed out waiting for $description to dismiss"
    }
}

private class BenchJourneyHelper(
    private val scope: MacrobenchmarkScope,
) {
    fun findTab(tabLabel: String): UiObject2? {
        val device = scope.device
        val clickableCandidates =
            device.findObjects(By.pkg(PACKAGE_NAME).clickable(true).hasDescendant(By.text(tabLabel)))
        val nonButtonTabs = clickableCandidates.filter { it.className != CLASS_ANDROID_BUTTON }
        return nonButtonTabs.maxByOrNull { it.visibleBounds.bottom }
            ?: clickableCandidates.maxByOrNull { it.visibleBounds.bottom }
            ?: device.findObjects(By.pkg(PACKAGE_NAME).text(tabLabel)).maxByOrNull { it.visibleBounds.bottom }
    }

    fun dismissBluetoothSheet(exerciseBackStep: Boolean) {
        val device = scope.device
        if (exerciseBackStep) {
            val backButton = device.findObject(By.text(LABEL_BACK))
            if (backButton != null) {
                backButton.click()
                scope.waitForObject(By.text(LABEL_BT_STEP1_SUBTITLE), LABEL_PAIR_BLUETOOTH)
            }
        }
        val cancelButton = device.findObject(By.text(LABEL_CANCEL))
        if (cancelButton != null) {
            cancelButton.click()
        } else {
            val backedOut = device.pressBack()
            if (!backedOut) device.waitForIdle()
        }
        scope.waitUntilGone(By.text(LABEL_CONNECT_TO_A_DEVICE), LABEL_CONNECT_TO_A_DEVICE)
        scope.waitUntilGone(By.text(LABEL_BT_STEP1_SUBTITLE), LABEL_PAIR_BLUETOOTH)
        device.waitForIdle()
    }

    fun flingDirection(
        selector: BySelector,
        direction: Direction,
        passes: Int,
        useSheetMargin: Boolean = false,
    ) {
        val device = scope.device
        var moved = false
        var remaining = passes
        while (remaining > 0) {
            remaining--
            val scrollable = device.findObject(selector) ?: break
            if (useSheetMargin) {
                scrollable.setGestureMarginPercentage(SHEET_GESTURE_MARGIN_PERCENT)
            } else {
                scrollable.setGestureMargin(device.displayWidth / GESTURE_MARGIN_DIVISOR)
            }
            val canContinue = scrollable.fling(direction)
            if (canContinue) moved = true
            device.waitForIdle()
            if (!canContinue) break
        }
        if (!moved) device.waitForIdle()
    }
}
