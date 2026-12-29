// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.PairResponse
import com.tinkernorth.dish.core.net.HttpReply
import kotlinx.serialization.json.Json

internal const val HTTP_FORBIDDEN = 403
internal const val HTTP_TOO_MANY_REQUESTS = 429
internal const val ERROR_PAIRING_WINDOW_CLOSED = "pairingWindowClosed"
internal const val ERROR_RATE_LIMITED = "rateLimited"
internal const val ERROR_PIN_BURNED = "pinBurned"
internal const val CODE_PAKE_CONFIRM_FAILED = "pakeConfirmFailed"

private const val HTTP_SUCCESS_MIN = 200
private const val HTTP_SUCCESS_MAX = 299

internal fun decodePairResponse(
    json: Json,
    body: String,
): PairResponse? = runCatching { json.decodeFromString(PairResponse.serializer(), body) }.getOrNull()

internal fun parseRateLimitedPairingError(
    json: Json,
    body: String,
): ConnectionError {
    val decoded = decodePairResponse(json, body)
    return ConnectionError.PairingRateLimited(decoded?.retryAfterSec?.takeIf { it > 0 })
}

internal fun parseForbiddenPairingError(
    json: Json,
    body: String,
): ConnectionError {
    val reason = decodePairResponse(json, body)?.error?.takeIf(String::isNotBlank)
    return if (reason == null || reason == ERROR_PAIRING_WINDOW_CLOSED) {
        ConnectionError.PairingWindowClosed
    } else {
        pairingRefusal(reason)
    }
}

internal fun classifyApprovalReplyError(
    reply: HttpReply?,
    protocol: SatelliteProtocolNegotiator,
    json: Json,
): ConnectionError? =
    when {
        reply == null || reply.unreachable -> unreachableMessage(reply)
        reply.status == HTTP_FORBIDDEN -> parseForbiddenPairingError(json, reply.body)
        reply.status == HTTP_TOO_MANY_REQUESTS -> parseRateLimitedPairingError(json, reply.body)
        reply.status == SatelliteProtocolNegotiator.HTTP_SERVICE_UNAVAILABLE -> ConnectionError.ServerBusy
        reply.status == SatelliteProtocolNegotiator.HTTP_CONFLICT -> protocol.protocolRejectMessage(reply.body)
        reply.status !in HTTP_SUCCESS_MIN..HTTP_SUCCESS_MAX -> classifyNonSuccessApprovalBody(json, reply.body)
        else -> classifySuccessBodyApprovalError(json, reply.body)
    }

private fun classifyNonSuccessApprovalBody(
    json: Json,
    body: String,
): ConnectionError {
    val decoded = decodePairResponse(json, body)
    return when (decoded?.error) {
        ERROR_PAIRING_WINDOW_CLOSED -> ConnectionError.PairingWindowClosed
        ERROR_RATE_LIMITED, ERROR_PIN_BURNED ->
            ConnectionError.PairingRateLimited(decoded.retryAfterSec?.takeIf { it > 0 })
        else -> pairingRefusal(decoded?.error)
    }
}

private fun classifySuccessBodyApprovalError(
    json: Json,
    body: String,
): ConnectionError? {
    val decoded = decodePairResponse(json, body) ?: return null
    return when (decoded.error) {
        ERROR_PAIRING_WINDOW_CLOSED -> ConnectionError.PairingWindowClosed
        ERROR_RATE_LIMITED, ERROR_PIN_BURNED ->
            ConnectionError.PairingRateLimited(decoded.retryAfterSec?.takeIf { it > 0 })
        else -> null
    }
}
