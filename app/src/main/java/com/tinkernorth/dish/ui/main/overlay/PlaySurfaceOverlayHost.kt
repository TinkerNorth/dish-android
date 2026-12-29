// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.core.model.mergeStreamDomainOverrides
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.AudioLiveStateCard
import com.tinkernorth.dish.ui.main.AudioStreamBuildInput
import com.tinkernorth.dish.ui.main.AudioStreamPrefsInput
import com.tinkernorth.dish.ui.main.AudioStreamTransientUiInput
import com.tinkernorth.dish.ui.main.PlayAudioStreamOverlay
import com.tinkernorth.dish.ui.main.PlayControlsChromeCallbacks
import com.tinkernorth.dish.ui.main.PlayControlsChromeOverlay
import com.tinkernorth.dish.ui.main.PlayQuickSettingsOverlay
import com.tinkernorth.dish.ui.main.PlaySurfaceViewModel
import com.tinkernorth.dish.ui.main.buildAudioHealthSnapshot
import com.tinkernorth.dish.ui.main.buildAudioStreamUi
import com.tinkernorth.dish.ui.main.castTargetsFlow
import com.tinkernorth.dish.ui.screens.PcDetailShowOnChoice
import com.tinkernorth.dish.ui.screens.PlayDestinationCastUi
import com.tinkernorth.dish.ui.screens.PlayDestinationSheet
import com.tinkernorth.dish.ui.screens.PlayDestinationSheetUi
import com.tinkernorth.dish.ui.screens.StreamRosterMemberUi
import com.tinkernorth.dish.ui.screens.StreamRosterSheet
import com.tinkernorth.dish.ui.screens.StreamRosterUi
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay

private const val AUDIO_HEALTH_POLL_MS = 500L

/**
 * Single Compose overlay host for `PlaySurfaceActivity`, collapsing 5 separate `ComposeView`s
 * (ControlsChrome, VideoStream, AudioStream, MoveScreen, ViewersRoster) into one.
 *
 * Strictly obeys Rule N8 & ERR-R4-18: collects ONLY `overlayHostVisible` before returning early
 * so the host emits **0 Compose nodes** at rest (even while Telemetry HUD is ON).
 */
@Composable
internal fun PlaySurfaceOverlayHost(
    viewModel: PlaySurfaceViewModel,
    callbacks: PlaySurfaceOverlayHostCallbacks,
) {
    val isVisible by viewModel.overlayHostVisible.collectAsStateWithLifecycle()
    if (!isVisible) return
    PlaySurfaceOverlayHostBody(viewModel = viewModel, callbacks = callbacks)
}

@Composable
private fun PlaySurfaceOverlayHostBody(
    viewModel: PlaySurfaceViewModel,
    callbacks: PlaySurfaceOverlayHostCallbacks,
) {
    val panel by viewModel.activePanel.collectAsStateWithLifecycle()
    DishTheme(darkTheme = true) {
        if (!viewModel.isTelevision && callbacks.controlsChrome != null) {
            PlayControlsChromePanelLeaf(viewModel = viewModel, callbacks = callbacks.controlsChrome)
        }
        when (val active = panel) {
            PlaySurfaceOverlayPanel.None -> Unit
            is PlaySurfaceOverlayPanel.VideoStream ->
                PlayVideoStreamPanelLeaf(
                    viewModel = viewModel,
                    hasParent = active.hasParent,
                    callbacks = callbacks.video,
                    onDismiss = callbacks.onDismissActivePanel,
                )
            is PlaySurfaceOverlayPanel.AudioStream ->
                PlayAudioStreamPanelLeaf(
                    viewModel = viewModel,
                    hasParent = active.hasParent,
                    callbacks = callbacks.audio,
                    onDismiss = callbacks.onDismissActivePanel,
                )
            PlaySurfaceOverlayPanel.MoveScreen ->
                PlayMoveScreenPanelLeaf(
                    viewModel = viewModel,
                    callbacks = callbacks.multiStream,
                    onDismiss = callbacks.onDismissActivePanel,
                )
            PlaySurfaceOverlayPanel.ViewersRoster ->
                PlayViewersRosterPanelLeaf(
                    viewModel = viewModel,
                    callbacks = callbacks.multiStream,
                    onDismiss = callbacks.onDismissActivePanel,
                )
        }
    }
}

@Composable
private fun PlayControlsChromePanelLeaf(
    viewModel: PlaySurfaceViewModel,
    callbacks: PlayControlsChromeCallbacks,
) {
    val chrome by viewModel.controlsChrome.collectAsStateWithLifecycle()
    if (!chrome.hasVisibleChrome) return
    val prefs by viewModel.deps.controlModeStore.state
        .collectAsStateWithLifecycle()
    val ui = remember(chrome, prefs) { chrome.toChromeUiState(prefs) }
    PlayControlsChromeOverlay(state = ui, callbacks = callbacks)
}

