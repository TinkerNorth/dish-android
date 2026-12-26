// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.SoundEndedMessage
import com.tinkernorth.dish.composer.applyPlayAutoBind
import com.tinkernorth.dish.composer.soundEndedMessageFor
import com.tinkernorth.dish.composer.undoPlayAutoBind
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.system.TvFormFactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

const val LOCAL_ENDING_TTL_MS = 10 * 60 * 1_000L

@Immutable
sealed interface PendingPlayOrigin {
    data object Home : PendingPlayOrigin

    data class PcDetail(
        val connectionId: String,
    ) : PendingPlayOrigin
}

@Immutable
data class PendingTilePlay(
    val connectionId: String,
    val appId: String,
    val origin: PendingPlayOrigin,
    val pcName: String,
)

@Immutable
data class LocalPictureEnding(
    val ending: EndedViewing,
    val recordedAtMs: Long,
)

@Immutable
data class PlaySessionUiState(
    val shownInRun: Set<String> = emptySet(),
    val pendingPlays: Map<String, PendingTilePlay> = emptyMap(),
    val localEndings: Map<String, LocalPictureEnding> = emptyMap(),
    val showOnPickerConnectionId: String? = null,
    val removedCastTargets: Map<String, Set<String>> = emptyMap(),
)

@Immutable
sealed interface PlayUiEvent {
    @Immutable
    data class OpenPlaySurface(
        val connectionId: String,
    ) : PlayUiEvent

    @Immutable
    data class AutoBoundControllers(
        val token: PlayAutoBindUndoToken,
    ) : PlayUiEvent

    data object ShowSoundFailed : PlayUiEvent

    @Immutable
    data class ShowSoundEnded(
        val message: SoundEndedMessage,
    ) : PlayUiEvent
}

@Immutable
data class PlayAutoBindContext(
    val pcName: String,
    val candidates: List<AutoBindCandidate>,
    val usedSlots: Int,
    val maxSlots: Int,
)

/**
 * Coordinates phone/tablet play card & PC detail Screen-and-sound interactions (D-91):
 * - Remembers which PCs showed a play card during this run (so later refusals stay until restart).
 * - Holds pending tile presses on Not connected / Connecting… PCs and forgets them on failure,
 *   refusal, leaving Home/PC detail, or leaving Dish.
 * - Tracks client-side local endings (`UNKNOWN_APP`, `NO_DECODER`, `NOTHING_PLAYABLE`, `NO_VIEWER`)
 *   with the same 10-minute / next-play limits as server endings.
 * - Runs playing-binds + `Undo` (only when card/page stays in view, never after play surface opens).
 */
