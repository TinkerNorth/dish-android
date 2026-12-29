// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.activeLocalEndingFor
import com.tinkernorth.dish.composer.shouldShowPlayCardFor
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenApp
import com.tinkernorth.dish.repository.RememberedScreenApps
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.toScreenApp
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.holdsPairing
import kotlinx.coroutines.flow.combine

internal suspend fun reconcilePendingPlaysStream(
    sources: MainShellComposeSources,
    playSheets: PlaySheetsViewModel,
    screenController: ScreenController,
) {
    combine(
        sources.viewModels.connections.ui,
        screenController.screens.state,
        sources.hostFeatures.state,
        ::Triple,
    ).collect { (connUi, screens, features) ->
        reconcilePendingPlaysSnapshot(sources.controller, playSheets, connUi, screens, features)
    }
}

private fun reconcilePendingPlaysSnapshot(
    controller: MainShellController,
    playSheets: PlaySheetsViewModel,
    connUi: ConnectionsUiState,
    screens: Map<String, PcScreen>,
    features: Map<String, HostFeatureSet>,
) {
    val linkStates =
        connUi.satelliteRows
            .filterIsInstance<SatelliteRow.Known>()
            .associate { it.summary.id to playCardLinkStateFor(it) }
    playSheets.reconcilePendingPlays(
        linkStates = linkStates,
        screens = screens,
        hostFeatures = features,
        bindContextFor = { id -> controller.buildPlayAutoBindContext(id, connUi) },
    )
}

internal suspend fun collectCastTargets(
    screenController: ScreenController,
    connectionId: String,
    onResult: (List<CastTarget>?) -> Unit,
) {
    screenController.castTargets(connectionId).collect { answer ->
        onResult((answer as? ScreenAnswer.Ok)?.value?.targets)
    }
}

internal fun homeScreenUiFor(
    playCards: DishList<DishPlayCardUi>,
    bindings: DishList<DishBindingCardUi>,
    controllers: DishList<DishControllerCardUi>,
    connections: DishList<DishPcCardUi>,
    connUi: ConnectionsUiState,
    needsLocalNetwork: Boolean,
    deniedLocalNetwork: Boolean,
    networkBlocked: Boolean,
): HomeScreenUi =
    HomeScreenUi(
        playCards = playCards,
        bindings = bindings,
        controllers = controllers,
        connections = connections,
        manualScanningConnections = connUi.scanning || connUi.moonlightScanning,
        localNetworkNeedsPermission = needsLocalNetwork,
        localNetworkDenied = deniedLocalNetwork,
        discoveryBlockedByNetwork = networkBlocked,
    )

internal fun buildHomePlayCards(
    context: Context,
    connUi: ConnectionsUiState,
    pcScreens: Map<String, PcScreen>,
    hostFeatures: Map<String, HostFeatureSet>,
    rememberedGrants: Map<String, RememberedScreenGrant>,
    rememberedApps: Map<String, RememberedScreenApps>,
    playSessionState: PlaySessionUiState,
    isTelevision: Boolean = false,
): DishList<DishPlayCardUi> {
    val satRows = connUi.satelliteRows.filterIsInstance<SatelliteRow.Known>()
    val moonRows = connUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().filter { it.trust.holdsPairing() }
    if (satRows.isEmpty() && moonRows.isEmpty()) return emptyDishList()
    val satCards =
        satRows.mapNotNull { row ->
            val id = row.summary.id
            val screen = pcScreens[id]
            val visible =
                if (isTelevision) {
                    row.summary.live != LinkState.Found
                } else {
                    shouldShowPlayCardFor(
                        liveGrant = screen?.grant,
                        rememberedGrant = rememberedGrants[id],
                        shownInThisRun = id in playSessionState.shownInRun,
                    )
                }
            if (!visible) return@mapNotNull null
            playCardUiFor(
                context = context,
                row = row,
                screen = screen,
                hostFeatures = hostFeatures[id],
                rememberedApps = rememberedApps[id]?.apps?.map(RememberedScreenApp::toScreenApp).orEmpty(),
                localPictureEnding = activeLocalEndingFor(playSessionState.localEndings, id),
                pendingTilePlay = id in playSessionState.pendingPlays,
                isTelevision = isTelevision,
            )
        }
    val moonCards =
        moonRows.map { row ->
            moonlightPlayCardUiFor(
                context = context,
                row = row,
                rememberedApps = rememberedApps[row.summary.id]?.apps?.map(RememberedScreenApp::toScreenApp).orEmpty(),
                isTelevision = isTelevision,
            )
        }
    return (satCards + moonCards).toDishList()
}

internal fun MainShellController.isShowingPictureHere(connectionId: String): Boolean =
    screenController
        ?.screens
        ?.screenOf(connectionId)
        ?.viewing
        ?.picture != null

internal fun MainShellController.openGamepadOrPlaySurface(
    connectionId: String,
    slotId: String,
) {
    if (isShowingPictureHere(connectionId)) {
        deps.nav.toPlaySurface(connectionId = connectionId, initialLayer = PlayLayer.GAMEPAD)
    } else {
        deps.nav.toGamepad(connectionId = connectionId, skin = deps.mainViewModel.gamepadSkinFor(slotId))
    }
}

internal fun MainShellController.openTouchpadOrPlaySurface(
    connectionId: String,
    slotId: String,
) {
    if (isShowingPictureHere(connectionId)) {
        deps.nav.toPlaySurface(connectionId = connectionId, initialLayer = PlayLayer.TOUCHPAD)
    } else {
        deps.nav.toTouchpad(connectionId = connectionId, slotId = slotId)
    }
}
