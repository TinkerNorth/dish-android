// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val LEGACY_CACHE_CLEAR_MIN_WAIT_MS = 1_000L
private const val LEGACY_CACHE_CLEAR_INTERVAL_MS = 1_500L
private val legacyAccessibilityQueryUsed = AtomicBoolean(false)
private val lastLegacyCacheClearMs = AtomicLong(0L)

internal fun activeWindowRoot(targetPackage: String): AccessibilityNodeInfo? {
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    prepareAccessibilityRead(uiAutomation)
    val active = uiAutomation.rootInActiveWindow
    if (active?.packageName?.toString() == targetPackage) return active
    return uiAutomation.windows
        .asSequence()
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root }
        .firstOrNull { it.packageName?.toString() == targetPackage }
}

/**
 * Returns the application root for [targetPackage] only once no non-application popup window
 * owned by [targetPackage] (such as a dismissing Compose `DropdownMenu` panel) remains attached.
 */
internal fun applicationRootWithoutPanels(targetPackage: String): AccessibilityNodeInfo? {
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    prepareAccessibilityRead(uiAutomation)
    val windows = uiAutomation.windows
    val hasPackagePanel =
        windows.any { window ->
            window.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                window.root?.packageName?.toString() == targetPackage
        }
    if (hasPackagePanel) return null
    val active = uiAutomation.rootInActiveWindow
    if (active?.packageName?.toString() == targetPackage) return active
    return windows
        .asSequence()
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root }
        .firstOrNull { it.packageName?.toString() == targetPackage }
}

/**
 * Evaluates [predicate] against every accessible window belonging to [targetPackage], including
 * `TYPE_APPLICATION_PANEL` popup windows (such as Compose `DropdownMenu`).
 */
internal fun anyPackageWindowMatches(
    targetPackage: String,
    predicate: (AccessibilityNodeInfo) -> Boolean,
): Boolean {
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    prepareAccessibilityRead(uiAutomation)
    val active = uiAutomation.rootInActiveWindow
    if (active?.packageName?.toString() == targetPackage && predicate(active)) return true
    return uiAutomation.windows
        .asSequence()
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() == targetPackage }
        .any(predicate)
}

internal fun dumpWindowSummary(): String {
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val active = uiAutomation.rootInActiveWindow
    val activeDesc = active?.let { "${it.packageName}" } ?: "null"
    val windows =
        uiAutomation.windows.joinToString(separator = ", ") { w ->
            "type=${w.type}/focused=${w.isFocused}/active=${w.isActive}/pkg=${w.root?.packageName}"
        }
    return "active=$activeDesc windows=[$windows]"
}

private fun prepareAccessibilityRead(uiAutomation: UiAutomation) {
    ensureInteractiveWindowsEnabled(uiAutomation)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        uiAutomation.clearCache()
    } else {
        // On API 28-32, do not call setServiceInfo() before every read: doing so tears down and
        // asynchronously recomputes AccessibilityManagerService's window list. Mark the query so
        // await() can issue a throttled cache flush only if a condition stays unmet.
        legacyAccessibilityQueryUsed.set(true)
    }
}

private fun ensureInteractiveWindowsEnabled(uiAutomation: UiAutomation) {
    val info = uiAutomation.serviceInfo ?: return
    if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        uiAutomation.serviceInfo = info
        lastLegacyCacheClearMs.set(SystemClock.uptimeMillis())
    }
}

/**
 * Issues a rate-limited `serviceInfo` refresh on API 28-32 after an accessibility-based [await]
 * predicate has remained unmet for [LEGACY_CACHE_CLEAR_MIN_WAIT_MS], clearing any stale virtual
 * Compose node cached in `AccessibilityInteractionClient` without livelocking
 * `WindowsForAccessibilityObserver`.
 */
