// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

internal fun parsePairRelayDeepLink(
    pathSegments: List<String>,
    queryParams: Map<String, String>,
): DishDeepLink.PairRelay? {
    val version = queryParams["v"]?.trim()
    val rawPin = (queryParams["pin"] ?: queryParams["code"])?.trim()
    val validVersion = pathSegments.isEmpty() && (version == null || version == "1")
    val validPin =
        rawPin != null &&
            rawPin.length in PAIR_RELAY_MIN_PIN_DIGITS..PAIR_RELAY_MAX_PIN_DIGITS &&
            rawPin.all(Char::isDigit)
    if (!validVersion || !validPin) return null
    val host = queryParams["host"]?.let(::sanitizePairRelayParam)
    val pcName = (queryParams["name"] ?: queryParams["pc"])?.let(::sanitizePairRelayParam)
    val protocol = parsePairRelayProtocol(queryParams["protocol"])
    return if ((host != null || pcName != null) && protocol != null) {
        DishDeepLink.PairRelay(host = host, pcName = pcName, pin = rawPin, protocol = protocol)
    } else {
        null
    }
}

private fun parsePairRelayProtocol(raw: String?): String? =
    when (raw?.trim()?.lowercase()) {
        null, "", "satellite" -> "satellite"
        "moonlight" -> "moonlight"
        else -> null
    }

private fun sanitizePairRelayParam(raw: String): String? {
    val cleaned =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch.code >= PAIR_RELAY_ASCII_PRINTABLE_MIN) append(ch)
            }
        }.trim()
    return if (cleaned.isNotEmpty() && cleaned.toByteArray(Charsets.UTF_8).size <= PAIR_RELAY_MAX_UTF8_BYTES) {
        cleaned
    } else {
        null
    }
}

private const val PAIR_RELAY_MIN_PIN_DIGITS = 4
private const val PAIR_RELAY_MAX_PIN_DIGITS = 8
private const val PAIR_RELAY_MAX_UTF8_BYTES = 255
private const val PAIR_RELAY_ASCII_PRINTABLE_MIN = 0x20
