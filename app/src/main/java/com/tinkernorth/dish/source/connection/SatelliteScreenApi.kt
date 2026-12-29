// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.CastOverlayRequestDto
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.RosterPanicMuteRequestDto
import com.tinkernorth.dish.core.model.ScreenErrorDto
import com.tinkernorth.dish.core.model.ScreenLibrary
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.StreamCreateOffer
import com.tinkernorth.dish.core.model.StreamCreateRequestDto
import com.tinkernorth.dish.core.model.StreamInputPolicyRequestDto
import com.tinkernorth.dish.core.model.StreamPatchRequestDto
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamsRoster
import com.tinkernorth.dish.core.net.BinaryHttpReply
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.core.net.castOverlayBody
import com.tinkernorth.dish.core.net.castTargetsAnswer
import com.tinkernorth.dish.core.net.displaysCatalogAnswer
import com.tinkernorth.dish.core.net.mutationOkAnswer
import com.tinkernorth.dish.core.net.rosterPanicMuteBody
import com.tinkernorth.dish.core.net.screenLibraryAnswer
import com.tinkernorth.dish.core.net.screenStateAnswer
import com.tinkernorth.dish.core.net.screenWriteBody
import com.tinkernorth.dish.core.net.streamCreateAnswer
import com.tinkernorth.dish.core.net.streamCreateBody
import com.tinkernorth.dish.core.net.streamInputPolicyBody
import com.tinkernorth.dish.core.net.streamPatchAnswer
import com.tinkernorth.dish.core.net.streamPatchBody
import com.tinkernorth.dish.core.net.streamsRosterAnswer
import com.tinkernorth.dish.source.connection.DiscoveryGateway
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
        suspend fun read(id: String): ScreenAnswer<ScreenState> {
            val deviceId = satellites.peerFor(id)?.deviceId
            return screenStateAnswer(json, ask(id, ScreenRoute.Read), selfDeviceId = deviceId)
        }

        suspend fun write(
            id: String,
            write: ScreenWriteDto,
        ): ScreenAnswer<ScreenState> {
            val deviceId = satellites.peerFor(id)?.deviceId
            return screenStateAnswer(json, ask(id, ScreenRoute.Write, screenWriteBody(write)), selfDeviceId = deviceId)
        }

        suspend fun closeApp(
            id: String,
            app: String,
            force: Boolean = false,
        ): ScreenAnswer<ScreenState> {
            val deviceId = satellites.peerFor(id)?.deviceId
            return screenStateAnswer(json, ask(id, ScreenRoute.CloseApp(app, force)), selfDeviceId = deviceId)
        }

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

        suspend fun streamsRoster(
            id: String,
            selfStreamId: Long? = null,
        ): ScreenAnswer<StreamsRoster> {
            val deviceId = satellites.peerFor(id)?.deviceId
            return streamsRosterAnswer(json, ask(id, ScreenRoute.StreamsList), selfDeviceId = deviceId, selfStreamId = selfStreamId)
        }

        suspend fun createStream(
            id: String,
            request: StreamCreateRequestDto,
        ): ScreenAnswer<StreamCreateOffer> = streamCreateAnswer(json, ask(id, ScreenRoute.StreamsCreate, streamCreateBody(request)))

        suspend fun patchStream(
            id: String,
            streamId: Long,
            request: StreamPatchRequestDto,
        ): ScreenAnswer<StreamPatchResult> = streamPatchAnswer(json, ask(id, ScreenRoute.StreamPatch(streamId), streamPatchBody(request)))

        suspend fun deleteStream(
            id: String,
            streamId: Long,
            stopApp: Boolean = false,
        ): ScreenAnswer<Unit> = mutationOkAnswer(json, ask(id, ScreenRoute.StreamDelete(streamId, stopApp)))

        suspend fun displays(id: String): ScreenAnswer<DisplaysCatalog> = displaysCatalogAnswer(json, ask(id, ScreenRoute.Displays))

        suspend fun setStreamInputPolicy(
            id: String,
            streamId: Long,
            mode: InputControlMode,
        ): ScreenAnswer<Unit> =
            mutationOkAnswer(
                json,
                ask(id, ScreenRoute.StreamInputPolicy(streamId), streamInputPolicyBody(StreamInputPolicyRequestDto(mode.wire))),
            )

        suspend fun setRosterPanicMute(
            id: String,
            muted: Boolean,
        ): ScreenAnswer<Unit> =
            mutationOkAnswer(
                json,
                ask(id, ScreenRoute.RosterPanicMute, rosterPanicMuteBody(RosterPanicMuteRequestDto(muted))),
            )

        suspend fun setCastOverlay(
            id: String,
            mode: CastOverlayMode,
        ): Boolean = ask(id, ScreenRoute.CastOverlay, castOverlayBody(CastOverlayRequestDto(mode.wire))).status in 200..299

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
