// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.composer.ScreenControlPort
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.screen.MultiStreamCreateOutcome
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.screen.ScreenResult
import kotlinx.coroutines.flow.StateFlow

data class MultiStreamCreateCall(
    val id: String,
    val app: String?,
    val displayTarget: DisplayTargetRequestDto,
    val requestedInputMode: InputControlMode?,
    val takeOver: Boolean,
    val audioRoute: StreamAudioRouteV8,
)

/** Deterministic named fake for [ScreenControlPort] with declarative stub values (zero lambdas, zero mockk). */
class FakeScreenControlPort(
    val store: PcScreenStore = PcScreenStore(),
) : ScreenControlPort {
    override val screenStates: StateFlow<Map<String, PcScreen>> get() = store.state

    var playResult: ScreenResult = ScreenResult.DONE
    var screenAfterPlayById: MutableMap<String, PcScreen> = mutableMapOf()
    var playHereResult: ScreenResult = ScreenResult.DONE
    var showHereResult: ScreenResult = ScreenResult.DONE
    var playOnCastResult: ScreenResult = ScreenResult.DONE
    var stopThePictureResult: ScreenResult = ScreenResult.DONE
    var takeTheSoundHereResult: ScreenResult = ScreenResult.DONE
    var giveTheSoundBackResult: ScreenResult = ScreenResult.DONE
    var silenceTheSoundResult: ScreenResult = ScreenResult.DONE
    var closeAppResult: ScreenResult = ScreenResult.DONE
    var createMultiStreamOutcome: MultiStreamCreateOutcome = MultiStreamCreateOutcome(ScreenResult.DONE)
    var fetchDisplaysAnswer: ScreenAnswer<DisplaysCatalog> = ScreenAnswer.Unreachable
    var refreshRosterResult: ScreenResult = ScreenResult.DONE
    var setInputPolicyResult: ScreenResult = ScreenResult.DONE
    var removeViewerResult: ScreenResult = ScreenResult.DONE
    var setPanicMuteResult: ScreenResult = ScreenResult.DONE
    var setCastOverlayResult: Boolean = true
    var putHostToSleepResult: Boolean = true

    val playCalls = mutableListOf<Pair<String, String>>()
    val playHereCalls = mutableListOf<Pair<String, String>>()
    val showHereCalls = mutableListOf<String>()
    val playOnCastCalls = mutableListOf<Pair<String, String>>()
    val stopThePictureCalls = mutableListOf<String>()
    val stopThePictureAsyncCalls = mutableListOf<String>()
    val takeTheSoundHereCalls = mutableListOf<String>()
    val giveTheSoundBackCalls = mutableListOf<String>()
    val silenceTheSoundCalls = mutableListOf<String>()
    val closeAppCalls = mutableListOf<Triple<String, String, Boolean>>()
    val createMultiStreamCalls = mutableListOf<MultiStreamCreateCall>()
    val fetchDisplaysCalls = mutableListOf<String>()
    val refreshRosterCalls = mutableListOf<String>()
    val acknowledgeTheEndCalls = mutableListOf<String>()
    val sleepCalls = mutableListOf<String>()

    fun putScreen(
        id: String,
        screen: PcScreen,
    ) {
        store.update(id, screen.grant) { screen }
    }

    override fun screenOf(id: String): PcScreen? = store.screenOf(id)

    override suspend fun play(
        id: String,
        app: String,
    ): ScreenResult {
        playCalls.add(id to app)
        screenAfterPlayById[id]?.let { putScreen(id, it) }
        return playResult
    }

    override suspend fun playHere(
        id: String,
        app: String,
    ): ScreenResult {
        playHereCalls.add(id to app)
        return playHereResult
    }

    override suspend fun showHere(id: String): ScreenResult {
        showHereCalls.add(id)
        return showHereResult
    }

    override suspend fun playOnCast(
        id: String,
        target: String,
    ): ScreenResult {
        playOnCastCalls.add(id to target)
        return playOnCastResult
    }

    override suspend fun stopThePicture(id: String): ScreenResult {
        stopThePictureCalls.add(id)
        return stopThePictureResult
    }

    override fun stopThePictureAsync(id: String) {
        stopThePictureAsyncCalls.add(id)
    }

    override suspend fun takeTheSoundHere(id: String): ScreenResult {
        takeTheSoundHereCalls.add(id)
        return takeTheSoundHereResult
    }

    override suspend fun giveTheSoundBack(id: String): ScreenResult {
        giveTheSoundBackCalls.add(id)
        return giveTheSoundBackResult
    }

    override suspend fun silenceTheSound(id: String): ScreenResult {
        silenceTheSoundCalls.add(id)
        return silenceTheSoundResult
    }

    override suspend fun closeApp(
        id: String,
        app: String,
        force: Boolean,
    ): ScreenResult {
        closeAppCalls.add(Triple(id, app, force))
        return closeAppResult
    }

    override suspend fun createMultiStream(
        id: String,
        app: String?,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode?,
        takeOver: Boolean,
        audioRoute: StreamAudioRouteV8,
    ): MultiStreamCreateOutcome {
        val call = MultiStreamCreateCall(id, app, displayTarget, requestedInputMode, takeOver, audioRoute)
        createMultiStreamCalls.add(call)
        return createMultiStreamOutcome
    }

    override suspend fun fetchDisplays(id: String): ScreenAnswer<DisplaysCatalog> {
        fetchDisplaysCalls.add(id)
        return fetchDisplaysAnswer
    }

    override suspend fun refreshRoster(id: String): ScreenResult {
        refreshRosterCalls.add(id)
        return refreshRosterResult
    }

    override suspend fun setStreamInputPolicy(
        id: String,
        streamId: Long,
        mode: InputControlMode,
    ): ScreenResult = setInputPolicyResult

    override suspend fun removeViewerStream(
        id: String,
        streamId: Long,
    ): ScreenResult = removeViewerResult

    override suspend fun setRosterPanicMute(
        id: String,
        muted: Boolean,
    ): ScreenResult = setPanicMuteResult

    override suspend fun setCastOverlay(
        id: String,
        mode: CastOverlayMode,
    ): Boolean = setCastOverlayResult

    override suspend fun putHostToSleep(id: String): Boolean {
        sleepCalls.add(id)
        return putHostToSleepResult
    }

    override fun acknowledgeTheEnd(id: String) {
        acknowledgeTheEndCalls.add(id)
    }
}
