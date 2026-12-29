// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.repository.RememberedScreenApp
import com.tinkernorth.dish.repository.toScreenApp
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.emptyDishList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PlayPendingReconcilerLeaf(sources: MainShellComposeSources) {
    val playSession = sources.controller.playSession ?: return
    val screenController = sources.controller.screenController ?: return
    val hasPendingFlow =
        remember(playSession) {
            playSession.state
                .map { it.pendingPlays.isNotEmpty() }
                .distinctUntilChanged()
        }
    val initialHasPending =
        remember(playSession) {
            playSession.state.value.pendingPlays
                .isNotEmpty()
        }
    val hasPending by hasPendingFlow.collectAsStateWithLifecycle(initialValue = initialHasPending)
    LaunchedEffect(hasPending, playSession, screenController) {
        if (!hasPending) return@LaunchedEffect
        reconcilePendingPlaysStream(sources, playSession, screenController)
    }
}

@Composable
internal fun rememberHomePlayCards(
    context: Context,
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    hostFeatures: Map<String, HostFeatureSet>,
): DishList<DishPlayCardUi> {
    val screenController = sources.controller.screenController
    val playSession = sources.controller.playSession
    val screensFlow = remember(screenController) { screenController?.screens?.state ?: MutableStateFlow(emptyMap()) }
    val grantsFlow = remember(screenController) { screenController?.rememberedGrants ?: MutableStateFlow(emptyMap()) }
    val appsFlow = remember(screenController) { screenController?.rememberedApps ?: MutableStateFlow(emptyMap()) }
    val sessionFlow = remember(playSession) { playSession?.state ?: MutableStateFlow(PlaySessionUiState()) }
    val pcScreens by screensFlow.collectAsStateWithLifecycle()
    val rememberedGrants by grantsFlow.collectAsStateWithLifecycle()
    val rememberedApps by appsFlow.collectAsStateWithLifecycle()
    val playSessionState by sessionFlow.collectAsStateWithLifecycle()
    val isTelevision = sources.controller.deps.isTelevision
    val playCards =
        remember(context, connUi, pcScreens, hostFeatures, rememberedGrants, rememberedApps, playSessionState, playSession, isTelevision) {
            buildHomePlayCards(
                context = context,
                connUi = connUi,
                pcScreens = pcScreens,
                hostFeatures = hostFeatures,
                rememberedGrants = rememberedGrants,
                rememberedApps = rememberedApps,
                playSessionState = playSessionState,
                playSession = playSession,
                isTelevision = isTelevision,
            )
        }
    val visiblePlayIds = remember(playCards) { playCards.mapTo(hashSetOf()) { it.id } }
    LaunchedEffect(visiblePlayIds, playSession) {
        playSession?.notePlayCardsVisible(visiblePlayIds)
    }
    return playCards
}

@Composable
internal fun rememberScrollToScreenAndSoundToken(controller: MainShellController): Int {
    val token by controller.scrollToScreenAndSoundToken.collectAsStateWithLifecycle()
    return token
}

@Composable
internal fun rememberResolvePlayMenu(
    context: Context,
    sources: MainShellComposeSources,
): (String) -> DishList<DishCardMenuItem> =
    remember(context, sources.viewModels.connections, sources.controller, sources.hostFeatures) {
        { connectionId: String ->
            if (sources.controller.deps.isTelevision) {
                emptyDishList()
            } else {
                val row = knownSatelliteRowForPlay(connectionId, sources.viewModels.connections.ui.value)
                if (row == null) {
                    emptyDishList()
                } else {
                    val sc = sources.controller.screenController
                    val ps = sources.controller.playSession
                    val savedApps = sc?.rememberedApps?.value?.get(connectionId)
                    val pendingPlays = ps?.state?.value?.pendingPlays
                    val input =
                        playCardInputFor(
                            row = row,
                            screen = sc?.screens?.screenOf(connectionId),
                            hostFeatures = sources.hostFeatures.state.value[connectionId],
                            rememberedApps = savedApps?.apps?.map(RememberedScreenApp::toScreenApp).orEmpty(),
                            localPictureEnding = ps?.activeLocalEndingFor(connectionId),
                            pendingTilePlay = pendingPlays?.containsKey(connectionId) == true,
                        )
                    resolvePlayCardMenuItems(context, playCardFactsFor(input))
                }
            }
        }
    }

