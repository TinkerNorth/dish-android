// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.ui.common.isReplayed
import com.tinkernorth.dish.ui.screens.AddHostTargetKind

/**
 * Strict allowlist representation of supported `dish://` deep links (N-12).
 *
 * Security invariant: NO deep link ever auto-mutates state (never binds, unbinds, forgets, pairs,
 * connects, or alters preferences). `CustomConnection` strictly prefills the add-by-address sheet
 * and requires an explicit tap on Connect.
 */
@Immutable
sealed interface DishDeepLink {
    data object Home : DishDeepLink

    data class BindingDetail(
        val slotId: String,
    ) : DishDeepLink

    data object Controllers : DishDeepLink

    data class ControllerDetail(
        val slotId: String,
    ) : DishDeepLink

    data object Connections : DishDeepLink

    data class PcDetail(
        val connectionId: String,
    ) : DishDeepLink

    data object Settings : DishDeepLink

    data object Diagnostics : DishDeepLink

    data object Setup : DishDeepLink

    data object Scan : DishDeepLink

    data class CustomConnection(
        val kind: AddHostTargetKind? = null,
        val host: String? = null,
        val udpPort: String? = null,
    ) : DishDeepLink

    data class PlayGamepad(
        val connectionId: String? = null,
    ) : DishDeepLink

    data class PlayTouchpad(
        val slotId: String? = null,
    ) : DishDeepLink

    data class PlayMouse(
        val connectionId: String? = null,
    ) : DishDeepLink

    data class PairRelay(
        val host: String?,
        val pcName: String?,
        val pin: String,
        val protocol: String = "satellite",
    ) : DishDeepLink

    data object Dim : DishDeepLink
}

/**
 * Consumes a `dish://` deep link from [intent] unless the intent was already consumed or replayed
 * from configuration recreation or Android Recents (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`).
 * Marks consumption via an intent extra (preserving `intent.data` so `Intent.filterEquals` stays
 * intact for ActivityManager and `ActivityScenario`).
 */
fun takeDishDeepLink(
    intent: Intent?,
    isRecreated: Boolean,
): DishDeepLink? {
    if (intent == null) return null
    val data = intent.data ?: return null
    if (intent.getBooleanExtra(EXTRA_DEEP_LINK_CONSUMED, false)) return null
    val isDishUri = data.scheme.equals(DISH_SCHEME, ignoreCase = true)
    val replayed = isReplayed(isRecreated = isRecreated, launchFlags = intent.flags)
    val parsed = if (replayed) null else parseDishDeepLink(data)
    if (parsed != null || (replayed && isDishUri)) {
        intent.putExtra(EXTRA_DEEP_LINK_CONSUMED, true)
    }
    return parsed
}

/**
 * Parses an Android [Uri] into a validated [DishDeepLink] or returns `null` for any unsupported
 * scheme, unknown route, malformed segment, or disallowed characters.
 */
fun parseDishDeepLink(uri: Uri?): DishDeepLink? {
    if (uri == null || !uri.isHierarchical) return null
    val queryParams =
        buildMap {
            for (name in uri.queryParameterNames) {
                uri.getQueryParameter(name)?.let { put(name, it) }
            }
        }
    return parseDishDeepLinkParts(
        scheme = uri.scheme,
        host = uri.host,
        pathSegments = uri.pathSegments,
        queryParams = queryParams,
    )
}

/**
 * Pure JVM parser for `dish://` deep link components.
 */
