// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import com.tinkernorth.dish.source.store.DiagnosticsLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val EVENT_TIME_PATTERN = "HH:mm:ss"

private val EVENT_TIME_FORMAT = ThreadLocal<SimpleDateFormat>()

private fun eventTimeFormat(zone: TimeZone): SimpleDateFormat {
    val cached = EVENT_TIME_FORMAT.get()
    if (cached != null) {
        if (cached.timeZone != zone) {
            cached.timeZone = zone
        }
        return cached
    }
    return SimpleDateFormat(EVENT_TIME_PATTERN, Locale.US).apply {
        timeZone = zone
        EVENT_TIME_FORMAT.set(this)
    }
}

// Log lines are export material (English, fixed clock format), so bug reports paste uniformly.
internal fun formatEvent(
    entry: DiagnosticsLogEntry,
    zone: TimeZone = TimeZone.getDefault(),
): String {
    val time = eventTimeFormat(zone).format(Date(entry.atMs))
    return "$time [${entry.tag}] ${entry.message}"
}
