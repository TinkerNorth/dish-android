// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.input

// Android hands a framework pad's events, and the on-screen pad's touches, to the focused window
// only. A Direct pad is read by its own poller, so it plays with no window at all.
internal fun slotNeedsTheWindow(slotId: String): Boolean {
    val deviceId = slotId.toIntOrNull() ?: return true
    return !isSyntheticId(deviceId)
}

internal fun windowFedPadIds(deviceIds: Set<Int>): List<Int> = deviceIds.filterNot(::isSyntheticId)
