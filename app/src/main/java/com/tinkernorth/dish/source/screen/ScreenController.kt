// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What one PC's session needs of the rest of the app. */
internal class PcScreenLinks(
    val api: SatelliteScreenApi,
    val screens: PcScreenStore,
    val notices: ScreenNoticeStore,
    val viewers: ScreenViewers,
    val native: ControllerRepository,
    private val device: ViewerDeviceSource,
    private val satellites: SatelliteConnectionManager,
    private val scope: CoroutineScope,
) {
    // Without the codecs whose decoder has already shown nothing. Null for a viewer that is closed.
    fun describe(held: HeldViewer): ViewerDto? {
        val salt = held.viewer.saltForThePc() ?: return null
        val panel = device.panel()
        val decoders = device.decoders(panel).filterNot { it.codec in held.spent }
        return viewerDescriptor(held.viewer.port, salt, panel, decoders, device.link(), viewers.hasHardwareAes)
    }

    // Null when the session is gone, or the stream is in a codec this device never offered.
    fun offerFor(
        id: String,
        stream: ScreenStream,
    ): ViewerOffer? {
        val peer = satellites.peerFor(id) ?: return null
        val codec = stream.video?.codec
        val decoder = device.decoders(device.panel()).firstOrNull { it.codec == codec }
        if (codec != null && decoder == null) return null
        return ViewerOffer(peer.server.ip, peer.pairingKey, stream, decoder?.name.orEmpty(), device.soundBurstFrames())
    }

    fun watch(
        session: PcScreenSession,
        streamId: Long,
    ): Job = scope.launch { session.watchTheViewer(streamId) }
}

/**
 * The screens of every PC this device may see. The interface observes [PcScreenStore] and calls the
 * actions here; each waits its turn, writes once, and answers when the PC has.
 */
@Singleton
class ScreenController
    @Inject
    constructor(
        private val api: SatelliteScreenApi,
        private val facts: SatelliteScreenFacts,
        private val viewers: ScreenViewers,
        private val device: ViewerDeviceSource,
        private val satellites: SatelliteConnectionManager,
        private val native: ControllerRepository,
        private val scope: CoroutineScope,
        val screens: PcScreenStore,
        remembered: RememberedScreenGrantRepository,
    ) {
        // What each PC last answered when it was asked for its screen, from before any of them answers
        // in this run. The live answer is [PcScreen.grant].
        val rememberedGrants: StateFlow<Map<String, RememberedScreenGrant>> = remembered.entries

        private val sessions = ConcurrentHashMap<String, PcScreenSession>()

        // Beside the sessions, since a surface may come before its PC's session does.
        private val stages = ConcurrentHashMap<String, ViewerStage>()
        private var job: Job? = null

        // One session for each PC ever asked, kept for the process: it holds nothing while it has no access.
        fun start() {
            if (job != null) return
            job =
                scope.launch {
                    facts.grants.state
                        .map { it.keys }
                        .distinctUntilChanged()
                        .collect { ids -> ids.forEach(::sessionFor) }
                }
        }

        private fun sessionFor(id: String): PcScreenSession =
            sessions.computeIfAbsent(id) {
                val session = PcScreenSession(id, links(), stageFor(id))
                scope.launch { followAccess(id, session) }
                session
            }

        private fun stageFor(id: String): ViewerStage = stages.computeIfAbsent(id) { ViewerStage() }

        private fun links() = PcScreenLinks(api, screens, facts.notices, viewers, native, device, satellites, scope)

        private suspend fun followAccess(
            id: String,
            session: PcScreenSession,
        ) {
            facts.grants.state
                .map { it[id] }
                .distinctUntilChanged()
                .collectLatest(session::follow)
        }

        // What a tile does: the app becomes the current one and the picture stays where it is. Only a
        // picture that is nowhere comes to this device.
        suspend fun play(
            id: String,
            app: String,
        ): ScreenResult = perform(id, ScreenAsk.Play(app))

        suspend fun playHere(
            id: String,
            app: String,
        ): ScreenResult = perform(id, ScreenAsk.PlayHere(app))

        suspend fun showHere(id: String): ScreenResult = perform(id, ScreenAsk.ShowHere)

        suspend fun playOnCast(
            id: String,
            target: String,
        ): ScreenResult = perform(id, ScreenAsk.PlayOnCast(target))

        suspend fun stopThePicture(id: String): ScreenResult = perform(id, ScreenAsk.StopThePicture)

        suspend fun takeTheSoundHere(id: String): ScreenResult = perform(id, ScreenAsk.TakeTheSoundHere)

        suspend fun giveTheSoundBack(id: String): ScreenResult = perform(id, ScreenAsk.GiveTheSoundBack)

        // The sound stopped here by something that was no choice in Dish.
        suspend fun silenceTheSound(id: String): ScreenResult = perform(id, ScreenAsk.SilenceTheSound)

        // Asks the app to close and nothing more: the picture stays until the PC says otherwise, so a
        // person can answer what the app asks before it goes.
        suspend fun closeApp(
            id: String,
            app: String,
        ): ScreenResult = onSession(id) { it.closeApp(app) }

        suspend fun refresh(id: String): ScreenResult = onSession(id, PcScreenSession::read)

        // Looks for as long as it is collected: the PC searches only while it is asked.
        fun castTargets(id: String): Flow<ScreenAnswer<CastTargets>> =
            flow {
                while (true) {
                    emit(api.castTargets(id))
                    delay(CAST_LOOK_EVERY_MS)
                }
            }

        // Where the picture shows; null when the surface goes, which never ends the stream.
        fun setSurface(
            id: String,
            surface: Surface?,
        ) {
            stageFor(id).show(surface)
        }

        // Live numbers of the viewer on this device, null while it shows and plays nothing.
        fun viewerStatus(id: String): ViewerStatus? = sessions[id]?.status()

        // The person has read why the last viewing ended.
        fun acknowledgeTheEnd(id: String) {
            sessions[id]?.acknowledgeTheEnd()
        }

        private suspend fun perform(
            id: String,
            ask: ScreenAsk,
        ): ScreenResult = onSession(id) { it.perform(ask) }

        // On the app's scope: a screen that closes mid-write must not lose the answer the PC gave.
        private suspend fun onSession(
            id: String,
            step: suspend (PcScreenSession) -> ScreenResult,
        ): ScreenResult {
            val session = sessions[id] ?: return ScreenResult.NOT_GRANTED
            return scope.async { step(session) }.await()
        }

        companion object {
            const val CAST_LOOK_EVERY_MS = 2_000L
        }
    }
