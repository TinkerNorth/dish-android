// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.CastTargetsDto
import com.tinkernorth.dish.core.model.ScreenErrorDto
import com.tinkernorth.dish.core.model.ScreenLibrary
import com.tinkernorth.dish.core.model.ScreenLibraryDto
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStateDto
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.castTargetsOf
import com.tinkernorth.dish.core.model.screenLibraryOf
import com.tinkernorth.dish.core.model.screenStateOf
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URLEncoder

private const val SCREEN_PATH = "/api/screen"
private const val READ_TIMEOUT_MS = 5_000

// A write converges before it answers: the PC opens its capture and its encoder, or ends them.
private const val WRITE_TIMEOUT_MS = 15_000

// An app's id is the PC's own and opaque: whatever it holds, it stays one segment of the path.
private fun asPathSegment(id: String): String = URLEncoder.encode(id, Charsets.UTF_8.name()).replace("+", "%20")

sealed class ScreenRoute(
    val method: String,
    val path: String,
    val timeoutMs: Int,
) {
    data object Read : ScreenRoute("GET", SCREEN_PATH, READ_TIMEOUT_MS)

    data object Write : ScreenRoute("POST", SCREEN_PATH, WRITE_TIMEOUT_MS)

    data class CloseApp(
        val app: String,
        val force: Boolean = false,
    ) : ScreenRoute(
            "DELETE",
            "$SCREEN_PATH/apps/${asPathSegment(app)}" + if (force) "?force=true" else "",
            WRITE_TIMEOUT_MS,
        )

    data object Targets : ScreenRoute("GET", "$SCREEN_PATH/targets", READ_TIMEOUT_MS)

    data object Library : ScreenRoute("GET", "$SCREEN_PATH/library", READ_TIMEOUT_MS)

    data class AppArt(
        val appId: String,
        val variant: String = ART_VARIANT_COVER,
    ) : ScreenRoute("GET", "$SCREEN_PATH/apps/${asPathSegment(appId)}/art?variant=${asPathSegment(variant)}", READ_TIMEOUT_MS)

    data object HostSleep : ScreenRoute("POST", "/api/host/sleep", READ_TIMEOUT_MS)

    data object StreamsList : ScreenRoute("GET", "$SCREEN_PATH/streams", READ_TIMEOUT_MS)

    data object StreamsCreate : ScreenRoute("POST", "$SCREEN_PATH/streams", WRITE_TIMEOUT_MS)

    data class StreamPatch(
        val streamId: Long,
    ) : ScreenRoute("PATCH", "$SCREEN_PATH/streams/$streamId", WRITE_TIMEOUT_MS)

    data class StreamDelete(
        val streamId: Long,
        val stopApp: Boolean = false,
    ) : ScreenRoute("DELETE", "$SCREEN_PATH/streams/$streamId?stopApp=$stopApp", READ_TIMEOUT_MS)

    data object Displays : ScreenRoute("GET", "$SCREEN_PATH/displays", READ_TIMEOUT_MS)

    data class StreamInputPolicy(
        val streamId: Long,
    ) : ScreenRoute("POST", "$SCREEN_PATH/streams/$streamId/input-policy", READ_TIMEOUT_MS)

    data object RosterPanicMute : ScreenRoute("POST", "$SCREEN_PATH/roster/panic-mute", READ_TIMEOUT_MS)

    data object CastOverlay : ScreenRoute("POST", "$SCREEN_PATH/overlay", READ_TIMEOUT_MS)

    companion object {
        const val ART_VARIANT_COVER = "cover"
        const val ART_VARIANT_HERO = "hero"
        const val ART_VARIANT_LOGO = "logo"
        const val ART_VARIANT_ICON = "icon"
    }
}

/** What a /api/screen route answered. */
sealed interface ScreenAnswer<out T> {
    data class Ok<T>(
        val value: T,
    ) : ScreenAnswer<T>

    /** No live session of this device holds the grant (now): the session's own grant says why. */
    data object NotGranted : ScreenAnswer<Nothing>