@Composable
private fun PlayVideoStreamPanelLeaf(
    viewModel: PlaySurfaceViewModel,
    hasParent: Boolean,
    callbacks: PlaySurfaceVideoPanelCallbacks,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val meta by viewModel.sessionMeta.collectAsStateWithLifecycle()
    val ls by viewModel.liveSettings.state.collectAsStateWithLifecycle()
    val panel by viewModel.deps.streamSettings.panelState
        .collectAsStateWithLifecycle()
    val global by viewModel.deps.streamSettings.globalState
        .collectAsStateWithLifecycle()
    val perPc by viewModel.deps.streamSettings.perPcOverrides
        .collectAsStateWithLifecycle()
    val perGame by viewModel.deps.streamSettings.perGameOverrides
        .collectAsStateWithLifecycle()
    val appId = viewModel.liveSettings.currentAppId()
    val noticeText = ls.videoNoticeRes?.let { stringResource(it) }
    val editorUi =
        remember(context, meta.connectionId, appId, panel, global, perPc, perGame, ls.liveVideo, ls.liveAudio, noticeText) {
            buildVideoEditorUi(context, viewModel, meta.connectionId, appId, panel, ls.liveVideo, ls.liveAudio, noticeText)
        }
    PlayQuickSettingsOverlay(
        ui = editorUi,
        isTelevision = viewModel.isTelevision,
        hasParent = hasParent,
        onOverrideChange = callbacks.onOverrideChange,
        onEffectiveChange = callbacks.onEffectiveChange,
        onResetAll = callbacks.onResetAll,
        onSaveForGame = callbacks.onSaveForGame,
        onSaveForPc = callbacks.onSaveForPc,
        onDismiss = onDismiss,
    )
}

@Composable
private fun PlayAudioStreamPanelLeaf(
    viewModel: PlaySurfaceViewModel,
    hasParent: Boolean,
    callbacks: PlaySurfaceAudioPanelCallbacks,
    onDismiss: () -> Unit,
) {
    val audioUi = rememberPlayAudioStreamUi(viewModel)
    val overlayCallbacks = remember(callbacks, onDismiss) { toAudioOverlayCallbacks(callbacks, onDismiss) }
    PlayAudioStreamOverlay(
        ui = audioUi,
        isTelevision = viewModel.isTelevision,
        hasParent = hasParent,
        callbacks = overlayCallbacks,
        liveStateCard = { PlayAudioHealthLeaf(viewModel = viewModel) },
    )
}

@Composable
private fun rememberPlayAudioStreamUi(viewModel: PlaySurfaceViewModel): com.tinkernorth.dish.ui.main.PlayAudioStreamUi {
    val context = LocalContext.current
    val meta by viewModel.sessionMeta.collectAsStateWithLifecycle()
    val screens by viewModel.deps.screenController.screens.state
        .collectAsStateWithLifecycle()
    val ls by viewModel.liveSettings.state.collectAsStateWithLifecycle()
    val global by viewModel.deps.streamSettings.globalState
        .collectAsStateWithLifecycle()
    val perPc by viewModel.deps.streamSettings.perPcOverrides
        .collectAsStateWithLifecycle()
    val perGame by viewModel.deps.streamSettings.perGameOverrides
        .collectAsStateWithLifecycle()
    val panel by viewModel.deps.streamSettings.panelState
        .collectAsStateWithLifecycle()
    val audioOutput by viewModel.deps.streamSettings.audioOutputState
        .collectAsStateWithLifecycle()
    val activeAudio = ls.stagedAudio ?: ls.liveAudio
    val screen = if (meta.isMoonlight) null else screens[meta.connectionId]
    val features = if (meta.isMoonlight) null else viewModel.deps.hostFeaturesStore.featuresFor(meta.connectionId)
    val appId = viewModel.liveSettings.currentAppId()
    val combined = mergeStreamDomainOverrides(ls.liveVideo, activeAudio)
    val resolved =
        remember(meta.connectionId, panel, global, perPc, perGame, combined, appId) {
            viewModel.deps.streamSettings.resolve(meta.connectionId, appId, combined, panel)
        }
    val noticeText = ls.audioNoticeRes?.let { stringResource(it) }
    val moonlightChannels = remember(meta.connectionId, meta.isMoonlight) { viewModel.currentMoonlightChannels() }
    val prefsInput =
        remember(resolved.effective.audioChannels, resolved.effective.soundStrategy, activeAudio) {
            AudioStreamPrefsInput(resolved.effective.audioChannels, resolved.effective.soundStrategy, activeAudio)
        }
    val transientUi =
        remember(ls.selectedRouteOverride, ls.pendingRouteConfirm, ls.stagedAudio != null, appId, noticeText) {
            AudioStreamTransientUiInput(
                routeOverride = ls.selectedRouteOverride,
                confirmRoute = ls.pendingRouteConfirm,
                hasStaged = ls.stagedAudio != null,
                appId = appId,
                notice = noticeText,
            )
        }
    val buildInput =
        remember(meta, viewModel.isTelevision, moonlightChannels, screen, features, ls.localMuted, audioOutput, prefsInput, transientUi) {
            AudioStreamBuildInput(
                connectionId = meta.connectionId,
                isMoonlight = meta.isMoonlight,
                isTelevision = viewModel.isTelevision,
                moonlightSessionChannels = moonlightChannels,
                screen = screen,
                features = features,
                status = null,
                localMuted = ls.localMuted,
                audioOutput = audioOutput,
                prefs = prefsInput,
                uiState = transientUi,
            )
        }
    return remember(context, buildInput) { buildAudioStreamUi(context = context, input = buildInput) }
}

