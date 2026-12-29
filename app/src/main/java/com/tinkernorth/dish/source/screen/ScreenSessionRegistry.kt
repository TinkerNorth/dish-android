// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.willPlayLandOnThisDevice
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.repository.RememberedScreenMemory
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns per-PC [PcScreenSession] and [ViewerStage] maps, grant observation, single-device
 * arbitration ([yieldOtherPcsOnThisDevice]), and immediate teardown for [ScreenController].
 */
internal class ScreenSessionRegistry(
    private val api: SatelliteScreenApi,
    private val facts: SatelliteScreenFacts,
    private val viewers: ScreenViewers,
    private val device: ViewerDeviceSource,
    private val satellites: SatelliteConnectionManager,
    private val native: ControllerRepository,
    private val work: ScreenControllerWork,
    private val screens: PcScreenStore,
    private val memory: RememberedScreenMemory,
) {
    private val sessions = ConcurrentHashMap<String, PcScreenSession>()
    private val stages = ConcurrentHashMap<String, ViewerStage>()
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job =
            work.scope.launch {
                facts.grants.state
                    .map { it.keys }
                    .distinctUntilChanged()
                    .collect { ids -> ids.forEach(::sessionFor) }
            }
    }

    fun sessionOf(id: String): PcScreenSession? = sessions[id]

    fun sessionIds(): Set<String> = sessions.keys

    fun stageFor(id: String): ViewerStage = stages.computeIfAbsent(id) { ViewerStage() }

    suspend fun perform(
        id: String,
        ask: ScreenAsk,
    ): ScreenResult {
        if (asksToLandOnThisDevice(id, ask)) {
            yieldOtherPcsOnThisDevice(id)
        }
        return onSession(id) { it.perform(ask) }
    }

    suspend fun onSession(
        id: String,
        step: suspend (PcScreenSession) -> ScreenResult,
    ): ScreenResult {
        val session = sessions[id] ?: return ScreenResult.NOT_GRANTED
        return work.scope.async { step(session) }.await()
    }

    suspend fun yieldOtherPcsOnThisDevice(activeId: String) {
        val others =
            screens.state.value.entries
                .filter { it.key != activeId }
        for ((otherId, other) in others) {
            val pictureHere = other.viewing?.picture != null
            val soundAloneHere =
                !pictureHere &&
                    (
                        other.viewing?.sound == true ||
                            (other.state?.audio?.route == SoundRoute.ONE_DEVICE && other.state.audio.on == ScreenPlace.Here)
                    )
            if (pictureHere) {
                onSession(otherId) { it.perform(ScreenAsk.StopThePicture) }
            } else if (soundAloneHere) {
                onSession(otherId) { it.perform(ScreenAsk.SilenceTheSound) }
            }
        }
    }

    fun stopAllImmediately() {
        val snapshot = screens.state.value
        for ((id, screen) in snapshot) {
            val viewing = screen.viewing ?: continue
            val ask = if (viewing.picture != null) ScreenAsk.StopThePicture else ScreenAsk.SilenceTheSound
            val session = sessions[id]
            val gone = session?.detachViewerImmediately()
            work.scope.launch(work.closeContext) {
                if (gone != null) session.finishDetachedClose(gone)
                perform(id, ask)
            }
        }
    }

    private fun sessionFor(id: String): PcScreenSession =
        sessions.computeIfAbsent(id) {
            val session = PcScreenSession(id, links(), stageFor(id))
            work.scope.launch { followAccess(id, session) }
            session
        }

    private fun links(): PcScreenLinks =
        PcScreenLinks(
            api = api,
            stores = ScreenSessionStores(screens, facts.notices, memory.apps, facts.streamSettings),
            viewers = viewers,
            native = native,
            device = device,
            satellites = satellites,
            scope = work.scope,
            onOpened = ::onStreamOpenedOn,
        )

    private suspend fun followAccess(
        id: String,
        session: PcScreenSession,
    ) {
        facts.grants.state
            .map { it[id] }
            .distinctUntilChanged()
            .collectLatest(session::follow)
    }

    private fun onStreamOpenedOn(openedId: String) {
        work.scope.launch { yieldOtherPcsOnThisDevice(openedId) }
    }

    private fun asksToLandOnThisDevice(
        id: String,
        ask: ScreenAsk,
    ): Boolean =
        when (ask) {
            is ScreenAsk.PlayHere,
            ScreenAsk.ShowHere,
            ScreenAsk.TakeTheSoundHere,
            -> true
            is ScreenAsk.Play -> {
                val screen = screens.screenOf(id)
                willPlayLandOnThisDevice(
                    video = screen?.state?.video,
                    viewingPictureHere = screen?.viewing?.picture != null,
                )
            }
            else -> false
        }
}