@Composable
internal fun ConnectionsDetailPaneWithScreenLeaf(
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    scrollToScreenAndSoundToken: Int,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val isTv = sources.controller.deps.isTelevision
    val initialPairing = remember(sources.controller) { sources.controller.state.value.activePairing }
    val activePairing by remember(sources.controller) { sources.controller.activePairing }
        .collectAsStateWithLifecycle(initialValue = initialPairing)
    val detailInput = rememberPcScreenAndSoundInput(sources, connUi, animatedConnectionId, scrollToScreenAndSoundToken)
    val qualitySummary = rememberPcQualitySummary(context, animatedConnectionId)
    val macAvailable =
        remember(animatedConnectionId, sources.viewModels.connections) {
            animatedConnectionId != null && sources.viewModels.connections.rememberedMacFor(animatedConnectionId) != null
        }
    val selectedPcDetail =
        remember(context, connUi, animatedConnectionId, canPinShortcut, isTv, detailInput, activePairing, qualitySummary, macAvailable) {
            assembleSelectedPcDetailUi(
                context = context,
                connUi = connUi,
                connectionId = animatedConnectionId,
                canPinShortcut = canPinShortcut,
                isTv = isTv,
                detailInput = detailInput,
                activePairing = activePairing,
                qualitySummary = qualitySummary,
                macAvailable = macAvailable,
            )
        }
    if (selectedPcDetail == null) {
        EmptyDetailPane(backEnabled = showBack, onBack = { onIntent(ShellIntent.SelectConnection(null)) })
    } else {
        PcDetailScreen(
            ui = selectedPcDetail,
            showBackButton = showBack,
            onBack = { onIntent(ShellIntent.SelectConnection(null)) },
            onIntent = { onIntent(ShellIntent.PcDetail(selectedPcDetail.id, it)) },
            liveTelemetryCard = {
                PcLiveTelemetryCardLeaf(connectionId = selectedPcDetail.id, connections = sources.viewModels.connections)
            },
        )
    }
}

@Composable
private fun rememberPcQualitySummary(
    context: Context,
    connectionId: String?,
): String? {
    val streamDeps = LocalMainShellStreamDeps.current
    val perPcMap =
        streamDeps
            ?.streamSettings
            ?.perPcOverrides
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    val panel =
        streamDeps
            ?.streamSettings
            ?.panelState
            ?.collectAsStateWithLifecycle()
            ?.value
    return remember(context, connectionId, perPcMap, panel) {
        if (connectionId == null || panel == null) {
            null
        } else {
            formatPcStreamQualitySummary(context, perPcMap[connectionId], formatAutoDisplaySummary(context, panel))
        }
    }
}

private fun assembleSelectedPcDetailUi(
    context: Context,
    connUi: ConnectionsUiState,
    connectionId: String?,
    canPinShortcut: Boolean,
    isTv: Boolean,
    detailInput: PcScreenAndSoundInput?,
    activePairing: ActivePairingState?,
    qualitySummary: String?,
    macAvailable: Boolean,
): PcDetailUi? {
    val base = connectionId?.let { pcDetailUiForPlatform(context, connUi, it, canPinShortcut = canPinShortcut, isTelevision = isTv) }
    val withScreen = if (base != null && detailInput != null) base.withScreenAndSound(context, detailInput) else base
    val isOfflineSat = detailInput != null && base?.canDisconnect != true
    val isOnlineSat = detailInput?.screen?.grant?.granted == true && base?.canDisconnect == true
    return withScreen
        ?.withActivePairingPin(activePairing)
        ?.let { detail ->
            detail.copy(
                streamQualitySummary = qualitySummary ?: detail.streamQualitySummary,
                canWakePc = isOfflineSat && macAvailable,
                canSleepPc = isOnlineSat,
            )
        }
}

