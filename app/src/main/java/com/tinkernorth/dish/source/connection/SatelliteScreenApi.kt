// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.ScreenErrorDto
import com.tinkernorth.dish.core.model.ScreenLibrary
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.net.BinaryHttpReply
import com.tinkernorth.dish.core.net.DiscoveryGateway
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.core.net.castTargetsAnswer
import com.tinkernorth.dish.core.net.screenLibraryAnswer
import com.tinkernorth.dish.core.net.screenStateAnswer
import com.tinkernorth.dish.core.net.screenWriteBody
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** A live satellite: where it answers, what proves this device to it, and the key both ends hold. */
class SatellitePeer(
    val server: DiscoveredServer,
    val deviceId: String,
    val proof: String,
    val pairingKey: ByteArray,
)

/** The /api/screen routes of one satellite, over the live session's own proof. */
@Singleton
class SatelliteScreenApi
    @Inject
    constructor(
        private val satellites: SatelliteConnectionManager,
        private val gateway: DiscoveryGateway,
        private val json: Json,
    ) {
        suspend fun read(id: String): ScreenAnswer<ScreenState> = screenStateAnswer(json, ask(id, ScreenRoute.Read))

        suspend fun write(
            id: String,
            write: ScreenWriteDto,
        ): ScreenAnswer<ScreenState> = screenStateAnswer(json, ask(id, ScreenRoute.Write, screenWriteBody(write)))

        suspend fun closeApp(
            id: String,
            app: String,
            force: Boolean = false,
        ): ScreenAnswer<ScreenState> = screenStateAnswer(json, ask(id, ScreenRoute.CloseApp(app, force)))

        suspend fun castTargets(id: String): ScreenAnswer<CastTargets> = castTargetsAnswer(json, ask(id, ScreenRoute.Targets))

        suspend fun library(
            id: String,
            etag: String? = null,
        ): ScreenAnswer<ScreenLibrary> = screenLibraryAnswer(json, ask(id, ScreenRoute.Library, etag = etag))

        suspend fun appArtBytes(
            id: String,
            appId: String,
            variant: String = ScreenRoute.ART_VARIANT_COVER,
            etag: String? = null,
        ): BinaryHttpReply {
            val peer = satellites.peerFor(id) ?: return BinaryHttpReply(0, ByteArray(0), null)
            val language = Locale.getDefault().toLanguageTag()
            val reply =
                gateway.screenBytes(
                    ip = peer.server.ip,
                    port = peer.server.httpPort,
                    route = ScreenRoute.AppArt(appId, variant),
                    deviceId = peer.deviceId,
                    hmacProof = peer.proof,
                    acceptLanguage = language,
                    etag = etag,
                )
            if (reply.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
                val text = reply.bytes.toString(Charsets.UTF_8)
                val code = runCatching { json.decodeFromString(ScreenErrorDto.serializer(), text).code }.getOrNull()
                if (rejectsOurCredentials(code)) {
                    satellites.onScreenCredentialsRejected(id, peer.proof)
                }
            }
            return reply
        }

        suspend fun putHostToSleep(id: String): Boolean = ask(id, ScreenRoute.HostSleep, "{}").status in 200..299

        private suspend fun ask(
            id: String,
            route: ScreenRoute,
            body: String? = null,
            etag: String? = null,
        ): HttpReply {
            val peer = satellites.peerFor(id) ?: return HttpReply(0, "", null)
            val language = Locale.getDefault().toLanguageTag()
            val reply =
                replyOrNull {
                    gateway.screen(peer.server.ip, peer.server.httpPort, route, peer.deviceId, peer.proof, language, body, etag)
                }
            if (reply != null && reply.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
                val code = runCatching { json.decodeFromString(ScreenErrorDto.serializer(), reply.body).code }.getOrNull()
                if (rejectsOurCredentials(code)) {
                    satellites.onScreenCredentialsRejected(id, peer.proof)
                }
            }
            return reply ?: HttpReply(0, "", null)
        }
    }
