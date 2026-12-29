// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import kotlinx.serialization.json.Json

private val shellBackStackJson = Json { ignoreUnknownKeys = true }

/** JSON-encoded `SavedStateHandle` persistence of [ShellEntry] stacks (safe for colons in host/slot IDs). */
fun encodeShellBackStack(entries: List<ShellEntry>): ArrayList<String> =
    ArrayList(entries.map { shellBackStackJson.encodeToString(ShellEntry.serializer(), it) })

fun decodeShellBackStack(encoded: List<String>?): List<ShellEntry> {
    if (encoded.isNullOrEmpty()) return listOf(ShellEntry.Tab(ShellPlace.HOME))
    val decoded = encoded.mapNotNull(::decodeShellEntry)
    return if (decoded.firstOrNull() == ShellEntry.Tab(ShellPlace.HOME)) {
        decoded
    } else {
        listOf(ShellEntry.Tab(ShellPlace.HOME)) + decoded.filterNot { it == ShellEntry.Tab(ShellPlace.HOME) }
    }
}

private fun decodeShellEntry(raw: String): ShellEntry? =
    runCatching { shellBackStackJson.decodeFromString(ShellEntry.serializer(), raw) }.getOrNull()
