// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.net.WakeOnLanPort
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.system.TvFormFactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Layer-3 coordinator for play-card launches, pending auto-reconnect queues, auto-bind/undo,
 * Cast destination selection, sound routing, and Wake/Sleep actions (D-91).
 *
 * Zero `android.*`, zero `R.string`, zero `DishPlace`, and zero concrete `ScreenController` or
 * `ConnectionCoordinator` dependencies — 100% JVM-testable with named fake ports.
 */
@Singleton
class PlayLaunchCoordinator internal constructor(
    private val screenControl: ScreenControlPort,
    private val hub: BindingOrchestratorPort,
    private val localEndings: LocalEndingStore,
    private val multiStreamJoin: MultiStreamJoinCoordinator,
    private val wakeOnLan: WakeOnLanPort,
    private val scope: CoroutineScope,
    private val isTelevision: Boolean = false,
) {
    @Inject
    constructor(
        screenControl: ScreenControlPort,
        hub: BindingOrchestratorPort,
        localEndings: LocalEndingStore,
        multiStreamJoin: MultiStreamJoinCoordinator,
        wakeOnLan: WakeOnLanPort,
        scope: CoroutineScope,
        tvFormFactor: TvFormFactor,
    ) : this(screenControl, hub, localEndings, multiStreamJoin, wakeOnLan, scope, tvFormFactor.isTelevision)

    private val _state = MutableStateFlow(PlayLaunchState())
    val state: StateFlow<PlayLaunchState> = _state.asStateFlow()

    val localEndingsFlow: StateFlow<Map<String, LocalPictureEnding>> get() = localEndings.localEndings
    val pendingMultiStreamJoin: StateFlow<MultiStreamJoinPrompt?> get() = multiStreamJoin.pendingJoin
    val pendingTakeoverPrompt: StateFlow<TvTakeoverPrompt?> get() = multiStreamJoin.pendingTakeover

    private val _events =
        MutableSharedFlow<PlayDomainEvent>(
            replay = 0,
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: Flow<PlayDomainEvent> = merge(_events, multiStreamJoin.events)

    fun notePlayCardsVisible(ids: Set<String>) {
        if (ids.isEmpty()) return
        _state.update { current ->
            val merged = current.shownInRun + ids
            if (merged == current.shownInRun) current else current.copy(shownInRun = merged)
        }
    }

    fun clearRemovedCastTargets(connectionId: String) {
        if (connectionId !in _state.value.removedCastTargets) return
        _state.update { it.copy(removedCastTargets = it.removedCastTargets - connectionId) }
    }

    fun onNavigationChanged(
        originScope: PlayOriginScope,
        selectedConnectionId: String?,
        editingBinding: Boolean,
    ) {
        val pending = _state.value.pendingPlays
        if (pending.isEmpty()) return
        val kept =
            pending.filterValues { entry ->
                !editingBinding &&
                    when (val origin = entry.origin) {
                        PendingPlayOrigin.Home -> originScope == PlayOriginScope.HOME
                        is PendingPlayOrigin.PcDetail ->
                            originScope == PlayOriginScope.PC_DETAIL && selectedConnectionId == origin.connectionId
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
        localEndings.clear(connectionId)
        val screen = screenControl.screenOf(connectionId)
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
        localEndings.clear(connectionId)
        clearPendingPlay(connectionId)
        val screen = screenControl.screenOf(connectionId)
        val live = resolvePcLiveSession(screen?.state, viewingHere = screen?.viewing?.picture != null)
        // D-112: Never silently steal an active v8 stream (e.g. Shield) on ShowHere; attach non-destructively instead.
        if (live.multiStreamSupported && live.hasActiveOtherStream && !live.castingElsewhere) {
            multiStreamJoin.onJoinActiveStream(connectionId, bindContext)
            return
        }
        scope.launch {
            when (screenControl.showHere(connectionId)) {
                ScreenResult.DONE -> {
                    val undoToken = applyAutoBind(connectionId, bindContext)
                    if (undoToken != null) emitEvent(PlayDomainEvent.AutoBoundControllers(undoToken))
                    emitEvent(PlayDomainEvent.OpenPlaySurface(connectionId))
                }
                ScreenResult.NO_DECODER,
                ScreenResult.NOTHING_PLAYABLE,
                ScreenResult.NO_VIEWER,
                -> recordLocalEnding(connectionId, EndReason.VIEWER_FAILED, app = null)
                else -> Unit
            }
        }
    }

    fun onReturnToStream(connectionId: String) {
        emitEvent(PlayDomainEvent.OpenPlaySurface(connectionId))
    }

    fun onLeaveStream(connectionId: String) {
        screenControl.stopThePictureAsync(connectionId)
    }

    fun onJoinActiveStream(
        connectionId: String,
        bindContext: PlayAutoBindContext,
    ) {
        clearPendingPlay(connectionId)
        multiStreamJoin.onJoinActiveStream(connectionId, bindContext)
    }

    fun onStartNewScreen(
        connectionId: String,
        bindContext: PlayAutoBindContext,
        width: Int = 1920,
        height: Int = 1080,
        refreshHz: Int = 60,
        hdr10: Boolean = false,
    ) {
        clearPendingPlay(connectionId)
        multiStreamJoin.onStartNewScreen(connectionId, bindContext, width, height, refreshHz, hdr10)
    }

    fun confirmTvTakeover() {
        val prompt = multiStreamJoin.consumeTakeoverPrompt() ?: return
        scope.launch { executePlay(prompt.connectionId, prompt.appId, prompt.bindContext, confirmedTakeover = true) }
    }

    fun dismissTvTakeover() = multiStreamJoin.dismissTakeover()

    fun joinWatchTogether() = multiStreamJoin.joinWatchTogether()

    fun joinCreateVirtualScreen(
        width: Int,
        height: Int,
        refreshHz: Int,
        hdr10: Boolean,
    ) = multiStreamJoin.joinCreateVirtualScreen(width, height, refreshHz, hdr10)

    fun joinTakeOver() = multiStreamJoin.joinTakeOver()

    fun dismissMultiStreamJoin() = multiStreamJoin.dismissJoin()

    fun onShowOnCast(
        connectionId: String,
        targetId: String,
        bindContext: PlayAutoBindContext,
        targetName: String? = null,
        onCastStarted: () -> Unit = {},
    ) {
        localEndings.clear(connectionId)
        clearPendingPlay(connectionId)
        scope.launch {
            when (screenControl.playOnCast(connectionId, targetId)) {
                ScreenResult.DONE -> {
                    val undoToken = applyAutoBind(connectionId, bindContext)
                    onCastStarted()
                    if (undoToken != null) emitEvent(PlayDomainEvent.AutoBoundControllers(undoToken))
                }
                ScreenResult.UNKNOWN_TARGET -> {
                    _state.update { current ->
                        val removed = current.removedCastTargets[connectionId].orEmpty() + targetId
                        current.copy(removedCastTargets = current.removedCastTargets + (connectionId to removed))
                    }
                    emitEvent(PlayDomainEvent.ShowNotice(PlayDomainNotice.CastTargetGone(targetName.orEmpty())))
                }
                ScreenResult.NOTHING_PLAYABLE,
                ScreenResult.UNREACHABLE,
                ScreenResult.REFUSED,
                ScreenResult.NOT_GRANTED,
                -> emitEvent(PlayDomainEvent.ShowNotice(PlayDomainNotice.CastCouldNotShowOnTv))
                else -> Unit
            }
        }
    }

    fun onStopPicture(connectionId: String) {
        scope.launch { screenControl.stopThePicture(connectionId) }
    }

    fun onSoundHereToggle(
        connectionId: String,
        currentlyOn: Boolean,
    ) {
        val pictureHere = screenControl.screenOf(connectionId)?.viewing?.picture != null
        if (isTelevision && !pictureHere) return
        scope.launch {
            val result =
                if (currentlyOn) {
                    screenControl.giveTheSoundBack(connectionId)
                } else {
                    screenControl.takeTheSoundHere(connectionId)
                }
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                emitEvent(PlayDomainEvent.ShowSoundFailed)
            }
        }
    }

    fun onSoundWithScreen(connectionId: String) {
        scope.launch {
            if (screenControl.giveTheSoundBack(connectionId) == ScreenResult.NOTHING_PLAYABLE) {
                emitEvent(PlayDomainEvent.ShowSoundFailed)
            }
        }
    }

    fun onSoundOff(connectionId: String) {
        scope.launch { screenControl.silenceTheSound(connectionId) }
    }

    fun onCloseApp(
        connectionId: String,
        appId: String,
    ) {
        scope.launch { screenControl.closeApp(connectionId, appId) }
    }

    fun setCastTvOverlay(
        connectionId: String,
        mode: CastOverlayMode,
    ) {
        _state.update { it.copy(tvOverlayModes = it.tvOverlayModes + (connectionId to mode)) }
        scope.launch { screenControl.setCastOverlay(connectionId, mode) }
    }

    fun refreshRoster(connectionId: String) {
        scope.launch { screenControl.refreshRoster(connectionId) }
    }

    fun setStreamInputPolicy(
        connectionId: String,
        streamId: Long,
        mode: InputControlMode,
    ) {
        scope.launch { screenControl.setStreamInputPolicy(connectionId, streamId, mode) }
    }

    fun removeViewerStream(
        connectionId: String,
        streamId: Long,
    ) {
        scope.launch { screenControl.removeViewerStream(connectionId, streamId) }
    }

    fun setRosterPanicMute(
        connectionId: String,
        muted: Boolean,
    ) {
        scope.launch { screenControl.setRosterPanicMute(connectionId, muted) }
    }

    fun sleepPc(connectionId: String) {
        scope.launch { screenControl.putHostToSleep(connectionId) }
    }

    fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
    ) {
        emitEvent(PlayDomainEvent.ShowNotice(PlayDomainNotice.WakingPc))
        wakeOnLan.wakePc(
            connectionId = connectionId,
            macAddress = macAddress,
            hostIp = hostIp,
            reconnect = hub::reconnectForThePerson,
            isReachable = ::isScreenStateReady,
        )
    }

    private fun isScreenStateReady(connectionId: String): Boolean = screenControl.screenOf(connectionId)?.state != null

    fun undoAutoBind(token: PlayAutoBindUndoToken) {
        undoPlayAutoBind(hub, token)
    }

    fun flushSoundEndedMessagesWhileInView(screens: Map<String, PcScreen>) {
        if (isTelevision) return
        for ((id, screen) in screens) {
            val message = soundEndedMessageFor(screen.ended) ?: continue
            screenControl.acknowledgeTheEnd(id)
            emitEvent(PlayDomainEvent.ShowSoundEnded(message))
        }
    }

    private suspend fun executePlay(
        connectionId: String,
        appId: String,
        bindContext: PlayAutoBindContext,
        confirmedTakeover: Boolean = false,
    ) {
        val before = screenControl.screenOf(connectionId)
        if (maybePromptMultiStreamOrTakeover(connectionId, appId, bindContext, before, confirmedTakeover)) return
        val willLandHere =
            isTelevision ||
                willPlayLandOnThisDevice(video = before?.state?.video, viewingPictureHere = before?.viewing?.picture != null)
        val result = if (isTelevision) screenControl.playHere(connectionId, appId) else screenControl.play(connectionId, appId)
        when (result) {
            ScreenResult.DONE -> {
                val undoToken = applyAutoBind(connectionId, bindContext)
                val openedHere = didPlayOpenHere(isTelevision, willLandHere, screenControl.screenOf(connectionId))
                if (undoToken != null && !openedHere) emitEvent(PlayDomainEvent.AutoBoundControllers(undoToken))
                if (openedHere) emitEvent(PlayDomainEvent.OpenPlaySurface(connectionId))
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
        val live = resolvePcLiveSession(stateBefore, viewingHere = false)
        return when {
            multi?.supported == true && live.effectiveStreamCount > 0 -> {
                multiStreamJoin.showJoinPrompt(connectionId, appId, bindContext, stateBefore, multi, live.effectiveStreamCount)
                true
            }
            isTelevision && (stateBefore.video == ScreenPlace.AnotherDevice || stateBefore.video is ScreenPlace.Cast) -> {
                multiStreamJoin.showTakeoverPrompt(connectionId, appId, bindContext, stateBefore.video)
                true
            }
            else -> false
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
        val currentEpoch = screenControl.screenOf(connectionId)?.state?.epoch ?: 0L
        localEndings.record(connectionId, reason, app, currentEpoch)
    }

    private fun clearPendingPlay(connectionId: String) {
        if (connectionId !in _state.value.pendingPlays) return
        _state.update { it.copy(pendingPlays = it.pendingPlays - connectionId) }
    }

    private fun emitEvent(event: PlayDomainEvent) {
        val ok = _events.tryEmit(event)
        if (ok) Unit
    }

    private companion object {
        const val EVENT_BUFFER = 8
        val PENDING_WAIT_LINK_STATES =
            setOf(PlayCardLinkState.ONLINE, PlayCardLinkState.NOT_CONNECTED, PlayCardLinkState.CONNECTING)
    }
}

private fun didPlayOpenHere(
    isTelevision: Boolean,
    willLandHere: Boolean,
    after: PcScreen?,
): Boolean =
    isTelevision ||
        after?.viewing?.picture != null ||
        (willLandHere && after?.state?.video == ScreenPlace.Here)
