// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

internal const val PACKAGE_NAME = "com.tinkernorth.dish"
internal const val UI_TIMEOUT_MS = 10_000L
internal const val SETTINGS_FLING_PASSES = 3

internal const val LABEL_SKIP = "Skip"
internal const val LABEL_HOME = "Home"
internal const val LABEL_CONTROLLERS = "Controllers"
internal const val LABEL_CONNECTIONS = "Connections"
internal const val LABEL_SETTINGS = "Settings"
internal const val LABEL_DISH = "DISH"
internal const val LABEL_ADD = "Add"
internal const val LABEL_SENDS_TO = "Sends to"
internal const val LABEL_BACK = "Back"
internal const val LABEL_CANCEL = "Cancel"
internal const val LABEL_CONTINUE = "Continue"
internal const val LABEL_PAIR_BLUETOOTH = "Pair Bluetooth"
internal const val LABEL_CUSTOM_CONNECTION = "Custom connection"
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

private const val TAB_CLICK_SETTLE_MS = 2_000L
private const val GESTURE_MARGIN_DIVISOR = 5
private const val SHEET_GESTURE_MARGIN_PERCENT = 0.15f

internal fun MacrobenchmarkScope.dismissOnboardingIfShown() {
    val startSelector = By.text(Pattern.compile("$LABEL_SKIP|$LABEL_HOME"))
    check(device.wait(Until.hasObject(startSelector), UI_TIMEOUT_MS)) {
        "Neither $LABEL_SKIP nor $LABEL_HOME appeared on launch"
    }
    val skip = device.findObject(By.text(LABEL_SKIP))
    if (skip != null) {
        skip.click()
        waitForObject(By.text(LABEL_HOME), LABEL_HOME)
    }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.navigateToTab(
    tabLabel: String,
    readySelector: BySelector? = null,
) {
    val clickableTab = By.clickable(true).hasDescendant(By.text(tabLabel))
    waitForObject(By.text(tabLabel), tabLabel)
    val tab =
        device.findObject(clickableTab)
            ?: checkNotNull(device.findObject(By.text(tabLabel))) {
                "Tab $tabLabel disappeared before click"
            }
    tab.click()
    if (readySelector != null) {
        if (!device.wait(Until.hasObject(readySelector), TAB_CLICK_SETTLE_MS)) {
            val retryTab = device.findObject(clickableTab) ?: device.findObject(By.text(tabLabel))
            retryTab?.click()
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
    flingDirection(
        selector = selector,
        direction = Direction.DOWN,
        passes = passes,
        useSheetMargin = useSheetMargin,
    )
    flingDirection(
        selector = selector,
        direction = Direction.UP,
        passes = passes,
        useSheetMargin = useSheetMargin,
    )
}

internal fun MacrobenchmarkScope.openAndExerciseBluetoothSheet(exerciseBackStep: Boolean = false) {
    if (device.findObject(By.text(LABEL_PAIR_BLUETOOTH)) == null) {
        flingDirection(selector = By.scrollable(true), direction = Direction.UP, passes = 1)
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
    dismissBluetoothSheet(exerciseBackStep = exerciseBackStep)
}

internal fun MacrobenchmarkScope.openAndDismissCustomConnectionSheet() {
    if (device.findObject(By.text(LABEL_CUSTOM_CONNECTION)) == null) {
        flingDirection(selector = By.scrollable(true), direction = Direction.UP, passes = 1)
    }
    waitForObject(By.text(LABEL_CUSTOM_CONNECTION), LABEL_CUSTOM_CONNECTION)
    val customButton =
        checkNotNull(device.findObject(By.text(LABEL_CUSTOM_CONNECTION))) {
            "$LABEL_CUSTOM_CONNECTION button disappeared"
        }
    customButton.click()
    waitForObject(By.text(LABEL_CUSTOM_UDP_PORT), LABEL_CUSTOM_CONNECTION)
    clickTextIfPresent(LABEL_MOONLIGHT_HOST)
    clickTextIfPresent(LABEL_SATELLITE)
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

internal fun MacrobenchmarkScope.clickTextIfPresent(text: String) {
    val target = device.findObject(By.text(text)) ?: return
    target.click()
    device.waitForIdle()
}

private fun MacrobenchmarkScope.dismissBluetoothSheet(exerciseBackStep: Boolean) {
    if (exerciseBackStep) {
        val backButton = device.findObject(By.text(LABEL_BACK))
        if (backButton != null) {
            backButton.click()
            waitForObject(By.text(LABEL_BT_STEP1_SUBTITLE), LABEL_PAIR_BLUETOOTH)
        }
    }
    val cancelButton = device.findObject(By.text(LABEL_CANCEL))
    if (cancelButton != null) {
        cancelButton.click()
    } else {
        val backedOut = device.pressBack()
        if (!backedOut) device.waitForIdle()
    }
    waitUntilGone(By.text(LABEL_CONNECT_TO_A_DEVICE), LABEL_CONNECT_TO_A_DEVICE)
    waitUntilGone(By.text(LABEL_BT_STEP1_SUBTITLE), LABEL_PAIR_BLUETOOTH)
    device.waitForIdle()
}

private fun MacrobenchmarkScope.flingDirection(
    selector: BySelector,
    direction: Direction,
    passes: Int,
    useSheetMargin: Boolean = false,
) {
    var moved = false
    repeat(passes) {
        val scrollable = device.findObject(selector)
        if (scrollable != null) {
            if (useSheetMargin) {
                scrollable.setGestureMarginPercentage(SHEET_GESTURE_MARGIN_PERCENT)
            } else {
                scrollable.setGestureMargin(device.displayWidth / GESTURE_MARGIN_DIVISOR)
            }
            if (scrollable.fling(direction)) moved = true
            device.waitForIdle()
        }
    }
    if (!moved) device.waitForIdle()
}
