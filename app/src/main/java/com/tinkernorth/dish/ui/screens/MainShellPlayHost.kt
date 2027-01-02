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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.activeLocalEndingFor
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.toScreenApp
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.emptyDishList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PlayPendingReconcilerLeaf(sources: MainShellComposeSources) {
    val playSheets = sources.sessionVms.playSheets ?: return
    val screenController = sources.screenServices?.screenController ?: return
    val hasPendingFlow =
        remember(playSheets) {
            playSheets.state
                .map { it.pendingPlays.isNotEmpty() }
                .distinctUntilChanged()
        }
    val initialHasPending =
        remember(playSheets) {
            playSheets.state.value.pendingPlays
                .isNotEmpty()
        }
    val hasPending by hasPendingFlow.collectAsStateWithLifecycle(initialValue = initialHasPending)
    LaunchedEffect(hasPending, playSheets, screenController) {
        if (!hasPending) return@LaunchedEffect
        reconcilePendingPlaysStream(sources, playSheets)
    }
}

@Composable
internal fun rememberHomePlayCards(
    context: Context,
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    hostFeatures: Map<String, HostFeatureSet>,
): DishList<DishPlayCardUi> {
    val screenController = sources.screenServices?.screenController
    val playSheets = sources.sessionVms.playSheets
    val screensFlow = remember(screenController) { screenController?.screens?.state ?: MutableStateFlow(emptyMap()) }
    val grantsFlow = remember(screenController) { screenController?.rememberedGrants ?: MutableStateFlow(emptyMap()) }
    val appsFlow = remember(screenController) { screenController?.rememberedApps ?: MutableStateFlow(emptyMap()) }
    val sessionFlow = remember(playSheets) { playSheets?.state ?: MutableStateFlow(PlaySessionUiState()) }
    val pcScreens by screensFlow.collectAsStateWithLifecycle()
    val rememberedGrants by grantsFlow.collectAsStateWithLifecycle()
    val rememberedApps by appsFlow.collectAsStateWithLifecycle()
    val playSessionState by sessionFlow.collectAsStateWithLifecycle()
    val isTelevision = sources.hostServices.isTelevision
    val playCards =
        remember(context, connUi, pcScreens, hostFeatures, rememberedGrants, rememberedApps, playSessionState, isTelevision) {
            buildHomePlayCards(
                context = context,
                connUi = connUi,
                pcScreens = pcScreens,
                hostFeatures = hostFeatures,
                rememberedGrants = rememberedGrants,
                rememberedApps = rememberedApps,
                playSessionState = playSessionState,
                isTelevision = isTelevision,
            )
        }
    val visiblePlayIds = remember(playCards) { playCards.mapTo(hashSetOf()) { it.id } }
    LaunchedEffect(visiblePlayIds, playSheets) {
        playSheets?.notePlayCardsVisible(visiblePlayIds)
    }
    return playCards
}

@Composable
internal fun rememberScrollToScreenAndSoundToken(nav: MainShellNavigationViewModel): Int {
    val token by nav.scrollToScreenAndSoundToken.collectAsStateWithLifecycle()
    return token
}

