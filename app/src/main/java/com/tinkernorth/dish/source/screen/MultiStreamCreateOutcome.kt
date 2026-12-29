// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioRequestDto
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamCreateRequestDto
import com.tinkernorth.dish.core.model.StreamPatchRequestDto
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.soundRouteToV8AudioRoute
import com.tinkernorth.dish.core.model.toWireQuickSettings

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
): StreamCreateRequestDto {
    val sessionModeWire =
        resolved
            ?.effective
            ?.sessionMode
            ?.takeIf { it != StreamSessionModePreference.AUTO }
            ?.wire
    return StreamCreateRequestDto(
        app = app,
        displayTarget = displayTarget,
        requestedInputMode = requestedInputMode?.wire,
        takeOver = takeOver.takeIf { it },
        audio = StreamAudioRequestDto(audioRoute.wire),
        viewer = viewer,
        sessionMode = sessionModeWire,
        quickSettings = resolved?.toWireQuickSettings(includeAutoResets = false),
    )
}

internal fun buildStreamPatchRequest(
    displayId: String? = null,
    audioRoute: StreamAudioRouteV8? = null,
    viewer: ViewerDto? = null,
    resolved: ResolvedStreamSettings? = null,
): StreamPatchRequestDto =
    StreamPatchRequestDto(
        displayId = displayId,
        audio = audioRoute?.let { StreamAudioRequestDto(it.wire) },
        viewer = viewer,
        sessionMode = resolved?.effective?.sessionMode?.wire,
        quickSettings = resolved?.toWireQuickSettings(includeAutoResets = true),
    )

internal fun currentV8AudioRoute(state: ScreenState?): StreamAudioRouteV8 =
    soundRouteToV8AudioRoute(state?.audio?.route ?: SoundRoute.WITH_THE_PICTURE)
