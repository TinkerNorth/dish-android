// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.ScreenErrorDto
import java.net.HttpURLConnection

private const val HTTP_UNPROCESSABLE = 422
private val CAPACITY_EXHAUSTED_CODES =
    setOf(
        "STREAM_LIMIT_REACHED",
        "CAST_LIMIT_REACHED",
        "ENCODER_CAPACITY_EXHAUSTED",
        "VIRTUAL_DISPLAY_DRIVER_UNAVAILABLE",
    )

internal fun screenRefusalOf(
    status: Int,
    body: ScreenErrorDto?,
): ScreenAnswer<Nothing> {
    val fallbackDisplay =
        body?.fallbackAttachDisplayId?.takeIf(String::isNotBlank)
            ?: body?.fallbackDisplayId?.takeIf(String::isNotBlank)
    return when (status) {
        HttpURLConnection.HTTP_FORBIDDEN -> refusalForForbidden(body)
        HttpURLConnection.HTTP_NOT_FOUND -> refusalForNotFound(body)
        HTTP_UNPROCESSABLE ->
            if (body?.error == "nothingPlayable" || body?.code == "NOTHING_PLAYABLE") {
                ScreenAnswer.NothingPlayable
            } else {
                ScreenAnswer.Refused(status)
            }
        HttpURLConnection.HTTP_CONFLICT -> refusalForConflict(body, fallbackDisplay)
        HttpURLConnection.HTTP_UNAVAILABLE -> refusalForUnavailable(body, fallbackDisplay)
        else -> ScreenAnswer.Refused(status)
    }
}

private fun refusalForForbidden(body: ScreenErrorDto?): ScreenAnswer<Nothing> =
    when (body?.code) {
        "SCREEN_NOT_GRANTED" -> ScreenAnswer.NotGranted
        "TAKEOVER_REQUIRES_ADMIN" -> ScreenAnswer.TakeoverRequiresAdmin
        "FORBIDDEN" -> ScreenAnswer.Forbidden
        else -> ScreenAnswer.Refused(HttpURLConnection.HTTP_FORBIDDEN)
    }

private fun refusalForNotFound(body: ScreenErrorDto?): ScreenAnswer<Nothing> =
    when {
        body?.error == "unknownApp" || body?.code == "UNKNOWN_APP" -> ScreenAnswer.UnknownApp
        body?.error == "unknownTarget" || body?.code == "UNKNOWN_TARGET" -> ScreenAnswer.UnknownTarget
        else -> ScreenAnswer.Refused(HttpURLConnection.HTTP_NOT_FOUND)
    }

private fun refusalForConflict(
    body: ScreenErrorDto?,
    fallbackDisplay: String?,
): ScreenAnswer<Nothing> =
    when (body?.code) {
        "VIRTUAL_DISPLAY_LIMIT_REACHED" ->
            ScreenAnswer.VirtualDisplayLimitReached(
                maxVirtualDisplays = body.maxVirtualDisplays ?: 0,
                fallbackDisplayId = fallbackDisplay,
            )
        "SESSION_STARTED_BY_OTHER" -> ScreenAnswer.SessionStartedByOther(fallbackDisplayId = fallbackDisplay)
        else -> ScreenAnswer.Refused(HttpURLConnection.HTTP_CONFLICT)
    }

private fun refusalForUnavailable(
    body: ScreenErrorDto?,
    fallbackDisplay: String?,
): ScreenAnswer<Nothing> =
    when {
        body?.code == "VIRTUAL_DISPLAY_DRIVER_OUTDATED" ->
            ScreenAnswer.VirtualDisplayDriverOutdated(
                installedVersion = body.installedVersion?.takeIf(String::isNotBlank),
                bundledVersion = body.bundledVersion?.takeIf(String::isNotBlank),
                fallbackDisplayId = fallbackDisplay,
            )
        body?.code in CAPACITY_EXHAUSTED_CODES -> ScreenAnswer.EncoderCapacityExhausted
        else -> ScreenAnswer.Refused(HttpURLConnection.HTTP_UNAVAILABLE)
    }