    data object UnknownApp : ScreenAnswer<Nothing>

    data object UnknownTarget : ScreenAnswer<Nothing>

    /** The PC can serve nothing this device's description can play. Another description may do. */
    data object NothingPlayable : ScreenAnswer<Nothing>

    data object Unreachable : ScreenAnswer<Nothing>

    /** 409 VIRTUAL_DISPLAY_LIMIT_REACHED on Protocol v8 multi-stream create. */
    data class VirtualDisplayLimitReached(
        val maxVirtualDisplays: Int,
        val fallbackDisplayId: String? = null,
    ) : ScreenAnswer<Nothing>

    /** 409 SESSION_STARTED_BY_OTHER when another device raced to start a stream. */
    data class SessionStartedByOther(
        val fallbackDisplayId: String? = null,
    ) : ScreenAnswer<Nothing>

    /** 503 VIRTUAL_DISPLAY_DRIVER_OUTDATED on Protocol v8 virtual display creation. */
    data class VirtualDisplayDriverOutdated(
        val installedVersion: String? = null,
        val bundledVersion: String? = null,
        val fallbackDisplayId: String? = null,
    ) : ScreenAnswer<Nothing>

    /** 403 TAKEOVER_REQUIRES_ADMIN (does NOT revoke screenGranted). */
    data object TakeoverRequiresAdmin : ScreenAnswer<Nothing>

    /** 403 FORBIDDEN on admin-only v8 mutations (does NOT revoke screenGranted). */
    data object Forbidden : ScreenAnswer<Nothing>

    /** 503 ENCODER_CAPACITY_EXHAUSTED or VIRTUAL_DISPLAY_DRIVER_UNAVAILABLE on v8 hosts. */
    data object EncoderCapacityExhausted : ScreenAnswer<Nothing>

    /** Anything else, by its status; a 200 whose body does not read is one too. */
    data class Refused(
        val status: Int,
    ) : ScreenAnswer<Nothing>
}

// Nulls are left out: each field on POST /api/screen is present only when the person changed it.
internal val screenRouteWriter =
    Json {
        encodeDefaults = true
        explicitNulls = false
    }

internal fun screenWriteBody(write: ScreenWriteDto): String = screenRouteWriter.encodeToString(ScreenWriteDto.serializer(), write)

internal fun screenStateAnswer(
    json: Json,
    reply: HttpReply,
    selfDeviceId: String? = null,
): ScreenAnswer<ScreenState> = screenAnswerOf(json, reply, ScreenStateDto.serializer()) { screenStateOf(it, selfDeviceId) }

internal fun castTargetsAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<CastTargets> = screenAnswerOf(json, reply, CastTargetsDto.serializer(), ::castTargetsOf)

internal fun screenLibraryAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<ScreenLibrary> = screenAnswerOf(json, reply, ScreenLibraryDto.serializer(), ::screenLibraryOf)

internal fun <D, T> screenAnswerOf(
    json: Json,
    reply: HttpReply,
    body: DeserializationStrategy<D>,
    read: (D) -> T,
): ScreenAnswer<T> = screenAnswerWithStatus(json, reply, body, acceptCreated = false) { read(it) }

internal fun <D, T> screenAnswerWithStatus(
    json: Json,
    reply: HttpReply,
    body: DeserializationStrategy<D>,
    acceptCreated: Boolean,
    read: (D) -> T?,
): ScreenAnswer<T> {
    val isOkStatus =
        reply.status == HttpURLConnection.HTTP_OK ||
            (acceptCreated && reply.status == HttpURLConnection.HTTP_CREATED)
    return when {
        isOkStatus ->
            runCatching { json.decodeFromString(body, reply.body) }
                .getOrNull()
                ?.let(read)
                ?.let { ScreenAnswer.Ok(it) }
                ?: ScreenAnswer.Refused(reply.status)
        reply.status == 0 -> ScreenAnswer.Unreachable
        else -> screenRefusalOf(reply.status, runCatching { json.decodeFromString(ScreenErrorDto.serializer(), reply.body) }.getOrNull())
    }
}