internal fun flushLegacyAccessibilityCacheIfDue(waitStartedUptimeMs: Long) {
    val now = SystemClock.uptimeMillis()
    val eligible =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            legacyAccessibilityQueryUsed.getAndSet(false) &&
            now - waitStartedUptimeMs >= LEGACY_CACHE_CLEAR_MIN_WAIT_MS
    if (!eligible) return
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val hasWindows = uiAutomation.rootInActiveWindow != null || uiAutomation.windows.isNotEmpty()
    val previous = lastLegacyCacheClearMs.get()
    if (hasWindows && now - previous >= LEGACY_CACHE_CLEAR_INTERVAL_MS && lastLegacyCacheClearMs.compareAndSet(previous, now)) {
        uiAutomation.serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            uiAutomation.serviceInfo = info
        }
    }
}

internal fun dumpVisibleText(targetPackage: String): String {
    val root = activeWindowRoot(targetPackage)
    if (root == null) {
        val activePkg =
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation.rootInActiveWindow
                ?.packageName
        return "no root for $targetPackage (active=$activePkg)"
    }
    val labels = mutableListOf<String>()
    collectVisibleLabels(root, labels)
    return labels.joinToString(separator = " | ")
}

private fun collectVisibleLabels(
    node: AccessibilityNodeInfo,
    out: MutableList<String>,
) {
    if (!node.isVisibleToUser) return
    val text =
        node.text
            ?.toString()
            ?.trim()
            .orEmpty()
    val desc =
        node.contentDescription
            ?.toString()
            ?.trim()
            .orEmpty()
    if (text.isNotEmpty()) out += text
    if (desc.isNotEmpty() && desc != text) out += "[$desc]"
    for (i in 0 until node.childCount) {
        node.getChild(i)?.let { collectVisibleLabels(it, out) }
    }
}

internal fun hasVisibleText(
    node: AccessibilityNodeInfo,
    expected: String,
    ignoreCase: Boolean = false,
): Boolean {
    if (!node.isVisibleToUser) return false
    val matchesSelf =
        node.text?.toString()?.contains(expected, ignoreCase = ignoreCase) == true ||
            node.contentDescription?.toString()?.contains(expected, ignoreCase = ignoreCase) == true
    return matchesSelf ||
        (0 until node.childCount).any { idx ->
            node.getChild(idx)?.let { hasVisibleText(it, expected, ignoreCase = ignoreCase) } == true
        }
}

// Post-order DFS prefers inner clickable buttons over an enclosing clickable Card container.
internal fun findClickableButton(
    node: AccessibilityNodeInfo,
    label: String,
): AccessibilityNodeInfo? {
    if (!node.isVisibleToUser) return null
    val childMatch =
        (0 until node.childCount).firstNotNullOfOrNull { idx ->
            node.getChild(idx)?.let { findClickableButton(it, label) }
        }
    return childMatch ?: node.takeIf {
        it.isClickable && (nodeMatchesExactLabel(it, label) || hasUnclickableChildLabel(it, label))
    }
}

internal fun findVisibleNodeWithExactText(
    node: AccessibilityNodeInfo,
    label: String,
): AccessibilityNodeInfo? {
    if (!node.isVisibleToUser) return null
    if (nodeMatchesExactLabel(node, label)) return node
    return (0 until node.childCount).firstNotNullOfOrNull { idx ->
        node.getChild(idx)?.let { findVisibleNodeWithExactText(it, label) }
    }
}

internal fun visibleBounds(node: AccessibilityNodeInfo): Rect = Rect().also(node::getBoundsInScreen)

private fun nodeMatchesExactLabel(
    node: AccessibilityNodeInfo,
    label: String,
): Boolean =
    node.text?.toString()?.trim() == label ||
        node.contentDescription?.toString()?.trim() == label

private fun hasUnclickableChildLabel(
    node: AccessibilityNodeInfo,
    label: String,
): Boolean {
    for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        if (!child.isVisibleToUser || child.isClickable) continue
        if (nodeMatchesExactLabel(child, label) || hasUnclickableChildLabel(child, label)) return true
    }
    return false
}
