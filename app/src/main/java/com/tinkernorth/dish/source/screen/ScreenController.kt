// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.os.Build
import android.view.Surface
import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenControlPort
import com.tinkernorth.dish.composer.willPlayLandOnThisDevice
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ScreenTelemetrySnapshot
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.model.toRememberedScreenApp
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.RememberedScreenAppsRepository
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.RememberedScreenMemory
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

@Singleton
class ScreenControllerWork internal constructor(
    val scope: CoroutineScope,
    val closeContext: CoroutineContext = EmptyCoroutineContext,
) {
    @Inject
    constructor(
        scope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(scope, ioDispatcher as CoroutineContext)
}

internal class ScreenSessionStores(
    val screens: PcScreenStore,
    val notices: ScreenNoticeStore,
    val rememberedApps: RememberedScreenAppsRepository?,
    val streamSettings: StreamSettingsRepository? = null,
)

/** What one PC's session needs of the rest of the app. */
internal class PcScreenLinks(
    val api: SatelliteScreenApi,
    private val stores: ScreenSessionStores,
    val viewers: ScreenViewers,
    val native: ControllerRepository,
    private val device: ViewerDeviceSource,
    private val satellites: SatelliteConnectionManager,
    private val scope: CoroutineScope,
    private val onOpened: (String) -> Unit,
) {
    val screens: PcScreenStore get() = stores.screens
    val notices: ScreenNoticeStore get() = stores.notices
    val rememberedApps: RememberedScreenAppsRepository? get() = stores.rememberedApps
    val streamSettings: StreamSettingsRepository? get() = stores.streamSettings

    // Without the codecs whose decoder has already shown nothing. Null for a viewer that is closed.
    fun describe(held: HeldViewer): ViewerDto? {
        val salt = held.viewer.saltForThePc() ?: return null
        val panel = device.panel()
        val decoders = device.decoders(panel).filterNot { it.codec in held.spent }
        val maxAudioCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) SOUND_CHANNELS_71 else SOUND_CHANNELS
        return viewerDescriptor(
            port = held.viewer.port,
            salt = salt,
            panel = panel,
            decoders = decoders,
            link = device.link(),
            hasHardwareAes = viewers.hasHardwareAes,
            audioMaxChannels = maxAudioCaps,
            audioPreferredChannels = device.audioMaxChannels(),
        )
    }

    // Null when the session is gone, or the stream is in a codec this device never offered.
    fun offerFor(
        id: String,
        stream: ScreenStream,
    ): ViewerOffer? {
        val peer = satellites.peerFor(id) ?: return null
        val codec = stream.video?.codec
        val panel = device.panel()
        val decoder = device.decoders(panel).firstOrNull { it.codec == codec }
        if (codec != null && decoder == null) return null
        val allowHdr10 = panel.hdr10 && decoder?.hdr10 == true
        val adaptiveMaxWidth =
            if (decoder != null) minOf(decoder.maxWidth, maxOf(ADAPTIVE_CEILING_WIDTH, panel.width)) else 0
        val adaptiveMaxHeight =
            if (decoder != null) minOf(decoder.maxHeight, maxOf(ADAPTIVE_CEILING_HEIGHT, panel.height)) else 0
        return ViewerOffer(
            hostIp = peer.server.ip,
            pairingKey = peer.pairingKey,
            stream = stream,
            decoderName = decoder?.name.orEmpty(),
            soundBurstFrames = device.soundBurstFrames(),
            allowHdr10 = allowHdr10,
            maxDecoderWidth = adaptiveMaxWidth,
            maxDecoderHeight = adaptiveMaxHeight,
        )
    }

    fun onStreamOpened(id: String) = onOpened(id)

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
        private val work: ScreenControllerWork,
        val screens: PcScreenStore,
        private val memory: RememberedScreenMemory,
    ) : ScreenControlPort {
        internal constructor(
            api: SatelliteScreenApi,
            facts: SatelliteScreenFacts,
            viewers: ScreenViewers,
            device: ViewerDeviceSource,
            satellites: SatelliteConnectionManager,
            native: ControllerRepository,
            scope: CoroutineScope,
            screens: PcScreenStore,
            memory: RememberedScreenMemory,
        ) : this(api, facts, viewers, device, satellites, native, ScreenControllerWork(scope), screens, memory)

        internal constructor(
            api: SatelliteScreenApi,
            facts: SatelliteScreenFacts,
            viewers: ScreenViewers,
            device: ViewerDeviceSource,
            satellites: SatelliteConnectionManager,
            native: ControllerRepository,
            scope: CoroutineScope,
            screens: PcScreenStore,
            remembered: RememberedScreenGrantRepository,
        ) : this(
            api,
            facts,
            viewers,
            device,
            satellites,
            native,
            ScreenControllerWork(scope),
            screens,
            RememberedScreenMemory(remembered),
        )

        internal constructor(
            api: SatelliteScreenApi,
            facts: SatelliteScreenFacts,
            viewers: ScreenViewers,
            device: ViewerDeviceSource,
            satellites: SatelliteConnectionManager,
            native: ControllerRepository,
            work: ScreenControllerWork,
            screens: PcScreenStore,
            remembered: RememberedScreenGrantRepository,
        ) : this(api, facts, viewers, device, satellites, native, work, screens, RememberedScreenMemory(remembered))

        private val scope: CoroutineScope get() = work.scope

        override val screenStates: StateFlow<Map<String, PcScreen>> get() = screens.state

        override fun screenOf(id: String): PcScreen? = screens.screenOf(id)

        // What each PC last answered when it was asked for its screen, from before any of them answers
        // in this run. The live answer is [PcScreen.grant].
        val rememberedGrants: StateFlow<Map<String, RememberedScreenGrant>> = memory.grants.entries

        // What apps each PC last offered, so tiles stay live while the PC reconnects.
        val rememberedApps: StateFlow<Map<String, RememberedScreenApps>> =
            memory.apps?.entries ?: MutableStateFlow(emptyMap())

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

        private fun links() =
            PcScreenLinks(
                api = api,
                stores = ScreenSessionStores(screens, facts.notices, memory.apps, facts.streamSettings),
                viewers = viewers,
                native = native,
                device = device,
                satellites = satellites,
                scope = scope,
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

        // What a tile does: the app becomes the current one and the picture stays where it is. Only a
        // picture that is nowhere comes to this device.
        override suspend fun play(
            id: String,
            app: String,
        ): ScreenResult = perform(id, ScreenAsk.Play(app))

        override suspend fun playHere(
            id: String,
            app: String,
        ): ScreenResult = perform(id, ScreenAsk.PlayHere(app))

        override suspend fun showHere(id: String): ScreenResult = perform(id, ScreenAsk.ShowHere)

        override suspend fun playOnCast(
            id: String,
            target: String,
        ): ScreenResult = perform(id, ScreenAsk.PlayOnCast(target))

        override suspend fun stopThePicture(id: String): ScreenResult = perform(id, ScreenAsk.StopThePicture)

        // Stops the picture on the process scope so leaving a play surface never races its
        // Activity lifecycle destruction. Uses non-destructive v8 DELETE /streams/:id?stopApp=false
        // when the host supports multi-stream so sibling viewers and the running game stay alive.
        override fun stopThePictureAsync(id: String) {
            scope.launch { onSession(id) { it.leaveStream(stopApp = false) } }
        }

        override suspend fun createMultiStream(
            id: String,
            app: String?,
            displayTarget: DisplayTargetRequestDto,
            requestedInputMode: InputControlMode?,
            takeOver: Boolean,
            audioRoute: StreamAudioRouteV8,
        ): MultiStreamCreateOutcome {
            yieldOtherPcsOnThisDevice(id)
            val session = sessions[id] ?: return MultiStreamCreateOutcome(ScreenResult.NOT_GRANTED)
            return scope.async { session.createMultiStream(app, displayTarget, requestedInputMode, takeOver, audioRoute) }.await()
        }

        suspend fun switchStreamDisplay(
            id: String,
            displayId: String,
        ): ScreenResult = onSession(id) { it.switchStreamDisplay(displayId) }

        suspend fun setStreamAudioRoute(
            id: String,
            route: StreamAudioRouteV8,
        ): ScreenResult = onSession(id) { it.setStreamAudioRoute(route) }

        override suspend fun setStreamInputPolicy(
            id: String,
            streamId: Long,
            mode: InputControlMode,
        ): ScreenResult = onSession(id) { it.setStreamInputPolicy(streamId, mode) }

        override suspend fun removeViewerStream(
            id: String,
            streamId: Long,
        ): ScreenResult = onSession(id) { it.removeViewerStream(streamId) }

        override suspend fun setRosterPanicMute(
            id: String,
            muted: Boolean,
        ): ScreenResult = onSession(id) { it.setRosterPanicMute(muted) }

        override suspend fun fetchDisplays(id: String): ScreenAnswer<DisplaysCatalog> = api.displays(id)

        suspend fun refreshDisplays(id: String): ScreenAnswer<DisplaysCatalog> = api.displays(id)

        override suspend fun refreshRoster(id: String): ScreenResult = onSession(id, PcScreenSession::refreshRoster)

        fun refreshAllConnected() {
            for (id in sessions.keys) {
                scope.launch { refresh(id) }
            }
        }

        fun refreshAsync(id: String) {
            if (sessions.containsKey(id)) {
                scope.launch { refresh(id) }
            }
        }

        override suspend fun setCastOverlay(
            id: String,
            mode: CastOverlayMode,
        ): Boolean = api.setCastOverlay(id, mode)

        override suspend fun putHostToSleep(id: String): Boolean = api.putHostToSleep(id)

        override suspend fun takeTheSoundHere(id: String): ScreenResult = perform(id, ScreenAsk.TakeTheSoundHere)

        override suspend fun giveTheSoundBack(id: String): ScreenResult = perform(id, ScreenAsk.GiveTheSoundBack)

        // The sound stopped here by something that was no choice in Dish.
        override suspend fun silenceTheSound(id: String): ScreenResult = perform(id, ScreenAsk.SilenceTheSound)

        // Asks the app to close (gracefully, or force-terminated after the 8 s grace timeout):
        // the picture stays until the PC says otherwise.
        override suspend fun closeApp(
            id: String,
            app: String,
            force: Boolean,
        ): ScreenResult = onSession(id) { it.closeApp(app, force) }

        suspend fun refresh(id: String): ScreenResult = onSession(id, PcScreenSession::read)

        fun setLocalPicturePacing(
            id: String,
            pacing: StreamFramePacing,
        ) {
            sessions[id]?.setLocalPicturePacing(pacing)
        }

        suspend fun applyLiveQuickSettings(
            id: String,
            resolved: ResolvedStreamSettings,
            liveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
        ): ScreenResult = onSession(id) { it.applyLiveQuickSettings(resolved, liveOverride) }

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

        // Zero-allocation read of the latest Protocol 7 hardware cursor state (0x07) into `into`.
        fun readCursorInto(
            id: String,
            into: HardwareCursorState,
            rgbaScratch: ByteArray? = null,
        ): Boolean = sessions[id]?.readCursorInto(into, rgbaScratch) == true

        // Latest Protocol 7 hardware cursor state (0x07), or null when no viewer is active.
        fun readCursor(
            id: String,
            rgbaScratch: ByteArray? = null,
        ): HardwareCursorState? = sessions[id]?.readCursor(rgbaScratch)

        // Lock-free canonical 14-field per-stage telemetry snapshot (D-95) combining live wire
        // timings with cached stream and host pipeline metadata; null when no stream is active.
        fun telemetrySnapshot(
            id: String,
            pipeline: HostScreenPipeline? = null,
        ): ScreenTelemetrySnapshot? {
            val status = viewerStatus(id)
            val stream = screens.screenOf(id)?.state?.stream
            if (status == null && stream == null) return null
            return screenTelemetrySnapshotOf(status, stream, pipeline)
        }

        // Silences or restores sound locally during transient OS focus loss (e.g. a phone call)
        // without telling the PC to drop the sound route.
        fun setLocalSoundMuted(
            id: String,
            muted: Boolean,
        ) {
            sessions[id]?.setLocalSoundMuted(muted)
        }

        // User-initiated local mute from the Audio stream popup: silences playback on this device
        // without changing PC speakers or stopping the PC audio stream.
        fun setUserLocalSoundMuted(
            id: String,
            muted: Boolean,
        ) {
            sessions[id]?.setUserLocalSoundMuted(muted)
        }

        fun isUserLocalSoundMuted(id: String): Boolean = sessions[id]?.isUserLocalSoundMuted() == true

        // Immediately stops every active picture and sound on this device without waiting for
        // ACCESS_GRACE_MS (called by StreamingStop.stopEverything on Main Thread). Detaches and
        // mutes synchronously, then joins native threads off Main Thread via [ScreenControllerWork.closeContext].
        fun stopAllImmediately() {
            val snapshot = screens.state.value
            for ((id, screen) in snapshot) {
                val viewing = screen.viewing ?: continue
                val ask = if (viewing.picture != null) ScreenAsk.StopThePicture else ScreenAsk.SilenceTheSound
                val session = sessions[id]
                val gone = session?.detachViewerImmediately()
                scope.launch(work.closeContext) {
                    if (gone != null) session.finishDetachedClose(gone)
                    perform(id, ask)
                }
            }
        }

        // The person has read why the last viewing ended.
        override fun acknowledgeTheEnd(id: String) {
            sessions[id]?.acknowledgeTheEnd()
        }

        /** Persists a host's full library catalog (Satellite or Moonlight, up to 500 entries) for offline browsing (RC-4). */
        fun rememberLibraryApps(
            id: String,
            apps: List<com.tinkernorth.dish.core.model.ScreenApp>,
        ) {
            val repo = memory.apps ?: return
            if (apps.isEmpty()) return
            val capped = apps.filterNot { it.hidden }.take(MAX_REMEMBERED_LIBRARY_APPS).map { it.toRememberedScreenApp() }
            repo.put(RememberedScreenApps(id = id, apps = capped))
        }

        private fun onStreamOpenedOn(openedId: String) {
            scope.launch { yieldOtherPcsOnThisDevice(openedId) }
        }

        private suspend fun perform(
            id: String,
            ask: ScreenAsk,
        ): ScreenResult {
            if (asksToLandOnThisDevice(id, ask)) {
                yieldOtherPcsOnThisDevice(id)
            }
            return onSession(id) { it.perform(ask) }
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

        // Amendment L4 / D-91: one PC's picture and one PC's sound at a time on this device. Taking
        // another PC's picture or sound turns off the first PC's sound held alone (`audio: "none"`,
        // never `"picture"`, so no other device starts playing by itself).
        private suspend fun yieldOtherPcsOnThisDevice(activeId: String) {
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
            private const val MAX_REMEMBERED_LIBRARY_APPS = 500
        }
    }

private const val ADAPTIVE_CEILING_WIDTH = 3840
private const val ADAPTIVE_CEILING_HEIGHT = 2160
