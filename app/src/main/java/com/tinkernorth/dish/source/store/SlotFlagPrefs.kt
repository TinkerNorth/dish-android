// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.SharedPreferences

// The per-slot toggles live side by side in one prefs file, each family behind its own prefix.
internal fun slotFlagKey(
    prefix: String,
    slotId: String,
): String = "$prefix$slotId"

// Every entry under [prefix]; an entry of another type is not a toggle and is left out.
internal fun readSlotFlags(
    prefs: SharedPreferences?,
    prefix: String,
): Map<String, Boolean> {
    if (prefs == null) return emptyMap()
    val entries =
        prefs.all
            .asSequence()
            .filter { it.key.startsWith(prefix) && it.value is Boolean }
            .associate { it.key.removePrefix(prefix) to (it.value as Boolean) }
    return if (entries.isEmpty()) emptyMap() else entries
}

// Flat snapshot of explicitly disabled slot ids for wait-free, allocation-free hot-path reads
// (RumbleRouter / FeedbackRouter): avoids StateFlow/Map lookups on every host feedback datagram.
internal fun disabledSlotArrayOf(flags: Map<String, Boolean>): Array<String> {
    var count = 0
    for (enabled in flags.values) {
        if (!enabled) count++
    }
    if (count == 0) return emptyArray()
    val out = ArrayList<String>(count)
    for ((slotId, enabled) in flags) {
        if (!enabled) out.add(slotId)
    }
    return out.toTypedArray()
}

internal fun slotEnabledIn(
    disabledSlots: Array<String>,
    slotId: String,
): Boolean {
    for (i in disabledSlots.indices) {
        if (disabledSlots[i] == slotId) return false
    }
    return true
}
