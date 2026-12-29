// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PLAY_CLOSE_GRACE_MS
import com.tinkernorth.dish.composer.PLAY_PILL_TRANSIENT_STATUS_MS
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayControlsChromeEffect
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayControlsChromeModel
import com.tinkernorth.dish.composer.PlayHudLabels
import com.tinkernorth.dish.composer.PlayOverlayEffect
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.composer.PlayTelemetryInput
import com.tinkernorth.dish.composer.PlayTelemetryTracker
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.composer.reducePlayControlsChrome
import com.tinkernorth.dish.composer.reducePlayOverlay
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.isUserLocalSoundMuted
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.PlayTelemetryPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceOverlayPanel
import com.tinkernorth.dish.ui.main.overlay.PlayTelemetryHudSnapshot
import com.tinkernorth.dish.ui.main.overlay.overlayPanelFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Unscoped Hilt bundle keeping [PlaySurfaceViewModel]'s constructor concise. */
class PlaySurfaceViewModelDeps
    @Inject
    constructor(
        val screenController: ScreenController,
        val moonlight: MoonlightConnectionManager,
        val hub: ConnectionCoordinator,
        val streamSettings: StreamSettingsRepository,
        val deviceSource: ViewerDeviceSource,
        val hostFeaturesStore: SatelliteHostFeaturesStore,
        val moonlightHostFacts: MoonlightHostFactsStore,
        val telemetryPreferenceStore: PlayTelemetryPreferenceStore,
        val controlModeStore: PlayControlModeStore,
    )

internal data class PlaySurfaceUiSnapshot(
    val connectionId: String = "",
    val isMoonlight: Boolean = false,
    val pcName: String = "",
    val screen: PcScreen? = null,
    val features: HostFeatureSet? = null,
    val status: ViewerStatus? = null,
    val mediaSnapshot: PlayOverlayMediaSnapshot? = null,
    val viewerPhase: ViewerPhase = ViewerPhase.OPENING,
    val hasShownFirstPicture: Boolean = false,
    val hostHidesItsScreen: Boolean = false,
    val closeState: PlayAppCloseState = PlayAppCloseState.IDLE,
    val closingApp: ScreenApp? = null,
    val soundFailedVisible: Boolean = false,
    val soundOffVisible: Boolean = false,
    val gamepadNoticeVisible: Boolean = false,
    val modeNoticeSessionMode: SessionMode? = null,
    val sessionMode: SessionMode = SessionMode.GAME,
    val telemetryMode: PlayTelemetryHudMode = PlayTelemetryHudMode.OFF,
    val activeDiagnostic: StreamingDiagnosticKind? = null,
    val telemetryHud: PlayTelemetryHudSnapshot = PlayTelemetryHudSnapshot(),
    val canMoveScreen: Boolean = false,
    val showViewersAction: Boolean = false,
    val liveQualityBanner: LiveReconfigureBanner = LiveReconfigureBanner.NONE,
)

internal sealed interface PlaySurfaceVmEvent {
    data object MovedToCast : PlaySurfaceVmEvent

    data class LiveFormatReconfigure(
        val resolved: ResolvedStreamSettings,
    ) : PlaySurfaceVmEvent

    data class OverlayEffects(
        val effects: List<PlayOverlayEffect>,
    ) : PlaySurfaceVmEvent

    data class ChromeEffects(
        val effects: List<PlayControlsChromeEffect>,
    ) : PlaySurfaceVmEvent
}

/**
 * Single `@HiltViewModel` owning PlaySurface overlay navigation, live Video/Audio settings,
 * telemetry HUD tracking, transient banners, multi-stream actions, and Phone/Tablet controls
 * chrome state — replacing 5 Activity-coupled controllers with zero `Activity` or `View` imports.
 */
