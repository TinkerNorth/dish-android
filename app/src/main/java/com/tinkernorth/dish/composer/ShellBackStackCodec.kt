// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

/** Compact line-delimited serializer for 1-key `SavedStateHandle` persistence of [ShellEntry] stacks. */
fun encodeShellBackStack(entries: List<ShellEntry>): ArrayList<String> =
    ArrayList(
        entries.map { entry ->
            when (entry) {
                is ShellEntry.Tab -> "tab:${entry.place.name}"
                is ShellEntry.PcDetail -> "pc:${if (entry.scrollToScreenAndSound) "1" else "0"}:${entry.connectionId}"
                is ShellEntry.AppLibrary -> "lib:${entry.connectionId}"
                is ShellEntry.ControllerDetail -> "ctrl:${entry.slotId}"
                is ShellEntry.EditBinding -> "edit:${entry.preselectedHostId.orEmpty()}:${entry.slotId}"
                is ShellEntry.ButtonRemap -> "remap:${entry.slotId}"
            }
        },
    )

fun decodeShellBackStack(encoded: List<String>?): List<ShellEntry> {
    if (encoded.isNullOrEmpty()) return listOf(ShellEntry.Tab(ShellPlace.HOME))
    val decoded = encoded.mapNotNull(::decodeShellEntry)
    return if (decoded.firstOrNull() == ShellEntry.Tab(ShellPlace.HOME)) {
        decoded
    } else {
        listOf(ShellEntry.Tab(ShellPlace.HOME)) + decoded.filterNot { it == ShellEntry.Tab(ShellPlace.HOME) }
    }
}

private fun decodeShellEntry(raw: String): ShellEntry? {
    val firstColon = raw.indexOf(':')
    if (firstColon <= 0) return null
    val kind = raw.substring(0, firstColon)
    val rest = raw.substring(firstColon + 1)
    return when (kind) {
        "tab" -> ShellPlace.entries.firstOrNull { it.name == rest }?.let(ShellEntry::Tab)
        "pc" -> decodePcDetailEntry(rest)
        "lib" -> rest.takeIf(String::isNotEmpty)?.let(ShellEntry::AppLibrary)
        "ctrl" -> rest.takeIf(String::isNotEmpty)?.let(ShellEntry::ControllerDetail)
        "edit" -> decodeEditBindingEntry(rest)
        "remap" -> rest.takeIf(String::isNotEmpty)?.let(ShellEntry::ButtonRemap)
        else -> null
    }
}

private fun decodePcDetailEntry(rest: String): ShellEntry.PcDetail? {
    val sep = rest.indexOf(':')
    if (sep <= 0) return null
    val scroll = rest.substring(0, sep) == "1"
    val id = rest.substring(sep + 1).takeIf(String::isNotEmpty) ?: return null
    return ShellEntry.PcDetail(connectionId = id, scrollToScreenAndSound = scroll)
}

private fun decodeEditBindingEntry(rest: String): ShellEntry.EditBinding? {
    val sep = rest.indexOf(':')
    if (sep < 0) return null
    val hostId = rest.substring(0, sep).takeIf(String::isNotEmpty)
    val slotId = rest.substring(sep + 1).takeIf(String::isNotEmpty) ?: return null
    return ShellEntry.EditBinding(slotId = slotId, preselectedHostId = hostId)
}
