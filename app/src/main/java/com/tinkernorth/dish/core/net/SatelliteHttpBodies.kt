// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.net.URLEncoder

// The request bodies, headers and paths of the satellite REST routes (docs/contract.md), kept
// apart from the socket so each shape pins in a unit test. Byte for byte what the client sends.

internal const val HEADER_ACCEPT_LANGUAGE = "Accept-Language"
internal const val HEADER_IF_NONE_MATCH = "If-None-Match"
internal const val HEADER_CONTENT_TYPE = "Content-Type"
internal const val HEADER_DEVICE_ID = "X-Device-Id"
internal const val HEADER_HMAC_PROOF = "X-Hmac-Proof"
internal const val HEADER_ETAG = "ETag"
internal const val MIME_JSON = "application/json"

private const val PAIR_STATUS_PATH = "/api/pair/status"

@OptIn(ExperimentalSerializationApi::class)
private val bodyJson =
    Json {
        encodeDefaults = true
        explicitNulls = false
    }

@Serializable
private data class HostFeaturesRequestDto(
    val mouseControl: Boolean,
    val screen: Boolean? = null,
)

@Serializable
private data class SessionPutRequestDto(
    val deviceId: String,
    val deviceName: String,
    val protocolVersion: Int,
    val controllers: JsonElement,
    val hostFeatures: HostFeaturesRequestDto,
    val clientFormFactor: String? = null,
    val clientPlatform: String? = null,
)

@Serializable
private data class PairRequestDto(
    val deviceId: String,
    val deviceName: String,
    val protocolVersion: Int,
    val pin: String,
    val clientPin: String,
)

@Serializable
private data class DisconnectRequestDto(
    val deviceId: String,
)

@Serializable
private data class ErrorBodyDto(
    val error: String,
)

// PUT /api/connections: the declarative session upsert. `descriptorsJson` is the prebuilt
// `[{...}, ...]` controllers array (ControllerDescriptor owns its shape). `screen` is named only
// when it is asked for, and `clientFormFactor`/`clientPlatform` are emitted only when provided:
// a body that asks for nothing new is the one every satellite has always read.
internal fun sessionPutBody(
    deviceId: String,
    deviceName: String,
    protocolVersion: Int,
    descriptorsJson: String,
    requestMouseControl: Boolean,
    requestScreen: Boolean = false,
    clientFormFactor: String? = null,
    clientPlatform: String? = null,
): String =
    bodyJson.encodeToString(
        SessionPutRequestDto.serializer(),
        SessionPutRequestDto(
            deviceId = deviceId,
            deviceName = deviceName,
            protocolVersion = protocolVersion,
            controllers = bodyJson.parseToJsonElement(descriptorsJson),
            hostFeatures = HostFeaturesRequestDto(mouseControl = requestMouseControl, screen = if (requestScreen) true else null),
            clientFormFactor = clientFormFactor?.takeIf(String::isNotBlank),
            clientPlatform = clientPlatform?.takeIf(String::isNotBlank),
        ),
    )

// POST /api/pair. `pin` drives Path A (the dish entered the satellite's PIN); `clientPin` drives
// Path B (the dish shows its own PIN for the operator to accept). Both ride in the body; the
// satellite uses a valid `pin` first and only falls back to `clientPin`.
internal fun pairBody(
    deviceId: String,
    deviceName: String,
    protocolVersion: Int,
    pin: String,
    clientPin: String,
): String =
    bodyJson.encodeToString(
        PairRequestDto.serializer(),
        PairRequestDto(
            deviceId = deviceId,
            deviceName = deviceName,
            protocolVersion = protocolVersion,
            pin = pin,
            clientPin = clientPin,
        ),
    )

// DELETE /api/connections/{id} names the device the session belongs to.
internal fun disconnectBody(deviceId: String): String =
    bodyJson.encodeToString(DisconnectRequestDto.serializer(), DisconnectRequestDto(deviceId))

// A transport failure surfaces in the same {error} shape a satellite sends, so callers' decode
// path stays uniform.
internal fun requestFailedBody(cause: String?): String =
    bodyJson.encodeToString(ErrorBodyDto.serializer(), ErrorBodyDto("request failed: $cause"))

// GET /api/catalog revalidates through If-None-Match only once there is an ETag to offer.
internal fun catalogHeaders(
    acceptLanguage: String,
    etag: String?,
): Map<String, String> =
    buildMap {
        put(HEADER_ACCEPT_LANGUAGE, acceptLanguage)
        if (!etag.isNullOrBlank()) put(HEADER_IF_NONE_MATCH, etag)
    }

// GET /api/pair/status?deviceId=...: the device id is free text and rides URL-encoded.
internal fun pairStatusPath(deviceId: String): String = "$PAIR_STATUS_PATH?deviceId=" + URLEncoder.encode(deviceId, Charsets.UTF_8.name())