@Composable
private fun rememberPcScreenAndSoundInput(
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    animatedConnectionId: String?,
    scrollToScreenAndSoundToken: Int,
): PcScreenAndSoundInput? {
    val screenController = sources.controller.screenController ?: return null
    val playSession = sources.controller.playSession ?: return null
    val pcScreens by screenController.screens.state.collectAsStateWithLifecycle()
    val rememberedApps by screenController.rememberedApps.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val playState by playSession.state.collectAsStateWithLifecycle()
    val showOnPickerOpen = animatedConnectionId != null && playState.showOnPickerConnectionId == animatedConnectionId
    val (searchingTvs, castTargets) = rememberCastTargetsWhilePickerOpen(screenController, animatedConnectionId, showOnPickerOpen)
    val pictureHere = animatedConnectionId != null && pcScreens[animatedConnectionId]?.viewing?.picture != null
    val viewerStatus = rememberViewerStatusWhilePictureHere(screenController, animatedConnectionId, pictureHere)
    val satRow = remember(connUi, animatedConnectionId) { knownSatelliteRowForPlay(animatedConnectionId, connUi) }
    val isTv = sources.controller.deps.isTelevision
    return remember(
        satRow,
        pcScreens,
        hostFeatures,
        rememberedApps,
        playState,
        showOnPickerOpen,
        searchingTvs,
        castTargets,
        viewerStatus,
        scrollToScreenAndSoundToken,
        isTv,
    ) {
        satRow?.let { row ->
            val id = row.summary.id
            PcScreenAndSoundInput(
                row = row,
                screen = pcScreens[id],
                hostFeatures = hostFeatures[id],
                rememberedApps = rememberedApps[id]?.apps?.map(RememberedScreenApp::toScreenApp).orEmpty(),
                localPictureEnding = playSession.activeLocalEndingFor(id),
                pendingTilePlay = id in playState.pendingPlays,
                showOnPickerOpen = showOnPickerOpen,
                searchingTvs = searchingTvs,
                castTargets = castTargets,
                removedCastTargetIds = playState.removedCastTargets[id].orEmpty(),
                viewerStatus = viewerStatus,
                scrollToScreenAndSoundToken = scrollToScreenAndSoundToken,
                isTelevision = isTv,
            )
        }
    }
}

@Composable
private fun rememberCastTargetsWhilePickerOpen(
    screenController: ScreenController,
    connectionId: String?,
    pickerOpen: Boolean,
): Pair<Boolean, List<CastTarget>> {
    var searching by remember(connectionId, pickerOpen) { mutableStateOf(pickerOpen) }
    var targets by remember(connectionId, pickerOpen) { mutableStateOf<List<CastTarget>>(emptyList()) }
    LaunchedEffect(connectionId, pickerOpen, screenController) {
        if (!pickerOpen || connectionId == null) return@LaunchedEffect
        searching = true
        collectCastTargets(screenController, connectionId) { next ->
            searching = false
            if (next != null) targets = next
        }
    }
    return searching to targets
}

@Composable
private fun rememberViewerStatusWhilePictureHere(
    screenController: ScreenController,
    connectionId: String?,
    pictureHere: Boolean,
): ViewerStatus? {
    var status by remember(connectionId, pictureHere) {
        mutableStateOf(if (connectionId != null && pictureHere) screenController.viewerStatus(connectionId) else null)
    }
    LaunchedEffect(connectionId, pictureHere, screenController) {
        if (!pictureHere || connectionId == null) {
            status = null
            return@LaunchedEffect
        }
        while (true) {
            status = screenController.viewerStatus(connectionId)
            delay(PICTURE_FIGURES_REFRESH_MS)
        }
    }
    return status
}

private const val PICTURE_FIGURES_REFRESH_MS = 1_000L