@Stable
@Singleton
class PlaySessionCoordinator internal constructor(
    internal val screenController: ScreenController,
    private val hub: ConnectionCoordinator,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long,
    private val isTelevision: Boolean = false,
) {
    @Inject
    constructor(
        screenController: ScreenController,
        hub: ConnectionCoordinator,
        scope: CoroutineScope,
        tvFormFactor: TvFormFactor,
    ) : this(screenController, hub, scope, System::currentTimeMillis, tvFormFactor.isTelevision)

    private val _state = MutableStateFlow(PlaySessionUiState())
    val state: StateFlow<PlaySessionUiState> = _state.asStateFlow()

    private val localEndingExpiryJobs = ConcurrentHashMap<String, Job>()

    private val _events =
        MutableSharedFlow<PlayUiEvent>(
            replay = 0,
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<PlayUiEvent> = _events.asSharedFlow()

    fun notePlayCardsVisible(ids: Set<String>) {
        if (ids.isEmpty()) return
        _state.update { current ->
            val merged = current.shownInRun + ids
            if (merged == current.shownInRun) current else current.copy(shownInRun = merged)
        }
    }

    // Pure read safe to call inside Compose remember blocks; expiry pruning runs via scheduled jobs.
    fun activeLocalEndingFor(connectionId: String): EndedViewing? {
        val entry = _state.value.localEndings[connectionId] ?: return null
        return if (clockMs() - entry.recordedAtMs > LOCAL_ENDING_TTL_MS) null else entry.ending
    }

    fun openShowOnPicker(connectionId: String) {
        _state.update {
            it.copy(
                showOnPickerConnectionId = connectionId,
                removedCastTargets = it.removedCastTargets - connectionId,
            )
        }
    }

    fun closeShowOnPicker() {
        _state.update { it.copy(showOnPickerConnectionId = null) }
    }

    fun onNavigationChanged(
        place: DishPlace,
        selectedConnectionId: String?,
        editingBinding: Boolean,
    ) {
        val pending = _state.value.pendingPlays
        if (pending.isEmpty()) return
        val kept =
            pending.filterValues { entry ->
                !editingBinding &&
                    when (val origin = entry.origin) {
                        PendingPlayOrigin.Home -> place == DishPlace.HOME
                        is PendingPlayOrigin.PcDetail ->
                            place == DishPlace.CONNECTIONS && selectedConnectionId == origin.connectionId
                    }
            }
        if (kept.size != pending.size) {
            _state.update { it.copy(pendingPlays = kept) }
        }
    }

    fun onAppLeftForeground() {
        if (_state.value.pendingPlays.isEmpty()) return
        _state.update { it.copy(pendingPlays = emptyMap()) }
    }

    fun onTileOrAppPlay(
        connectionId: String,
        appId: String,
        linkState: PlayCardLinkState,
        origin: PendingPlayOrigin,
        bindContext: PlayAutoBindContext,
    ) {
        clearLocalEnding(connectionId)
        val screen = screenController.screens.screenOf(connectionId)
        val needsWaitForPc =
            linkState == PlayCardLinkState.NOT_CONNECTED ||
                linkState == PlayCardLinkState.CONNECTING ||
                (linkState == PlayCardLinkState.ONLINE && screen?.state == null)
        if (needsWaitForPc) {
            _state.update {
                it.copy(
                    pendingPlays =
                        it.pendingPlays + (connectionId to PendingTilePlay(connectionId, appId, origin, bindContext.pcName)),
                )
            }
            if (linkState == PlayCardLinkState.NOT_CONNECTED) {
                hub.reconnectForThePerson(connectionId)
            }
            return
        }
        clearPendingPlay(connectionId)
        scope.launch { executePlay(connectionId, appId, bindContext) }
    }

    fun reconcilePendingPlays(
        linkStates: Map<String, PlayCardLinkState>,
        screens: Map<String, PcScreen>,
        hostFeatures: Map<String, HostFeatureSet>,
        bindContextFor: (String) -> PlayAutoBindContext?,
    ) {
        val pending = _state.value.pendingPlays
        if (pending.isEmpty()) return
        for ((connectionId, press) in pending) {
            reconcileOnePendingPlay(
                press = press,
                linkState = linkStates[connectionId] ?: PlayCardLinkState.OFFLINE,
                screen = screens[connectionId],
                features = hostFeatures[connectionId],
                bindContextFor = bindContextFor,
            )
        }
    }

    private fun reconcileOnePendingPlay(
        press: PendingTilePlay,
        linkState: PlayCardLinkState,
        screen: PcScreen?,
        features: HostFeatureSet?,
        bindContextFor: (String) -> PlayAutoBindContext?,
    ) {
        val refused =
            (screen?.grant?.asked == true && !screen.grant.granted) ||
                (features != null && features.protocolVersion > 0 && !features.screen)
        val failedConnection = linkState !in PENDING_WAIT_LINK_STATES
        when {
            failedConnection || refused -> clearPendingPlay(press.connectionId)
            linkState == PlayCardLinkState.ONLINE && screen?.grant?.granted == true && screen.state != null -> {
                clearPendingPlay(press.connectionId)
                val ctx = bindContextFor(press.connectionId) ?: PlayAutoBindContext(press.pcName, emptyList(), 0, 0)
                scope.launch { executePlay(press.connectionId, press.appId, ctx) }
            }
        }
    }

    fun onShowHere(
        connectionId: String,
        bindContext: PlayAutoBindContext,
    ) {
        clearLocalEnding(connectionId)
        clearPendingPlay(connectionId)
        scope.launch {
            when (screenController.showHere(connectionId)) {
                ScreenResult.DONE -> {
                    if (!isTelevision) applyAutoBind(connectionId, bindContext)
                    _events.tryEmit(PlayUiEvent.OpenPlaySurface(connectionId))
                }
                ScreenResult.NO_DECODER,
                ScreenResult.NOTHING_PLAYABLE,
                ScreenResult.NO_VIEWER,
                -> recordLocalEnding(connectionId, EndReason.VIEWER_FAILED, app = null)
                else -> Unit
            }
        }
    }

    fun onShowOnCast(
        connectionId: String,
        targetId: String,
        bindContext: PlayAutoBindContext,
    ) {
        clearLocalEnding(connectionId)
        clearPendingPlay(connectionId)
        scope.launch {
            when (screenController.playOnCast(connectionId, targetId)) {
                ScreenResult.DONE -> {
                    val undoToken = if (isTelevision) null else applyAutoBind(connectionId, bindContext)
                    closeShowOnPicker()
                    if (undoToken != null) _events.tryEmit(PlayUiEvent.AutoBoundControllers(undoToken))
                }
                ScreenResult.UNKNOWN_TARGET -> {
                    _state.update { current ->
                        val removed = current.removedCastTargets[connectionId].orEmpty() + targetId
                        current.copy(removedCastTargets = current.removedCastTargets + (connectionId to removed))
                    }
                }
                else -> Unit
            }
        }
    }

    fun onStopPicture(connectionId: String) {
        scope.launch { screenController.stopThePicture(connectionId) }
    }

    fun onSoundHereToggle(
        connectionId: String,
        currentlyOn: Boolean,
    ) {
        val pictureHere =
            screenController.screens
                .screenOf(connectionId)
                ?.viewing
                ?.picture != null
        if (isTelevision && !pictureHere) return
        scope.launch {
            val result =
                if (currentlyOn) {
                    screenController.giveTheSoundBack(connectionId)
                } else {
                    screenController.takeTheSoundHere(connectionId)
                }
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                _events.tryEmit(PlayUiEvent.ShowSoundFailed)
            }
        }
    }

    fun onSoundWithScreen(connectionId: String) {
        scope.launch {
            val result = screenController.giveTheSoundBack(connectionId)
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                _events.tryEmit(PlayUiEvent.ShowSoundFailed)
            }
        }
    }

    fun onSoundOff(connectionId: String) {
        scope.launch { screenController.silenceTheSound(connectionId) }
    }

    fun onCloseApp(
        connectionId: String,
        appId: String,
    ) {
        scope.launch { screenController.closeApp(connectionId, appId) }
    }

    fun undoAutoBind(token: PlayAutoBindUndoToken) {
        undoPlayAutoBind(hub, token)
    }

    /**
     * Checks active PC screens for any unread sound-alone ending while Dish is in view, emits the
     * one-shot tier-4 message once, and marks it acknowledged on [ScreenController].
     */
    fun flushSoundEndedMessagesWhileInView(screens: Map<String, PcScreen>) {
        if (isTelevision) return
        for ((id, screen) in screens) {
            val message = soundEndedMessageFor(screen.ended) ?: continue
            screenController.acknowledgeTheEnd(id)
            _events.tryEmit(PlayUiEvent.ShowSoundEnded(message))
        }
    }

    private suspend fun executePlay(
        connectionId: String,
        appId: String,
        bindContext: PlayAutoBindContext,
    ) {
        val before = screenController.screens.screenOf(connectionId)
        val videoBefore = before?.state?.video
        val willLandHere =
            isTelevision ||
                videoBefore == null ||
                videoBefore == ScreenPlace.Nowhere ||
                (videoBefore == ScreenPlace.Here && before.viewing?.picture == null)
        val result =
            if (isTelevision) {
                screenController.playHere(connectionId, appId)
            } else {
                screenController.play(connectionId, appId)
            }
        when (result) {
            ScreenResult.DONE -> {
                val undoToken = if (isTelevision) null else applyAutoBind(connectionId, bindContext)
                val after = screenController.screens.screenOf(connectionId)
                val openedHere =
                    isTelevision ||
                        after?.viewing?.picture != null ||
                        (willLandHere && after?.state?.video == ScreenPlace.Here)
                if (openedHere) {
                    _events.tryEmit(PlayUiEvent.OpenPlaySurface(connectionId))
                } else if (undoToken != null) {
                    _events.tryEmit(PlayUiEvent.AutoBoundControllers(undoToken))
                }
            }
            ScreenResult.UNKNOWN_APP -> recordLocalEnding(connectionId, EndReason.LAUNCH_FAILED, app = appId)
            ScreenResult.NO_DECODER,
            ScreenResult.NOTHING_PLAYABLE,
            ScreenResult.NO_VIEWER,
            -> if (willLandHere) recordLocalEnding(connectionId, EndReason.VIEWER_FAILED, app = appId)
            else -> Unit
        }
    }

    private fun applyAutoBind(
        connectionId: String,
        bindContext: PlayAutoBindContext,
    ): PlayAutoBindUndoToken? =
        applyPlayAutoBind(
            hub = hub,
            connectionId = connectionId,
            pcName = bindContext.pcName,
            candidates = bindContext.candidates,
            usedSlots = bindContext.usedSlots,
            maxSlots = bindContext.maxSlots,
        )

    private fun recordLocalEnding(
        connectionId: String,
        reason: EndReason,
        app: String?,
    ) {
        val currentScreen = screenController.screens.screenOf(connectionId)
        val currentEpoch = currentScreen?.state?.epoch ?: 0L
        val ending = EndedViewing(reason = reason, what = EndedPart.PICTURE, app = app, epoch = currentEpoch + 1L)
        val entry = LocalPictureEnding(ending, clockMs())
        _state.update {
            it.copy(localEndings = it.localEndings + (connectionId to entry))
        }
        localEndingExpiryJobs.remove(connectionId)?.cancel()
        localEndingExpiryJobs[connectionId] =
            scope.launch {
                delay(LOCAL_ENDING_TTL_MS + 1L)
                _state.update { current ->
                    if (current.localEndings[connectionId] == entry) {
                        current.copy(localEndings = current.localEndings - connectionId)
                    } else {
                        current
                    }
                }
            }
    }

    private fun clearLocalEnding(connectionId: String) {
        localEndingExpiryJobs.remove(connectionId)?.cancel()
        if (connectionId !in _state.value.localEndings) return
        _state.update { it.copy(localEndings = it.localEndings - connectionId) }
    }

    private fun clearPendingPlay(connectionId: String) {
        if (connectionId !in _state.value.pendingPlays) return
        _state.update { it.copy(pendingPlays = it.pendingPlays - connectionId) }
    }

    private companion object {
        const val EVENT_BUFFER = 8
        val PENDING_WAIT_LINK_STATES =
            setOf(PlayCardLinkState.ONLINE, PlayCardLinkState.NOT_CONNECTED, PlayCardLinkState.CONNECTING)
    }
}
