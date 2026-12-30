// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import java.io.File

// AtomicFile swaps a file in by renaming it over the old one. Android always can; a JVM that cannot
// (JDK 21 on Windows) has no replaced picture to show.
internal fun renamesOverAFile(dir: File): Boolean {
    val newer = File(dir, "probe.new").apply { writeText("new") }
    val older = File(dir, "probe").apply { writeText("old") }
    val swapped = newer.renameTo(older) && older.readText() == "new"
    newer.delete()
    older.delete()
    return swapped
}
