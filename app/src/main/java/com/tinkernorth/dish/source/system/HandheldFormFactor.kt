// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import java.util.Locale

/**
 * Pure read-only hardware check used solely for Satellite host telemetry (`clientFormFactor =
 * "handheld"`). Android UI chrome uses D-80 responsive breakpoints unconditionally (D-113).
 */
fun isKnownAndroidHandheldHardware(
    manufacturer: String?,
    model: String?,
    device: String?,
): Boolean {
    val combined = listOfNotNull(manufacturer, model, device).joinToString(" ").lowercase(Locale.ROOT)
    return KNOWN_HANDHELD_TOKENS.any { token -> token in combined }
}

private val KNOWN_HANDHELD_TOKENS =
    listOf(
        "odin",
        "retroid",
        "razer edge",
        "g cloud",
        "gr0006",
        "ayaneo",
        "gpd",
        "abxylute",
        "ayn",
        "anbernic",
        "powkiddy",
        "portal",
        "pocket s",
    )
