// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

internal fun activeWindowRoot(targetPackage: String): AccessibilityNodeInfo? {
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
    return root.takeIf { it.packageName?.toString() == targetPackage }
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