@Composable
internal fun rememberResolvePlayMenu(
    context: Context,
    sources: MainShellComposeSources,
): (String) -> DishList<DishCardMenuItem> =
    remember(
        context,
        sources.viewModels.connections,
        sources.sessionVms,
        sources.hostServices,
        sources.screenServices,
        sources.hostFeatures,
    ) {
        { connectionId: String ->
            if (sources.hostServices.isTelevision) {
                emptyDishList()
            } else {
                val row = knownSatelliteRowForPlay(connectionId, sources.viewModels.connections.ui.value)
                if (row == null) {
                    emptyDishList()
                } else {
                    val sc = sources.screenServices?.screenController
                    val ps = sources.sessionVms.playSheets
                    val savedApps = sc?.rememberedApps?.value?.get(connectionId)
                    val playState = ps?.state?.value
                    val input =
                        playCardInputFor(
                            row = row,
                            screen = sc?.screens?.screenOf(connectionId),
                            hostFeatures = sources.hostFeatures.state.value[connectionId],
                            rememberedApps = savedApps?.apps?.map(RememberedScreenApp::toScreenApp).orEmpty(),
                            localPictureEnding = playState?.let { activeLocalEndingFor(it.localEndings, connectionId) },
                            pendingTilePlay = playState?.pendingPlays?.containsKey(connectionId) == true,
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
    val detailInput = rememberPcScreenAndSoundInput(sources, connUi, animatedConnectionId, scrollToScreenAndSoundToken)
    val selectedPcDetail =
        rememberSelectedPcDetailUi(
            sources = sources,
            connUi = connUi,
            animatedConnectionId = animatedConnectionId,
            canPinShortcut = canPinShortcut,
            detailInput = detailInput,
        )
    if (selectedPcDetail == null) {
        EmptyDetailPane(backEnabled = showBack, onBack = { onIntent(ShellIntent.SelectConnection(null)) })
    } else {
        val screenController = sources.screenServices?.screenController
        val pictureVideo = detailInput?.screen?.viewing?.picture
        val pictureHere =
            detailInput?.screen?.state?.video == com.tinkernorth.dish.core.model.ScreenPlace.Here &&
                pictureVideo != null
        PcDetailScreen(
            ui = selectedPcDetail,
            showBackButton = showBack,
            onBack = { onIntent(ShellIntent.SelectConnection(null)) },
            onIntent = { onIntent(ShellIntent.PcDetail(selectedPcDetail.id, it)) },
            liveTelemetryCard = {
                PcLiveTelemetryCardLeaf(connectionId = selectedPcDetail.id, connections = sources.viewModels.connections)
            },
            livePictureSection = {
                PcDetailLivePictureLeaf(
                    connectionId = selectedPcDetail.id,
                    activeHere = pictureHere && screenController != null,
                    streamVideo = pictureVideo,
                    viewerStatusProvider = { viewerStatusFor(sources, selectedPcDetail.id) },
                )
            },
        )
    }
}

@Composable
private fun rememberSelectedPcDetailUi(
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    detailInput: PcScreenAndSoundInput?,
): PcDetailUi? {
    val context = LocalContext.current
    val isTv = sources.hostServices.isTelevision
    val activePairing by sources.sessionVms.pairing.activePairing
        .collectAsStateWithLifecycle()
    val wakingIds =
        sources.sessionVms.playSheets
            ?.wakingConnectionIds
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    val isWaking = animatedConnectionId != null && animatedConnectionId in wakingIds
    val wakingLabel = stringResource(id = R.string.dish_waking_pc)
    val qualitySummary = rememberPcQualitySummary(context, animatedConnectionId)
    val macAvailable =
        remember(animatedConnectionId, sources.viewModels.connections) {
            animatedConnectionId != null && sources.viewModels.connections.rememberedMacFor(animatedConnectionId) != null
        }
    return remember(
        context,
        connUi,
        animatedConnectionId,
        canPinShortcut,
        isTv,
        detailInput,
        activePairing,
        qualitySummary,
        macAvailable,
        isWaking,
        wakingLabel,
    ) {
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
        )?.withWakeState(wakingLabel, isWaking)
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
    val screenController = sources.screenServices?.screenController ?: return null
    val playSheets = sources.sessionVms.playSheets ?: return null
    val pcScreens by screenController.screens.state.collectAsStateWithLifecycle()
    val rememberedApps by screenController.rememberedApps.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val playState by playSheets.state.collectAsStateWithLifecycle()
    val showOnPickerOpen = animatedConnectionId != null && playState.showOnPickerConnectionId == animatedConnectionId
    val (searchingTvs, castTargets) = rememberCastTargetsWhilePickerOpen(sources, animatedConnectionId, showOnPickerOpen)
    val satRow = remember(connUi, animatedConnectionId) { knownSatelliteRowForPlay(animatedConnectionId, connUi) }
    val isTv = sources.hostServices.isTelevision
    return remember(
        satRow,
        pcScreens,
        hostFeatures,
        rememberedApps,
        playState,
        showOnPickerOpen,
        searchingTvs,
        castTargets,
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
                localPictureEnding = activeLocalEndingFor(playState.localEndings, id),
                pendingTilePlay = id in playState.pendingPlays,
                showOnPickerOpen = showOnPickerOpen,
                searchingTvs = searchingTvs,
                castTargets = castTargets,
                removedCastTargetIds = playState.removedCastTargets[id].orEmpty(),
                scrollToScreenAndSoundToken = scrollToScreenAndSoundToken,
                isTelevision = isTv,
            )
        }
    }
}

@Composable
private fun rememberCastTargetsWhilePickerOpen(
    sources: MainShellComposeSources,
    connectionId: String?,
    pickerOpen: Boolean,
): Pair<Boolean, List<CastTarget>> {
    var searching by remember(connectionId, pickerOpen) { mutableStateOf(pickerOpen) }
    var targets by remember(connectionId, pickerOpen) { mutableStateOf<List<CastTarget>>(emptyList()) }
    LaunchedEffect(connectionId, pickerOpen, sources.screenServices) {
        if (!pickerOpen || connectionId == null) return@LaunchedEffect
        searching = true
        collectCastTargets(sources, connectionId) { next ->
            searching = false
            if (next != null) targets = next
        }
    }
    return searching to targets
}
