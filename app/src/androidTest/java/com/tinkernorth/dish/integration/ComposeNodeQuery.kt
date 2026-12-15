// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry

internal fun activeWindowRoot(targetPackage: String): AccessibilityNodeInfo? {
    val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    clearAccessibilityCache(uiAutomation)
    val active = uiAutomation.rootInActiveWindow
    if (active?.packageName?.toString() == targetPackage) return active
    return uiAutomation.windows
        .asSequence()
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root }
        .firstOrNull { it.packageName?.toString() == targetPackage }
}

private fun clearAccessibilityCache(uiAutomation: UiAutomation) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        uiAutomation.clearCache()
    } else {
        // On API 28-32, re-applying serviceInfo synchronously clears AccessibilityInteractionClient's
        // node cache so virtual Compose subtrees updated after initial attach are not masked.
        uiAutomation.serviceInfo?.let { uiAutomation.serviceInfo = it }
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
