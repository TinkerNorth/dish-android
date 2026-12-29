// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.screen.MultiStreamCreateOutcome
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenResult
import kotlinx.coroutines.flow.StateFlow

/** Narrow playback seam over host screen-control RPCs. */
interface ScreenPlaybackPort {
    suspend fun play(
        id: String,
        app: String,
    ): ScreenResult

    suspend fun playHere(
        id: String,
        app: String,
    ): ScreenResult

    suspend fun showHere(id: String): ScreenResult

    suspend fun playOnCast(
        id: String,
        target: String,
    ): ScreenResult

    suspend fun stopThePicture(id: String): ScreenResult

    fun stopThePictureAsync(id: String)

    suspend fun closeApp(
        id: String,
        app: String,
        force: Boolean = false,
    ): ScreenResult

    suspend fun setCastOverlay(
        id: String,
        mode: CastOverlayMode,
    ): Boolean

    suspend fun putHostToSleep(id: String): Boolean
}

/** Narrow sound & end-acknowledgement seam over host screen-control RPCs. */
interface ScreenSoundPort {
    suspend fun takeTheSoundHere(id: String): ScreenResult

    suspend fun giveTheSoundBack(id: String): ScreenResult

    suspend fun silenceTheSound(id: String): ScreenResult

    fun acknowledgeTheEnd(id: String)
}

/** Narrow Protocol v8 multi-stream & admin roster seam over host screen-control RPCs. */
interface ScreenMultiStreamPort {
    suspend fun createMultiStream(
        id: String,
        app: String? = null,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode? = null,
        takeOver: Boolean = false,
        audioRoute: StreamAudioRouteV8 = StreamAudioRouteV8.WITH_STREAM,
    ): MultiStreamCreateOutcome

    suspend fun fetchDisplays(id: String): ScreenAnswer<DisplaysCatalog>

    suspend fun refreshRoster(id: String): ScreenResult

    suspend fun setStreamInputPolicy(
        id: String,
        streamId: Long,
        mode: InputControlMode,
    ): ScreenResult

    suspend fun removeViewerStream(
        id: String,
        streamId: Long,
    ): ScreenResult

    suspend fun setRosterPanicMute(
        id: String,
        muted: Boolean,
    ): ScreenResult
}

/** Combined narrow seam over host screen-control RPCs so Layer-3 coordinators stay decoupled and JVM-faked. */
interface ScreenControlPort :
    ScreenPlaybackPort,
    ScreenSoundPort,
    ScreenMultiStreamPort {
    val screenStates: StateFlow<Map<String, PcScreen>>

    fun screenOf(id: String): PcScreen?
}
