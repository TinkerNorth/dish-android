// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Instrumentation
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.ui.main.PlaySurfaceActivity
import com.tinkernorth.dish.ui.screens.TV_DRAWER_CONTAINER_START
import org.junit.Assert.assertTrue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal fun hasHardwareVideoDecoderForTest(context: Context): Boolean {
    val device = ViewerDeviceSource(context)
    return device.decoders(device.panel()).isNotEmpty()
}

internal fun pairScreenSatelliteForTest(name: String = "Den PC"): Triple<FakeSatellite, FakeScreenSession, String> {
    val satellite = FakeSatellite()
    val session = FakeScreenSession(satellite)
    val server = satellite.server(name = name)
    val id = satelliteConnectionIdFor(server)
    AppSingletons.satellite.pairWithPin(server, "1234")
    assertTrue(
        "session should reach Live",
        await {
            AppSingletons.satellite
                .get(id)
                ?.state
                ?.value == SatelliteSessionState.Live
        },
    )
    assertTrue(
        "screen grant and apps should load",
        await {
            val screen = AppSingletons.screenController.screens.screenOf(id)
            screen?.grant?.granted == true && screen.state?.apps?.isNotEmpty() == true
        },
    )
    return Triple(satellite, session, id)
}

internal fun appWindowRootsForTest(
    instrumentation: Instrumentation,
    context: Context,
): List<AccessibilityNodeInfo> {
    val uiAutomation = instrumentation.uiAutomation
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        uiAutomation.clearCache()
    } else {
        uiAutomation.serviceInfo?.let { uiAutomation.serviceInfo = it }
    }
    val allowedPackages = setOf(context.packageName, "android")
    val active = uiAutomation.rootInActiveWindow?.takeIf { it.packageName?.toString() in allowedPackages }
    val fromWindows =
        uiAutomation.windows
            .sortedByDescending { it.layer }
            .mapNotNull { it.root }
            .filter { it.packageName?.toString() in allowedPackages }
    return listOfNotNull(active) + fromWindows
}

internal fun hasUiTextForTest(
    instrumentation: Instrumentation,
    context: Context,
    text: String,
    ignoreCase: Boolean = false,
): Boolean = appWindowRootsForTest(instrumentation, context).any { root -> hasVisibleText(root, text, ignoreCase) }

internal fun clickUiLabelForTest(
    instrumentation: Instrumentation,
    context: Context,
    label: String,
    allowTapFallback: Boolean = true,
) {
    assertTrue(
        "expected clickable label '$label' (visible=${dumpVisibleText(context.packageName)})",
        await { tryClickUiLabelForTest(instrumentation, context, label, allowTapFallback) },
    )
}

internal fun tryClickUiLabelForTest(
    instrumentation: Instrumentation,
    context: Context,
    label: String,
    allowTapFallback: Boolean = true,
): Boolean {
    for (root in appWindowRootsForTest(instrumentation, context)) {
        val button = findClickableButton(root, label)
        if (button != null && button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val textNode = findVisibleNodeWithExactText(root, label) ?: continue
        val clickable = nearestClickableAncestorForTest(textNode)
        if (clickable != null && clickable.isEnabled && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        if (allowTapFallback) {
            val bounds = visibleBounds(textNode)
            if (!bounds.isEmpty) {
                shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
                return true
            }
        }
    }
    return false
}

private fun nearestClickableAncestorForTest(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var cur: AccessibilityNodeInfo? = node
    while (cur != null) {
        if (cur.isClickable) return cur
        cur = cur.parent
    }
    return null
}

/**
 * Checks whether focus sits inside the TV right-hand content container rather than the leading
 * drawer rail. Drawer rows (collapsed or expanded) always begin at `TV_SAFE_HORIZONTAL` (`48 dp`,
 * collapsed right edge `104 dp`), while leading-edge content controls sit at `140 dp` and scale
 * `1.07x` (`TV_FOCUS_SCALE`) into the `124..140 dp` `TV_HALO_GUTTER` when focused.
 */
internal fun hasFocusedNodeInsideTvContentForTest(
    instrumentation: Instrumentation,
    context: Context,
): Boolean = appWindowRootsForTest(instrumentation, context).any { findFocusedTvContentNode(it, context) }

private fun findFocusedTvContentNode(
    node: AccessibilityNodeInfo,
    context: Context,
): Boolean {
    val contentStartPx = (TV_DRAWER_CONTAINER_START.value * context.resources.displayMetrics.density).toInt()
    if (node.isFocused) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.left >= contentStartPx) return true
    }
    for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        if (findFocusedTvContentNode(child, context)) return true
    }
    return false
}

internal fun describeFocusedNodesForTest(
    instrumentation: Instrumentation,
    context: Context,
): String {
    val rawDensity = context.resources.displayMetrics.density
    val density = rawDensity.coerceAtLeast(1f)
    val found = mutableListOf<String>()
    for (root in appWindowRootsForTest(instrumentation, context)) {
        collectFocusedNodesForTest(root, density, found)
    }
    return if (found.isEmpty()) "none" else found.distinct().joinToString(" | ")
}

private fun collectFocusedNodesForTest(
    node: AccessibilityNodeInfo,
    density: Float,
    out: MutableList<String>,
) {
    if (node.isFocused) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val label =
            node.text
                ?.toString()
                ?.takeIf(String::isNotBlank)
                ?: node.contentDescription
                    ?.toString()
                    ?.takeIf(String::isNotBlank)
                ?: node.className?.toString().orEmpty()
        val leftDp = (bounds.left / density).toInt()
        val topDp = (bounds.top / density).toInt()
        out += "$label@${leftDp}dp,${topDp}dp"
    }
    for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        collectFocusedNodesForTest(child, density, out)
    }
}

internal fun dispatchKeyOnPlayActivity(
    instrumentation: Instrumentation,
    activity: PlaySurfaceActivity,
    keyCode: Int,
    source: Int,
) {
    instrumentation.runOnMainSync { dispatchKeyPairOnMain(activity, keyCode, source) }
}

private fun dispatchKeyPairOnMain(
    activity: PlaySurfaceActivity,
    keyCode: Int,
    source: Int,
) {
    val now = SystemClock.uptimeMillis()
    val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, source)
    val up = KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, source)
    activity.dispatchKeyEvent(down)
    activity.dispatchKeyEvent(up)
}

internal fun isPlayViewVisible(
    instrumentation: Instrumentation,
    activity: PlaySurfaceActivity,
    viewId: Int,
): Boolean {
    val visible = AtomicBoolean(false)
    instrumentation.runOnMainSync { visible.set(activity.findViewById<View>(viewId).visibility == View.VISIBLE) }
    return visible.get()
}

internal fun isPlayViewFocused(
    instrumentation: Instrumentation,
    activity: PlaySurfaceActivity,
    viewId: Int,
): Boolean {
    val focused = AtomicBoolean(false)
    instrumentation.runOnMainSync { focused.set(activity.findViewById<View>(viewId).isFocused) }
    return focused.get()
}

internal fun readPlayTextView(
    instrumentation: Instrumentation,
    activity: PlaySurfaceActivity,
    viewId: Int,
): String {
    val out = AtomicReference("")
    instrumentation.runOnMainSync { out.set(readVisibleTextOnMain(activity, viewId)) }
    return out.get()
}

private fun readVisibleTextOnMain(
    activity: PlaySurfaceActivity,
    viewId: Int,
): String {
    val view = activity.findViewById<TextView>(viewId)
    return if (view.visibility == View.VISIBLE) view.text?.toString().orEmpty() else ""
}