fun parseDishDeepLinkParts(
    scheme: String?,
    host: String?,
    pathSegments: List<String> = emptyList(),
    queryParams: Map<String, String> = emptyMap(),
): DishDeepLink? {
    if (!scheme.equals(DISH_SCHEME, ignoreCase = true)) return null
    val normalizedHost = host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (pathSegments.any { !isSafeSegment(it) }) return null
    return when (normalizedHost) {
        "home" -> if (pathSegments.isEmpty()) DishDeepLink.Home else null
        "bindings" -> parsePlaceOrDetail(pathSegments, DishDeepLink.Home, DishDeepLink::BindingDetail)
        "binding" -> parseSingleId(pathSegments)?.let(DishDeepLink::BindingDetail)
        "controllers" -> parsePlaceOrDetail(pathSegments, DishDeepLink.Controllers, DishDeepLink::ControllerDetail)
        "controller" -> parseSingleId(pathSegments)?.let(DishDeepLink::ControllerDetail)
        "connections" -> parsePlaceOrDetail(pathSegments, DishDeepLink.Connections, DishDeepLink::PcDetail)
        "pc" -> parseSingleId(pathSegments)?.let(DishDeepLink::PcDetail)
        "settings" -> if (pathSegments.isEmpty()) DishDeepLink.Settings else null
        "diagnostics" -> if (pathSegments.isEmpty()) DishDeepLink.Diagnostics else null
        "setup" -> if (pathSegments.isEmpty()) DishDeepLink.Setup else null
        "scan" -> if (pathSegments.isEmpty()) DishDeepLink.Scan else null
        "custom-connection" -> parseCustomConnectionPrefill(pathSegments, queryParams)
        "pair-relay" -> parsePairRelayDeepLink(pathSegments, queryParams)
        "play" -> parsePlayDeepLink(pathSegments, queryParams)
        "dim" -> if (pathSegments.isEmpty()) DishDeepLink.Dim else null
        else -> null
    }
}

private fun parsePlaceOrDetail(
    pathSegments: List<String>,
    rootPlace: DishDeepLink,
    detailFactory: (String) -> DishDeepLink,
): DishDeepLink? = if (pathSegments.isEmpty()) rootPlace else parseSingleId(pathSegments)?.let(detailFactory)

private fun parseSingleId(pathSegments: List<String>): String? {
    if (pathSegments.size != 1) return null
    return sanitizeIdentifier(pathSegments[0])
}

private fun parseCustomConnectionPrefill(
    pathSegments: List<String>,
    queryParams: Map<String, String>,
): DishDeepLink.CustomConnection? {
    if (pathSegments.isNotEmpty()) return null
    val rawProtocol = queryParams["protocol"] ?: queryParams["kind"]
    val kind =
        when (rawProtocol?.trim()?.lowercase()) {
            "satellite" -> AddHostTargetKind.SATELLITE
            "moonlight" -> AddHostTargetKind.MOONLIGHT
            else -> null
        }
    val host = queryParams["host"]?.let(::sanitizePrefillValue)
    val udpPort =
        queryParams["udp"]
            ?.trim()
            ?.takeIf { raw -> raw.isNotEmpty() && raw.length <= MAX_PORT_CHARS && raw.all(Char::isDigit) }
    return DishDeepLink.CustomConnection(kind = kind, host = host, udpPort = udpPort)
}

private fun parsePlayDeepLink(
    pathSegments: List<String>,
    queryParams: Map<String, String>,
): DishDeepLink? {
    if (pathSegments.size != 1) return null
    return when (pathSegments[0].lowercase()) {
        "gamepad" -> DishDeepLink.PlayGamepad(connectionId = queryParams["pc"]?.let(::sanitizeIdentifier))
        "touchpad" -> DishDeepLink.PlayTouchpad(slotId = queryParams["slot"]?.let(::sanitizeIdentifier))
        "mouse" -> DishDeepLink.PlayMouse(connectionId = queryParams["pc"]?.let(::sanitizeIdentifier))
        else -> null
    }
}

private fun isSafeSegment(segment: String): Boolean {
    if (segment.isEmpty() || segment.length > MAX_IDENTIFIER_LEN) return false
    if (segment == "." || segment == "..") return false
    return segment.none { ch -> ch.code < ASCII_PRINTABLE_MIN || ch == '/' || ch == '\\' }
}

private fun sanitizeIdentifier(raw: String): String? {
    val trimmed = raw.trim()
    if (!isSafeSegment(trimmed)) return null
    return trimmed
}

private fun sanitizePrefillValue(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_PREFILL_LEN) return null
    if (trimmed.any { ch -> ch.code < ASCII_PRINTABLE_MIN }) return null
    return trimmed
}

const val DISH_SCHEME = "dish"
internal const val EXTRA_DEEP_LINK_CONSUMED = "com.tinkernorth.dish.extra.DEEP_LINK_CONSUMED"
private const val MAX_IDENTIFIER_LEN = 128
private const val MAX_PREFILL_LEN = 256
private const val MAX_PORT_CHARS = 5
private const val ASCII_PRINTABLE_MIN = 0x20
