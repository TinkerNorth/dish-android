// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import java.util.Locale

fun formatAppSourceLabel(source: String?): String? {
    val clean = source?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return null
    return when (clean) {
        "steam" -> "Steam"
        "epic" -> "Epic"
        "gog" -> "GOG"
        "heroic" -> "Heroic"
        "lutris" -> "Lutris"
        "xbox" -> "Xbox"
        "playnite" -> "Playnite"
        "moonlight" -> "Moonlight"
        "local", "manual" -> "Local"
        else -> clean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }
}

fun formatInstallSizeBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gb = bytes / BYTES_PER_GB
    return if (gb >= 1.0) {
        String.format(Locale.US, "%.1f GB", gb)
    } else {
        val mb = (bytes / BYTES_PER_MB).coerceAtLeast(1L)
        "$mb MB"
    }
}

fun formatPlaytimeCompact(minutes: Int): String {
    if (minutes <= 0) return ""
    return if (minutes >= 60) {
        val hours = minutes / 60.0
        if (hours >= 10.0) {
            String.format(Locale.US, "%.0f h", hours)
        } else {
            String.format(Locale.US, "%.1f h", hours)
        }
    } else {
        "$minutes min"
    }
}

fun deterministicMonogramFor(title: String): String {
    val words = title.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase(Locale.ROOT)
        else -> (words[0].take(1) + words[1].take(1)).uppercase(Locale.ROOT)
    }
}

private const val BYTES_PER_MB = 1024L * 1024L
private const val BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0
