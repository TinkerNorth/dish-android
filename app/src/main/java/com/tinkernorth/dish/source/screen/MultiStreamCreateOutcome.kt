// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.reconcileV8ScreenStateCore
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioRequestDto
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamCreateRequestDto
import com.tinkernorth.dish.core.model.StreamPatchRequestDto
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.soundRouteToV8AudioRoute
import com.tinkernorth.dish.core.model.toWireQuickSettings
import com.tinkernorth.dish.core.net.ScreenAnswer

data class MultiStreamCreateOutcome(
    val result: ScreenResult,
    val maxVirtualDisplays: Int = 0,
    val fallbackDisplayId: String? = null,
    val installedVersion: String? = null,
    val bundledVersion: String? = null,
)

internal fun buildStreamCreateRequest(
    app: String?,
    displayTarget: DisplayTargetRequestDto,
    requestedInputMode: InputControlMode?,
    takeOver: Boolean,
    audioRoute: StreamAudioRouteV8,
    viewer: ViewerDto,
    resolved: ResolvedStreamSettings?,
    audioSource: String? = null,
): StreamCreateRequestDto =
    StreamCreateRequestDto(
        app = app,
        displaySource = displayTarget,
        inputPolicy = requestedInputMode?.wire,
        takeOver = takeOver.takeIf { it },
        audio = StreamAudioRequestDto(route = audioRoute.wire, source = audioSource),
        viewer = viewer,
        sessionMode =
            resolved
                ?.effective
                ?.sessionMode
                ?.takeIf { it != StreamSessionModePreference.AUTO }
                ?.wire,
        quickSettings = resolved?.toWireQuickSettings(includeAutoResets = false),
    )

internal fun buildStreamPatchRequest(
    displayId: String? = null,
    audioRoute: StreamAudioRouteV8? = null,
    resolved: ResolvedStreamSettings? = null,
    audioSource: String? = null,
): StreamPatchRequestDto =
    StreamPatchRequestDto(
        displaySource = displayId?.takeIf(String::isNotBlank)?.let { DisplayTargetRequestDto(mode = "attach", displayId = it) },
        audio = audioRoute?.let { StreamAudioRequestDto(route = it.wire, source = audioSource) },
        sessionMode = resolved?.effective?.sessionMode?.wire,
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
        is ScreenAnswer.SessionStartedByOther -> ScreenResult.SESSION_STARTED_BY_OTHER
        is ScreenAnswer.VirtualDisplayDriverOutdated -> ScreenResult.VIRTUAL_DISPLAY_DRIVER_OUTDATED
        ScreenAnswer.TakeoverRequiresAdmin -> ScreenResult.TAKEOVER_REQUIRES_ADMIN
        ScreenAnswer.Forbidden -> ScreenResult.FORBIDDEN
        ScreenAnswer.EncoderCapacityExhausted -> ScreenResult.ENCODER_CAPACITY_EXHAUSTED
        is ScreenAnswer.Refused -> ScreenResult.REFUSED
    }

internal fun reconcileV8ScreenState(
    state: ScreenState,
    activeV8Stream: ScreenStream?,
): Pair<ScreenState, ScreenStream?> = reconcileV8ScreenStateCore(state, activeV8Stream)
