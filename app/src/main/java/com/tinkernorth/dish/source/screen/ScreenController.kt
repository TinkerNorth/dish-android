// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenControlPort
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.ViewerDto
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
    device: ViewerDeviceSource,
    satellites: SatelliteConnectionManager,
    private val scope: CoroutineScope,
    private val onOpened: (String) -> Unit,
) {
    val screens: PcScreenStore get() = stores.screens
    val notices: ScreenNoticeStore get() = stores.notices
    val rememberedApps: RememberedScreenAppsRepository? get() = stores.rememberedApps
    val streamSettings: StreamSettingsRepository? get() = stores.streamSettings

    private val offerBuilder =
        ScreenOfferBuilder(
            device = device,
            hasHardwareAes = { viewers.hasHardwareAes },
            peerFor = satellites::peerFor,
        )

    fun describe(held: HeldViewer): ViewerDto? = offerBuilder.describe(held)

    fun offerFor(
        id: String,
        stream: ScreenStream,
    ): ViewerOffer? = offerBuilder.offerFor(id, stream)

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
        facts: SatelliteScreenFacts,
        viewers: ScreenViewers,
        device: ViewerDeviceSource,
        satellites: SatelliteConnectionManager,
        native: ControllerRepository,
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

        internal val registry =
            ScreenSessionRegistry(api, facts, viewers, device, satellites, native, work, screens, memory)
        internal val controllerScope: CoroutineScope get() = work.scope
        internal val memoryAppsRepository: RememberedScreenAppsRepository? get() = memory.apps

        override val screenStates: StateFlow<Map<String, PcScreen>> get() = screens.state

        override fun screenOf(id: String): PcScreen? = screens.screenOf(id)

        val rememberedGrants: StateFlow<Map<String, RememberedScreenGrant>> = memory.grants.entries
        val rememberedApps: StateFlow<Map<String, RememberedScreenApps>> =
            memory.apps?.entries ?: MutableStateFlow(emptyMap())

        fun start() = registry.start()

        override suspend fun play(
            id: String,
            app: String,
        ): ScreenResult = registry.perform(id, ScreenAsk.Play(app))

        override suspend fun playHere(
            id: String,
            app: String,
        ): ScreenResult = registry.perform(id, ScreenAsk.PlayHere(app))

        override suspend fun showHere(id: String): ScreenResult = registry.perform(id, ScreenAsk.ShowHere)

        override suspend fun playOnCast(
            id: String,
            target: String,
        ): ScreenResult = registry.perform(id, ScreenAsk.PlayOnCast(target))

        override suspend fun stopThePicture(id: String): ScreenResult = registry.perform(id, ScreenAsk.StopThePicture)

        override fun stopThePictureAsync(id: String) {
            work.scope.launch { registry.onSession(id) { it.leaveStream(stopApp = false) } }
        }

        override suspend fun createMultiStream(
            id: String,
            app: String?,
            displayTarget: DisplayTargetRequestDto,
            requestedInputMode: InputControlMode?,
            takeOver: Boolean,
            audioRoute: StreamAudioRouteV8,
        ): MultiStreamCreateOutcome {
            registry.yieldOtherPcsOnThisDevice(id)
            val session = registry.sessionOf(id) ?: return MultiStreamCreateOutcome(ScreenResult.NOT_GRANTED)
            return work.scope
                .async {
                    session.createMultiStream(app, displayTarget, requestedInputMode, takeOver, audioRoute)
                }.await()
        }

        override suspend fun setStreamInputPolicy(
            id: String,
            streamId: Long,
            mode: InputControlMode,
        ): ScreenResult = registry.onSession(id) { it.setStreamInputPolicy(streamId, mode) }

        override suspend fun removeViewerStream(
            id: String,
            streamId: Long,
        ): ScreenResult = registry.onSession(id) { it.removeViewerStream(streamId) }

        override suspend fun setRosterPanicMute(
            id: String,
            muted: Boolean,
        ): ScreenResult = registry.onSession(id) { it.setRosterPanicMute(muted) }

        override suspend fun fetchDisplays(id: String): ScreenAnswer<DisplaysCatalog> = api.displays(id)

        override suspend fun refreshRoster(id: String): ScreenResult = registry.onSession(id, PcScreenSession::refreshRoster)

        override suspend fun setCastOverlay(
            id: String,
            mode: CastOverlayMode,
        ): Boolean = api.setCastOverlay(id, mode)

        override suspend fun putHostToSleep(id: String): Boolean = api.putHostToSleep(id)

        override suspend fun takeTheSoundHere(id: String): ScreenResult = registry.perform(id, ScreenAsk.TakeTheSoundHere)

        override suspend fun giveTheSoundBack(id: String): ScreenResult = registry.perform(id, ScreenAsk.GiveTheSoundBack)

        override suspend fun silenceTheSound(id: String): ScreenResult = registry.perform(id, ScreenAsk.SilenceTheSound)

        override suspend fun closeApp(
            id: String,
            app: String,
            force: Boolean,
        ): ScreenResult = registry.onSession(id) { it.closeApp(app, force) }

        fun setSurface(
            id: String,
            surface: Surface?,
        ) {
            registry.stageFor(id).show(surface)
        }

        fun setLocalSoundMuted(
            id: String,
            muted: Boolean,
        ) {
            registry.sessionOf(id)?.setLocalSoundMuted(muted)
        }

        fun stopAllImmediately() = registry.stopAllImmediately()

        override fun acknowledgeTheEnd(id: String) {
            registry.sessionOf(id)?.acknowledgeTheEnd()
        }

        internal suspend fun queryCastTargets(id: String): ScreenAnswer<CastTargets> = api.castTargets(id)

        companion object {
            const val CAST_LOOK_EVERY_MS = 2_000L
        }
    }