@HiltViewModel
class PlaySurfaceViewModel internal constructor(
    internal val deps: PlaySurfaceViewModelDeps,
    val isTelevision: Boolean,
    private val clockUptimeMs: () -> Long,
) : ViewModel() {
    @Inject
    constructor(
        deps: PlaySurfaceViewModelDeps,
        tvFormFactor: TvFormFactor,
    ) : this(deps, tvFormFactor.isTelevision, SystemClock::uptimeMillis)

    private val telemetryTracker = PlayTelemetryTracker()
    private var hudLabels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None")
    private var condensedHud = false
    private var initialized = false

    private val _overlayNav = MutableStateFlow(PlayOverlayStackState())
    val overlayNav: StateFlow<PlayOverlayStackState> = _overlayNav.asStateFlow()

    val activePanel: StateFlow<PlaySurfaceOverlayPanel> =
        _overlayNav
            .map(::overlayPanelFor)
            .stateIn(viewModelScope, SharingStarted.Eagerly, PlaySurfaceOverlayPanel.None)

    private val _controlsChrome = MutableStateFlow(PlayControlsChromeModel())
    val controlsChrome: StateFlow<PlayControlsChromeModel> = _controlsChrome.asStateFlow()

    val overlayHostVisible: StateFlow<Boolean> =
        combine(activePanel, _controlsChrome) { panel, chrome ->
            panel != PlaySurfaceOverlayPanel.None || (!isTelevision && chrome.hasVisibleChrome)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val uiStateFlow = MutableStateFlow(PlaySurfaceUiSnapshot())
    internal val ui: StateFlow<PlaySurfaceUiSnapshot> = uiStateFlow.asStateFlow()

    private val eventsFlow =
        MutableSharedFlow<PlaySurfaceVmEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    internal val events: SharedFlow<PlaySurfaceVmEvent> = eventsFlow.asSharedFlow()

    internal val liveSettings: PlayLiveSettingsSession =
        PlayLiveSettingsSession(
            deps =
                PlayLiveSettingsDeps(
                    screenController = deps.screenController,
                    moonlight = deps.moonlight,
                    streamSettings = deps.streamSettings,
                    deviceSource = deps.deviceSource,
                    hostFeaturesStore = deps.hostFeaturesStore,
                    moonlightHostFacts = deps.moonlightHostFacts,
                ),
            scope = viewModelScope,
            isTelevision = isTelevision,
            onLiveFormatReconfigure = ::emitLiveFormatReconfigure,
            onSoundFailed = ::showSoundFailed,
        )

    private var closingGraceJob: Job? = null
    private var soundFailedJob: Job? = null
    private var soundOffJob: Job? = null
    private var gamepadNoticeJob: Job? = null
    private var modeNoticeJob: Job? = null

    init {
        viewModelScope.launch {
            liveSettings.state.collect { ls ->
                uiStateFlow.update { it.copy(liveQualityBanner = ls.liveQualityBanner) }
            }
        }
    }

    internal fun attachSession(
        connectionId: String,
        initialMode: PlayControlMode,
        pcName: String,
        labels: PlayHudLabels,
        condensed: Boolean,
    ) {
        hudLabels = labels
        condensedHud = condensed
        if (initialized && uiStateFlow.value.connectionId == connectionId) return
        initialized = true
        val isMoonlight = connectionId.startsWith(MoonlightConnection.ID_PREFIX)
        telemetryTracker.reset(clockUptimeMs())
        liveSettings.attach(connectionId, isMoonlight)
        _controlsChrome.value = PlayControlsChromeModel(activeMode = initialMode)
        uiStateFlow.value =
            PlaySurfaceUiSnapshot(
                connectionId = connectionId,
                isMoonlight = isMoonlight,
                pcName = pcName,
                telemetryMode = deps.telemetryPreferenceStore.mode,
            )
    }

    internal fun updateCondensedHud(condensed: Boolean) {
        condensedHud = condensed
    }

    internal fun updatePcName(name: String) {
        if (name.isBlank() || name == uiStateFlow.value.pcName) return
        uiStateFlow.update { it.copy(pcName = name) }
    }

    internal fun onMediaUpdate(update: PlayMediaStateUpdate) {
        val cur = uiStateFlow.value
        val telemetry =
            telemetryTracker.update(
                PlayTelemetryInput(
                    screen = update.screen,
                    features = update.features,
                    mediaSnapshot = update.mediaSnapshot,
                    status = update.status,
                    telemetryMode = cur.telemetryMode,
                    localMuted = !cur.isMoonlight && deps.screenController.isUserLocalSoundMuted(cur.connectionId),
                    condensed = condensedHud,
                    labels = hudLabels,
                    nowMs = update.nowMs,
                ),
            )
        val reconciledClose = reconcileCloseState(cur.closeState, cur.closingApp, update.screen)
        if (reconciledClose.first != PlayAppCloseState.CLOSING) {
            closingGraceJob?.cancel()
        }
        val rosterCount =
            update.screen
                ?.state
                ?.roster
                ?.size ?: 0
        uiStateFlow.update {
            it.copy(
                screen = update.screen,
                features = update.features,
                status = update.status,
                mediaSnapshot = update.mediaSnapshot,
                viewerPhase = update.phase,
                hasShownFirstPicture = update.hasFirstPicture,
                hostHidesItsScreen = update.hostHidesScreen,
                closeState = reconciledClose.first,
                closingApp = reconciledClose.second,
                activeDiagnostic = telemetry.diagnostic,
                telemetryHud = PlayTelemetryHudSnapshot(it.telemetryMode, telemetry.hudText),
                canMoveScreen = canMoveScreenFromSurface(it.isMoonlight, update.screen),
                showViewersAction = !it.isMoonlight && rosterCount > 1,
            )
        }
    }

    internal fun dispatchOverlay(event: PlayOverlayEvent) {
        val prevTop = _overlayNav.value.top
        val reduction = reducePlayOverlay(_overlayNav.value, event)
        _overlayNav.value = reduction.state
        val nextTop = reduction.state.top
        if (prevTop == PlayOverlayFrame.AudioStream && nextTop != PlayOverlayFrame.AudioStream) {
            liveSettings.clearTransientAudioDialogs()
        }
        when (nextTop) {
            PlayOverlayFrame.VideoStream -> liveSettings.onVideoPanelOpened()
            PlayOverlayFrame.AudioStream -> liveSettings.onAudioPanelOpened()
            PlayOverlayFrame.ViewersRoster -> viewModelScope.launch { deps.screenController.refreshRoster(uiStateFlow.value.connectionId) }
            PlayOverlayFrame.ControlsQuickPill -> dispatchChrome(PlayControlsChromeEvent.SetPillExpanded(true))
            else -> Unit
        }
        dispatchChrome(PlayControlsChromeEvent.OverlayOpenChanged(reduction.state.isCommandOverlayActive))
        if (reduction.effects.isNotEmpty()) {
            emitEvent(PlaySurfaceVmEvent.OverlayEffects(reduction.effects))
        }
    }

    internal fun dispatchChrome(event: PlayControlsChromeEvent): Boolean {
        val reduction = reducePlayControlsChrome(_controlsChrome.value, event)
        _controlsChrome.value = reduction.state
        if (reduction.effects.isNotEmpty()) {
            emitEvent(PlaySurfaceVmEvent.ChromeEffects(reduction.effects))
        }
        return reduction.consumed
    }

    internal fun clearOverlayStackOnStop() {
        liveSettings.clearTransientAudioDialogs()
        _overlayNav.value = PlayOverlayStackState()
        dispatchChrome(PlayControlsChromeEvent.OverlayOpenChanged(false))
    }

    internal fun cycleTelemetryMode(): PlayTelemetryHudMode {
        val next = deps.telemetryPreferenceStore.cycleMode()
        val cur = uiStateFlow.value
        val hudText =
            telemetryTracker.formatCurrentHud(
                PlayTelemetryInput(
                    screen = cur.screen,
                    features = cur.features,
                    mediaSnapshot = cur.mediaSnapshot,
                    status = cur.status,
                    telemetryMode = next,
                    localMuted = !cur.isMoonlight && deps.screenController.isUserLocalSoundMuted(cur.connectionId),
                    condensed = condensedHud,
                    labels = hudLabels,
                    nowMs = clockUptimeMs(),
                ),
            )
        uiStateFlow.update { it.copy(telemetryMode = next, telemetryHud = PlayTelemetryHudSnapshot(next, hudText)) }
        return next
    }

    internal fun updateSessionMode(
        mode: SessionMode,
        announce: Boolean,
    ) {
        uiStateFlow.update { it.copy(sessionMode = mode, modeNoticeSessionMode = if (announce) mode else it.modeNoticeSessionMode) }
        if (announce) {
            modeNoticeJob?.cancel()
            modeNoticeJob =
                viewModelScope.launch {
                    delay(PLAY_PILL_TRANSIENT_STATUS_MS)
                    uiStateFlow.update { it.copy(modeNoticeSessionMode = null) }
                }
        }
    }

    internal fun showSoundFailed() {
        uiStateFlow.update { it.copy(soundFailedVisible = true) }
        soundFailedJob?.cancel()
        soundFailedJob =
            viewModelScope.launch {
                delay(PLAY_PILL_TRANSIENT_STATUS_MS)
                uiStateFlow.update { it.copy(soundFailedVisible = false) }
            }
    }

    internal fun showSoundOff() {
        uiStateFlow.update { it.copy(soundOffVisible = true) }
        soundOffJob?.cancel()
        soundOffJob =
            viewModelScope.launch {
                delay(PLAY_PILL_TRANSIENT_STATUS_MS)
                uiStateFlow.update { it.copy(soundOffVisible = false) }
            }
    }

    internal fun showGamepadNotice() {
        uiStateFlow.update { it.copy(gamepadNoticeVisible = true) }
        gamepadNoticeJob?.cancel()
        gamepadNoticeJob =
            viewModelScope.launch {
                delay(PLAY_PILL_TRANSIENT_STATUS_MS)
                uiStateFlow.update { it.copy(gamepadNoticeVisible = false) }
            }
    }

    internal fun startClosingApp(
        app: ScreenApp,
        force: Boolean,
        closeOnBackend: () -> Unit,
    ) {
        uiStateFlow.update { it.copy(closingApp = app, closeState = PlayAppCloseState.CLOSING) }
        dispatchOverlay(PlayOverlayEvent.DismissAll)
        closingGraceJob?.cancel()
        closingGraceJob =
            viewModelScope.launch {
                delay(PLAY_CLOSE_GRACE_MS)
                uiStateFlow.update { cur ->
                    if (cur.closeState == PlayAppCloseState.CLOSING) cur.copy(closeState = PlayAppCloseState.STILL_RUNNING) else cur
                }
            }
        closeOnBackend()
        if (!uiStateFlow.value.isMoonlight) {
            viewModelScope.launch { deps.screenController.closeApp(uiStateFlow.value.connectionId, app.id, force = force) }
        }
    }

    internal fun muteSoundHere() {
        val cur = uiStateFlow.value
        if (cur.isMoonlight) {
            deps.moonlight.get(cur.connectionId)?.setSound(false)
        } else {
            viewModelScope.launch { deps.screenController.silenceTheSound(cur.connectionId) }
        }
    }

    internal fun restoreSoundHere() {
        val cur = uiStateFlow.value
        if (cur.isMoonlight) {
            deps.moonlight.get(cur.connectionId)?.setSound(true)
            return
        }
        viewModelScope.launch {
            if (deps.screenController.giveTheSoundBack(cur.connectionId) == ScreenResult.NOTHING_PLAYABLE) {
                showSoundFailed()
            }
        }
    }

    internal fun moveToCastTarget(targetId: String) {
        val id = uiStateFlow.value.connectionId
        viewModelScope.launch {
            if (deps.screenController.playOnCast(id, targetId) == ScreenResult.DONE) {
                dispatchOverlay(PlayOverlayEvent.DismissAll)
                emitEvent(PlaySurfaceVmEvent.MovedToCast)
            }
        }
    }

    internal fun cycleRosterPolicy(
        streamId: Long,
        nextMode: InputControlMode,
    ) {
        viewModelScope.launch { deps.screenController.setStreamInputPolicy(uiStateFlow.value.connectionId, streamId, nextMode) }
    }

    internal fun removeViewer(streamId: Long) {
        viewModelScope.launch { deps.screenController.removeViewerStream(uiStateFlow.value.connectionId, streamId) }
    }

    internal fun togglePanicMute(muted: Boolean) {
        viewModelScope.launch { deps.screenController.setRosterPanicMute(uiStateFlow.value.connectionId, muted) }
    }

    internal fun currentViewerStatus(): ViewerStatus? {
        val cur = uiStateFlow.value
        return if (cur.isMoonlight) {
            deps.moonlight.get(cur.connectionId)?.viewerStatus()
        } else {
            deps.screenController.viewerStatus(cur.connectionId)
        }
    }

    internal fun currentMoonlightChannels(): Int? = deps.moonlight.get(uiStateFlow.value.connectionId)?.sessionAudioChannels

    private fun emitLiveFormatReconfigure(resolved: ResolvedStreamSettings) = emitEvent(PlaySurfaceVmEvent.LiveFormatReconfigure(resolved))

    private fun emitEvent(event: PlaySurfaceVmEvent) {
        val ok = eventsFlow.tryEmit(event)
        if (ok) Unit
    }

    private companion object {
        const val EVENT_BUFFER = 16
    }
}

internal fun canMoveScreenFromSurface(
    isMoonlight: Boolean,
    screen: PcScreen?,
): Boolean = !isMoonlight && screen?.grant?.granted == true && screen.state?.video !is ScreenPlace.Cast

private fun reconcileCloseState(
    currentState: PlayAppCloseState,
    tracked: ScreenApp?,
    screen: PcScreen?,
): Pair<PlayAppCloseState, ScreenApp?> {
    val activeAppId = screen?.state?.app?.id
    val trackedRow = tracked?.let { t -> screen?.state?.apps?.firstOrNull { it.id == t.id } }
    val currentRow = activeAppId?.let { id -> screen.state.apps.firstOrNull { it.id == id } }
    return when {
        currentState != PlayAppCloseState.IDLE && (activeAppId == null || (trackedRow != null && !trackedRow.running)) ->
            PlayAppCloseState.IDLE to null
        trackedRow?.isStillRunning == true || currentRow?.isStillRunning == true ->
            PlayAppCloseState.STILL_RUNNING to (trackedRow ?: currentRow)
        else -> currentState to tracked
    }
}