/** Isolated 2 Hz telemetry leaf keeping audio route/channel/strategy buttons at 0 Hz recomposition. */
@Composable
private fun PlayAudioHealthLeaf(viewModel: PlaySurfaceViewModel) {
    val context = LocalContext.current
    val meta by viewModel.sessionMeta.collectAsStateWithLifecycle()
    val screens by viewModel.deps.screenController.screens.state
        .collectAsStateWithLifecycle()
    val ls by viewModel.liveSettings.state.collectAsStateWithLifecycle()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(AUDIO_HEALTH_POLL_MS)
            tick++
        }
    }
    val screen = if (meta.isMoonlight) null else screens[meta.connectionId]
    val features = if (meta.isMoonlight) null else viewModel.deps.hostFeaturesStore.featuresFor(meta.connectionId)
    val status = remember(tick, screen, meta.isMoonlight) { viewModel.currentViewerStatus() }
    val health =
        remember(context, meta.isMoonlight, screen, features, status, ls.localMuted) {
            buildAudioHealthSnapshot(
                context = context,
                isMoonlight = meta.isMoonlight,
                moonlightSessionChannels = viewModel.currentMoonlightChannels(),
                screen = screen,
                features = features,
                status = status,
                localMuted = ls.localMuted,
            )
        }
    AudioLiveStateCard(health = health)
}

@Composable
private fun PlayMoveScreenPanelLeaf(
    viewModel: PlaySurfaceViewModel,
    callbacks: PlaySurfaceMultiStreamPanelCallbacks,
    onDismiss: () -> Unit,
) {
    val meta by viewModel.sessionMeta.collectAsStateWithLifecycle()
    val connectionId = meta.connectionId
    var targetsState by remember(connectionId) { mutableStateOf(CastTargetsPollState(searching = true)) }
    LaunchedEffect(connectionId) {
        targetsState = CastTargetsPollState(searching = true)
        viewModel.castTargetsFlow(connectionId).collect { answer ->
            targetsState = reduceCastTargetsPoll(targetsState, answer)
        }
    }
    val ui =
        remember(meta.pcName, targetsState) {
            PlayDestinationSheetUi(
                pcName = meta.pcName,
                currentChoice = PcDetailShowOnChoice.THIS_PHONE,
                searchingTvs = targetsState.searching,
                castBlocked = targetsState.castBlocked,
                targets =
                    targetsState.targets
                        .map { t ->
                            PlayDestinationCastUi(
                                id = t.id,
                                name = t.name,
                                model = t.model,
                                capabilityTier = t.capabilityTier,
                                nativeDish = t.nativeDish,
                                isSelected = false,
                            )
                        }.toDishList(),
            )
        }
    CompositionLocalProvider(LocalIsTelevision provides viewModel.isTelevision) {
        PlayDestinationSheet(
            ui = ui,
            onSelectOff = callbacks.onLeaveStream,
            onSelectThisDevice = onDismiss,
            onSelectCast = callbacks.onSelectCastTarget,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun PlayViewersRosterPanelLeaf(
    viewModel: PlaySurfaceViewModel,
    callbacks: PlaySurfaceMultiStreamPanelCallbacks,
    onDismiss: () -> Unit,
) {
    val meta by viewModel.sessionMeta.collectAsStateWithLifecycle()
    val screens by viewModel.deps.screenController.screens.state
        .collectAsStateWithLifecycle()
    val state = screens[meta.connectionId]?.state
    val multi = state?.multiStream
    val roster = state?.roster
    val ui =
        remember(meta.pcName, multi, roster) {
            StreamRosterUi(
                pcName = meta.pcName,
                isAdmin = multi?.isAdmin == true,
                panicMuted = multi?.panicMuted == true,
                members =
                    roster
                        .orEmpty()
                        .map { m ->
                            StreamRosterMemberUi(
                                streamId = m.streamId,
                                deviceName = m.deviceName,
                                displayName = m.displayName,
                                videoSummary = m.videoSummary,
                                inputMode = m.inputMode,
                                isSelf = m.isSelf,
                            )
                        }.toDishList(),
            )
        }
    CompositionLocalProvider(LocalIsTelevision provides viewModel.isTelevision) {
        StreamRosterSheet(
            ui = ui,
            onCyclePolicy = callbacks.onCycleRosterPolicy,
            onRemoveViewer = callbacks.onRemoveViewer,
            onTogglePanicMute = callbacks.onTogglePanicMute,
            onLeaveStream = callbacks.onLeaveStream,
            onDismiss = onDismiss,
        )
    }
}
