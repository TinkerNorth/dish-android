// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.text.format.Formatter
import com.tinkernorth.dish.R
import java.util.Locale
import kotlin.math.roundToInt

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

fun formatInstallSizeBytes(
    context: Context,
    bytes: Long,
): String = if (bytes <= 0L) "" else Formatter.formatShortFileSize(context, bytes).orEmpty()

fun formatPlaytimeCompact(
    context: Context,
    minutes: Int,
): String {
    if (minutes <= 0) return ""
    return when {
        minutes >= TEN_HOURS_IN_MINUTES ->
            context.getString(R.string.app_playtime_hours_whole, (minutes / MINUTES_PER_HOUR).roundToInt())
        minutes >= MINUTES_PER_HOUR_INT ->
            context.getString(R.string.app_playtime_hours_decimal, minutes / MINUTES_PER_HOUR)
        else ->
            context.getString(R.string.app_playtime_minutes, minutes)
    }
}

private const val MINUTES_PER_HOUR_INT = 60
private const val TEN_HOURS_IN_MINUTES = 600
private const val MINUTES_PER_HOUR = 60.0
