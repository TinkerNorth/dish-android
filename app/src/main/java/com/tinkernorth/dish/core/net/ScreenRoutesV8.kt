// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.CastOverlayRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.DisplaysCatalogDto
import com.tinkernorth.dish.core.model.MultiStreamMetaDto
import com.tinkernorth.dish.core.model.RosterPanicMuteRequestDto
import com.tinkernorth.dish.core.model.StreamCreateOffer
import com.tinkernorth.dish.core.model.StreamCreateReplyDto
import com.tinkernorth.dish.core.model.StreamCreateRequestDto
import com.tinkernorth.dish.core.model.StreamInputPolicyRequestDto
import com.tinkernorth.dish.core.model.StreamMutationOkDto
import com.tinkernorth.dish.core.model.StreamPatchReplyDto
import com.tinkernorth.dish.core.model.StreamPatchRequestDto
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamsRoster
import com.tinkernorth.dish.core.model.displaysCatalogOf
import com.tinkernorth.dish.core.model.streamCreateOfferOf
import com.tinkernorth.dish.core.model.streamPatchResultOf
import com.tinkernorth.dish.core.model.streamsRosterOf
import kotlinx.serialization.json.Json

internal fun streamCreateBody(req: StreamCreateRequestDto): String =
    screenRouteWriter.encodeToString(StreamCreateRequestDto.serializer(), req)

internal fun streamPatchBody(req: StreamPatchRequestDto): String = screenRouteWriter.encodeToString(StreamPatchRequestDto.serializer(), req)

internal fun streamInputPolicyBody(req: StreamInputPolicyRequestDto): String =
    screenRouteWriter.encodeToString(StreamInputPolicyRequestDto.serializer(), req)

internal fun rosterPanicMuteBody(req: RosterPanicMuteRequestDto): String =
    screenRouteWriter.encodeToString(RosterPanicMuteRequestDto.serializer(), req)

internal fun castOverlayBody(req: CastOverlayRequestDto): String = screenRouteWriter.encodeToString(CastOverlayRequestDto.serializer(), req)

internal fun displaysCatalogAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<DisplaysCatalog> = screenAnswerOf(json, reply, DisplaysCatalogDto.serializer(), ::displaysCatalogOf)

internal fun streamsRosterAnswer(
    json: Json,
    reply: HttpReply,
    selfDeviceId: String? = null,
    selfStreamId: Long? = null,
): ScreenAnswer<StreamsRoster> =
    screenAnswerOf(json, reply, MultiStreamMetaDto.serializer()) {
        streamsRosterOf(it, selfDeviceId = selfDeviceId, selfStreamId = selfStreamId)
    }

internal fun streamCreateAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<StreamCreateOffer> =
    screenAnswerWithStatus(
        json = json,
        reply = reply,
        body = StreamCreateReplyDto.serializer(),
        acceptCreated = true,
        read = ::streamCreateOfferOf,
    )

internal fun streamPatchAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<StreamPatchResult> =
    screenAnswerWithStatus(
        json = json,
        reply = reply,
        body = StreamPatchReplyDto.serializer(),
        acceptCreated = false,
        read = ::streamPatchResultOf,
    )

internal fun mutationOkAnswer(
    json: Json,
    reply: HttpReply,
): ScreenAnswer<Unit> =
    screenAnswerWithStatus(
        json = json,
        reply = reply,
        body = StreamMutationOkDto.serializer(),
        acceptCreated = true,
    ) { if (it.ok) Unit else null }
