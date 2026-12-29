// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.SoundEndedMessage
import com.tinkernorth.dish.composer.applyPlayAutoBind
import com.tinkernorth.dish.composer.soundEndedMessageFor
import com.tinkernorth.dish.composer.undoPlayAutoBind
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.WOL_POLL_BUDGET_MS
import com.tinkernorth.dish.core.net.sendWakeOnLan
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.system.TvFormFactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.withContext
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
    val castCompanionConnectionId: String? = null,
    val rosterConnectionId: String? = null,
    val tvOverlayModes: Map<String, CastOverlayMode> = emptyMap(),
    val pendingMultiStreamJoin: MultiStreamJoinPromptUi? = null,
    val pendingTakeoverPrompt: TvTakeoverPromptUi? = null,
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

    @Immutable
    data class ShowNotice(
        @param:StringRes val messageRes: Int,
        val arg: String? = null,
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
    private val pendingConfirmContexts = ConcurrentHashMap<String, PlayAutoBindContext>()
    private val wakeJobs = ConcurrentHashMap<String, Job>()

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
                    val undoToken = applyAutoBind(connectionId, bindContext)
                    if (undoToken != null) _events.tryEmit(PlayUiEvent.AutoBoundControllers(undoToken))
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

    fun openCastCompanion(connectionId: String) {
        _state.update { it.copy(castCompanionConnectionId = connectionId, showOnPickerConnectionId = null) }
    }

    fun closeCastCompanion() {
        _state.update { it.copy(castCompanionConnectionId = null) }
    }

    fun setCastTvOverlay(
        connectionId: String,
        mode: CastOverlayMode,
    ) {
        _state.update { it.copy(tvOverlayModes = it.tvOverlayModes + (connectionId to mode)) }
        scope.launch { screenController.setCastOverlay(connectionId, mode) }
    }

    fun openStreamRoster(connectionId: String) {
        _state.update { it.copy(rosterConnectionId = connectionId) }
    }

    fun closeStreamRoster() {
        _state.update { it.copy(rosterConnectionId = null) }
    }

    fun setStreamInputPolicy(
        connectionId: String,
        streamId: Long,
        mode: InputControlMode,
    ) {
        scope.launch { screenController.setStreamInputPolicy(connectionId, streamId, mode) }
    }

    fun removeViewerStream(
        connectionId: String,
        streamId: Long,
    ) {
        scope.launch { screenController.removeViewerStream(connectionId, streamId) }
    }

    fun setRosterPanicMute(
        connectionId: String,
        muted: Boolean,
    ) {
        scope.launch { screenController.setRosterPanicMute(connectionId, muted) }
    }

    /** Sends a Wake-on-LAN magic packet and polls reconnect cleanly within [WOL_POLL_BUDGET_MS] (D-101). */
    fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
    ) {
        wakeJobs.remove(connectionId)?.cancel()
        _events.tryEmit(PlayUiEvent.ShowNotice(R.string.dish_waking_pc))
        wakeJobs[connectionId] =
            scope.launch {
                val sent = withContext(Dispatchers.IO) { sendWakeOnLan(macAddress, hostIp) }
                if (!sent) return@launch
                var elapsedMs = 0L
                while (elapsedMs < WOL_POLL_BUDGET_MS) {
                    hub.reconnectForThePerson(connectionId)
                    delay(WOL_RECONNECT_POLL_MS)
                    elapsedMs += WOL_RECONNECT_POLL_MS
                    if (screenController.screens.screenOf(connectionId)?.state != null) break
                }
            }
    }

    /** Requests host sleep via `POST /api/host/sleep` (D-101). */
    fun sleepPc(connectionId: String) {
        scope.launch { screenController.putHostToSleep(connectionId) }
    }

    fun dismissTvTakeover() {
        val current = _state.value.pendingTakeoverPrompt ?: return
        pendingConfirmContexts.remove(current.connectionId)
        _state.update { it.copy(pendingTakeoverPrompt = null) }
    }

    fun confirmTvTakeover() {
        val prompt = _state.value.pendingTakeoverPrompt ?: return
        val ctx = pendingConfirmContexts.remove(prompt.connectionId) ?: PlayAutoBindContext(prompt.pcName, emptyList(), 0, 0)
        _state.update { it.copy(pendingTakeoverPrompt = null) }
        scope.launch { executePlay(prompt.connectionId, prompt.appId, ctx, confirmedTakeover = true) }
    }

    fun dismissMultiStreamJoin() {
        val current = _state.value.pendingMultiStreamJoin ?: return
        pendingConfirmContexts.remove(current.connectionId)
        _state.update { it.copy(pendingMultiStreamJoin = null) }
    }

    fun joinWatchTogether() {
        val prompt = _state.value.pendingMultiStreamJoin ?: return
        val ctx = pendingConfirmContexts[prompt.connectionId] ?: PlayAutoBindContext(prompt.pcName, emptyList(), 0, 0)
        val hasPad = ctx.candidates.any { it.isPhysical || it.boundConnectionId == prompt.connectionId }
        val inputMode = if (hasPad) InputControlMode.GAMEPAD_ONLY else InputControlMode.VIEW_ONLY
        val targetDisplay = prompt.fallbackDisplayId ?: prompt.activeDisplayId
        launchMultiStreamJoin(
            prompt = prompt,
            ctx = ctx,
            displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = targetDisplay.ifBlank { null }),
            requestedInputMode = inputMode,
            takeOver = false,
        )
    }

    fun joinCreateVirtualScreen(
        width: Int,
        height: Int,
        refreshHz: Int,
        hdr10: Boolean,
    ) {
        val prompt = _state.value.pendingMultiStreamJoin ?: return
        val ctx = pendingConfirmContexts[prompt.connectionId] ?: PlayAutoBindContext(prompt.pcName, emptyList(), 0, 0)
        launchMultiStreamJoin(
            prompt = prompt,
            ctx = ctx,
            displayTarget =
                DisplayTargetRequestDto(
                    mode = "create_virtual",
                    width = width.takeIf { it > 0 },
                    height = height.takeIf { it > 0 },
                    refreshHz = refreshHz.takeIf { it > 0 },
                    hdr10 = hdr10,
                ),
            requestedInputMode = InputControlMode.INTERACTIVE,
            takeOver = false,
        )
    }

    fun joinTakeOver() {
        val prompt = _state.value.pendingMultiStreamJoin ?: return
        val ctx = pendingConfirmContexts[prompt.connectionId] ?: PlayAutoBindContext(prompt.pcName, emptyList(), 0, 0)
        launchMultiStreamJoin(
            prompt = prompt,
            ctx = ctx,
            displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = prompt.activeDisplayId.ifBlank { null }),
            requestedInputMode = InputControlMode.INTERACTIVE,
            takeOver = true,
        )
    }

    private fun launchMultiStreamJoin(
        prompt: MultiStreamJoinPromptUi,
        ctx: PlayAutoBindContext,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode,
        takeOver: Boolean,
    ) {
        _state.update { it.copy(pendingMultiStreamJoin = prompt.copy(isBusy = true, virtualLimitError = null)) }
        scope.launch {
            val outcome =
                screenController.createMultiStream(
                    id = prompt.connectionId,
                    app = prompt.appId,
                    displayTarget = displayTarget,
                    requestedInputMode = requestedInputMode,
                    takeOver = takeOver,
                    audioRoute = StreamAudioRouteV8.WITH_STREAM,
                )
            when (outcome.result) {
                ScreenResult.DONE -> {
                    pendingConfirmContexts.remove(prompt.connectionId)
                    _state.update { it.copy(pendingMultiStreamJoin = null) }
                    applyAutoBind(prompt.connectionId, ctx)
                    _events.tryEmit(PlayUiEvent.OpenPlaySurface(prompt.connectionId))
                }
                ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED ->
                    _state.update {
                        it.copy(
                            pendingMultiStreamJoin =
                                prompt.copy(
                                    isBusy = false,
                                    canCreateVirtual = false,
                                    virtualLimitError = "",
                                    fallbackDisplayId = outcome.fallbackDisplayId ?: prompt.activeDisplayId,
                                ),
                        )
                    }
                ScreenResult.ENCODER_CAPACITY_EXHAUSTED -> {
                    pendingConfirmContexts.remove(prompt.connectionId)
                    _state.update { it.copy(pendingMultiStreamJoin = null) }
                    _events.tryEmit(PlayUiEvent.ShowNotice(R.string.multistream_encoder_shared_note))
                }
                else -> {
                    pendingConfirmContexts.remove(prompt.connectionId)
                    _state.update { it.copy(pendingMultiStreamJoin = null) }
                    recordLocalEnding(prompt.connectionId, EndReason.VIEWER_FAILED, app = prompt.appId)
                }
            }
        }
    }

    fun onShowOnCast(
        connectionId: String,
        targetId: String,
        bindContext: PlayAutoBindContext,
        targetName: String? = null,
    ) {
        clearLocalEnding(connectionId)
        clearPendingPlay(connectionId)
        scope.launch {
            when (screenController.playOnCast(connectionId, targetId)) {
                ScreenResult.DONE -> {
                    val undoToken = applyAutoBind(connectionId, bindContext)
                    closeShowOnPicker()
                    if (undoToken != null) _events.tryEmit(PlayUiEvent.AutoBoundControllers(undoToken))
                }
                ScreenResult.UNKNOWN_TARGET -> {
                    _state.update { current ->
                        val removed = current.removedCastTargets[connectionId].orEmpty() + targetId
                        current.copy(removedCastTargets = current.removedCastTargets + (connectionId to removed))
                    }
                    _events.tryEmit(PlayUiEvent.ShowNotice(R.string.cast_target_gone_s, targetName.orEmpty()))
                }
                ScreenResult.NOTHING_PLAYABLE,
                ScreenResult.UNREACHABLE,
                ScreenResult.REFUSED,
                ScreenResult.NOT_GRANTED,
                -> _events.tryEmit(PlayUiEvent.ShowNotice(R.string.cast_could_not_show_on_tv))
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
        confirmedTakeover: Boolean = false,
    ) {
        val before = screenController.screens.screenOf(connectionId)
        val stateBefore = before?.state
        val videoBefore = stateBefore?.video
        if (maybePromptMultiStreamOrTakeover(connectionId, appId, bindContext, before, confirmedTakeover)) return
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
                val undoToken = applyAutoBind(connectionId, bindContext)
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

    private fun maybePromptMultiStreamOrTakeover(
        connectionId: String,
        appId: String,
        bindContext: PlayAutoBindContext,
        before: PcScreen?,
        confirmedTakeover: Boolean,
    ): Boolean {
        val stateBefore = before?.state
        val notViewingHere = before?.viewing?.picture == null
        if (confirmedTakeover || stateBefore == null || !notViewingHere) return false
        val multi = stateBefore.multiStream
        val activeStreams = stateBefore.capacity?.activeStreams ?: 0
        return when {
            multi?.supported == true && activeStreams > 0 -> {
                showMultiStreamJoinPrompt(connectionId, appId, bindContext, stateBefore, multi, activeStreams)
                true
            }
            isTelevision && isVideoOccupiedElsewhere(stateBefore.video) -> {
                showTvTakeoverPrompt(connectionId, appId, bindContext, stateBefore.video)
                true
            }
            else -> false
        }
    }

    private fun isVideoOccupiedElsewhere(video: ScreenPlace): Boolean = video == ScreenPlace.AnotherDevice || video is ScreenPlace.Cast

    private fun showMultiStreamJoinPrompt(
        connectionId: String,
        appId: String,
        bindContext: PlayAutoBindContext,
        stateBefore: com.tinkernorth.dish.core.model.ScreenState,
        multi: com.tinkernorth.dish.core.model.MultiStreamMeta,
        activeStreams: Int,
    ) {
        val activeDisplay =
            stateBefore.streams.firstOrNull()?.displayId
                ?: stateBefore.displays.firstOrNull { it.active }?.id
                ?: ""
        val appName =
            stateBefore.apps
                .firstOrNull { it.id == appId }
                ?.name
                .orEmpty()
        pendingConfirmContexts[connectionId] = bindContext
        _state.update {
            it.copy(
                pendingMultiStreamJoin =
                    MultiStreamJoinPromptUi(
                        connectionId = connectionId,
                        pcName = bindContext.pcName,
                        appId = appId,
                        appName = appName,
                        activeDisplayId = activeDisplay,
                        activeViewerCount = activeStreams,
                        canCreateVirtual = multi.virtualDisplayDriver.canCreateVirtual,
                        isAdmin = multi.isAdmin,
                    ),
            )
        }
        scope.launch { refreshMultiStreamJoinDisplays(connectionId) }
    }

    private suspend fun refreshMultiStreamJoinDisplays(connectionId: String) {
        val catalog = (screenController.fetchDisplays(connectionId) as? ScreenAnswer.Ok)?.value ?: return
        _state.update { current -> mergeDisplaysCatalogIntoJoinState(current, connectionId, catalog) }
    }

    private fun showTvTakeoverPrompt(
        connectionId: String,
        appId: String,
        bindContext: PlayAutoBindContext,
        videoBefore: ScreenPlace,
    ) {
        val currentPlace = (videoBefore as? ScreenPlace.Cast)?.name.orEmpty()
        pendingConfirmContexts[connectionId] = bindContext
        _state.update {
            it.copy(
                pendingTakeoverPrompt =
                    TvTakeoverPromptUi(
                        connectionId = connectionId,
                        pcName = bindContext.pcName,
                        appId = appId,
                        currentPlaceLabel = currentPlace,
                    ),
            )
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
        const val WOL_RECONNECT_POLL_MS = 5_000L
        val PENDING_WAIT_LINK_STATES =
            setOf(PlayCardLinkState.ONLINE, PlayCardLinkState.NOT_CONNECTED, PlayCardLinkState.CONNECTING)
    }
}

private fun mergeDisplaysCatalogIntoJoinState(
    current: PlaySessionUiState,
    connectionId: String,
    catalog: DisplaysCatalog,
): PlaySessionUiState {
    val prompt = current.pendingMultiStreamJoin
    if (prompt == null || prompt.connectionId != connectionId) return current
    val activeDisplay =
        prompt.activeDisplayId.ifBlank {
            catalog.displays
                .firstOrNull { it.active }
                ?.id
                .orEmpty()
        }
    return current.copy(
        pendingMultiStreamJoin =
            prompt.copy(
                activeDisplayId = activeDisplay,
                canCreateVirtual = catalog.virtualDisplayDriver.canCreateVirtual,
            ),
    )
}
