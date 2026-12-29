// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioRequestDto
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamCreateRequestDto
import com.tinkernorth.dish.core.model.StreamPatchRequestDto
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.soundRouteToV8AudioRoute
import com.tinkernorth.dish.core.model.toWireQuickSettings
import com.tinkernorth.dish.core.net.ScreenAnswer

data class MultiStreamCreateOutcome(
    val result: ScreenResult,
    val maxVirtualDisplays: Int = 0,
    val fallbackDisplayId: String? = null,
)

internal fun buildStreamCreateRequest(
    app: String?,
    displayTarget: DisplayTargetRequestDto,
    requestedInputMode: InputControlMode?,
    takeOver: Boolean,
    audioRoute: StreamAudioRouteV8,
    viewer: ViewerDto,
    resolved: ResolvedStreamSettings?,
): StreamCreateRequestDto =
    StreamCreateRequestDto(
        app = app,
        displaySource = displayTarget,
        inputPolicy = requestedInputMode?.wire,
        takeOver = takeOver.takeIf { it },
        audio = StreamAudioRequestDto(audioRoute.wire),
        viewer = viewer,
        quickSettings = resolved?.toWireQuickSettings(includeAutoResets = false),
    )

internal fun buildStreamPatchRequest(
    displayId: String? = null,
    audioRoute: StreamAudioRouteV8? = null,
    resolved: ResolvedStreamSettings? = null,
): StreamPatchRequestDto =
    StreamPatchRequestDto(
        displaySource = displayId?.takeIf(String::isNotBlank)?.let { DisplayTargetRequestDto(mode = "attach", displayId = it) },
        audio = audioRoute?.let { StreamAudioRequestDto(it.wire) },
        quickSettings = resolved?.toWireQuickSettings(includeAutoResets = true),
    )

internal fun currentV8AudioRoute(state: ScreenState?): StreamAudioRouteV8 =
    soundRouteToV8AudioRoute(state?.audio?.route ?: SoundRoute.WITH_THE_PICTURE)

internal fun screenResultForFailure(answer: ScreenAnswer<*>): ScreenResult =
    when (answer) {
        is ScreenAnswer.Ok -> ScreenResult.DONE
        ScreenAnswer.NotGranted -> ScreenResult.NOT_GRANTED
        ScreenAnswer.UnknownApp -> ScreenResult.UNKNOWN_APP
        ScreenAnswer.UnknownTarget -> ScreenResult.UNKNOWN_TARGET
        ScreenAnswer.NothingPlayable -> ScreenResult.NOTHING_PLAYABLE
        ScreenAnswer.Unreachable -> ScreenResult.UNREACHABLE
        is ScreenAnswer.VirtualDisplayLimitReached -> ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED
        ScreenAnswer.EncoderCapacityExhausted -> ScreenResult.ENCODER_CAPACITY_EXHAUSTED
        is ScreenAnswer.Refused -> ScreenResult.REFUSED
    }

/**
 * Reconciles `GET /api/screen` state against a live Protocol v8 stream opened via
 * `POST /api/screen/streams` (whose `port`/`salt`/`viewerTag` offer lives only in the `201` reply
 * while `GET /api/screen` lists the stream under `multiStream.streams` with top-level `stream=null`).
 */
internal fun reconcileV8ScreenState(
    state: ScreenState,
    activeV8Stream: ScreenStream?,
): Pair<ScreenState, ScreenStream?> {
    if (activeV8Stream == null) return state to null
    if (state.stream != null) return state to null
    val stillLive = state.streams.any { it.id == activeV8Stream.id }
    if (!stillLive) return state to null
    val markedStreams = state.streams.map { if (it.id == activeV8Stream.id) it.copy(isSelf = true) else it }
    val markedRoster = state.roster.map { if (it.streamId == activeV8Stream.id) it.copy(isSelf = true) else it }
    val effectiveVideo = if (activeV8Stream.video != null) ScreenPlace.Here else state.video
    val merged =
        state.copy(
            video = effectiveVideo,
            stream = activeV8Stream,
            streams = markedStreams,
            roster = markedRoster,
        )
    return merged to activeV8Stream
}
