// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay

internal class MainShellViewModels(
    val main: MainViewModel,
    val connections: ConnectionsViewModel,
    val detail: ControllerDetailViewModel,
    val settings: DishSettingsViewModel,
)

internal class MainShellComposeSources(
    val viewModels: MainShellViewModels,
    val controller: MainShellController,
    val play: PlayComposer,
    val micIndicator: MicIndicatorCoordinator,
    val hostFeatures: SatelliteHostFeaturesStore,
    val updateNotices: UpdateNotices,
    val snackbarHostState: SnackbarHostState,
)

@Composable
internal fun MainShellComposeRoot(
    sources: MainShellComposeSources,
    onFirstStateRendered: () -> Unit,
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val mainUi by vms.main.uiState.collectAsStateWithLifecycle()
    val connUi by vms.connections.ui.collectAsStateWithLifecycle()
    val settingsUi by vms.settings.ui.collectAsStateWithLifecycle()
    val navState by sources.controller.state.collectAsStateWithLifecycle()
    val playState by sources.play.state.collectAsStateWithLifecycle()
    val micState by sources.micIndicator.state.collectAsStateWithLifecycle(initialValue = MicIndicatorState.HIDDEN)
    val features by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val updateStatus by sources.updateNotices.status.collectAsStateWithLifecycle()
    val remaps = collectDetailStoreRevisions(sources.viewModels.detail)

    LaunchedEffect(Unit) { onFirstStateRendered() }
    LaunchedEffect(connUi) { sources.controller.dismissPairingIfConnected(connUi) }
    PairingCountdownTicker(
        active = navState.activePairing?.awaitingApproval == true,
        onTick = sources.controller::tickPairingCountdown,
    )

    val updateChip =
        if (navState.updateChipDismissed) {
            null
        } else {
            mapUpdateChipUi(context, sources.updateNotices.supported, updateStatus)
        }
    val shellUi =
        buildShellUi(
            context = context,
            detailViewModel = sources.viewModels.detail,
            snapshot =
                ShellComposeSnapshot(
                    mainUi = mainUi,
                    connUi = connUi,
                    settingsUi = settingsUi,
                    navState = navState,
                    remaps = remaps,
                    features = features,
                    micState = micState,
                    playState = playState,
                    updateChip = updateChip,
                ),
        )

    DishTheme(darkTheme = resolveDarkTheme(settingsUi.themeMode)) {
        DishMainShell(
            ui = shellUi,
            snackbarHostState = sources.snackbarHostState,
            onIntent = { intent -> sources.controller.handle(intent, mainUi, connUi) },
        )
    }
}

@Composable
private fun collectDetailStoreRevisions(detailViewModel: ControllerDetailViewModel): Map<String, Map<RemapButton, RemapButton>> {
    val deadzones by detailViewModel.deadzoneMap.collectAsStateWithLifecycle()
    val globals by detailViewModel.globalFeatures.collectAsStateWithLifecycle()
    val motion by detailViewModel.motionState.collectAsStateWithLifecycle()
    val rumble by detailViewModel.rumbleState.collectAsStateWithLifecycle()
    val mic by detailViewModel.micState.collectAsStateWithLifecycle()
    val speaker by detailViewModel.speakerState.collectAsStateWithLifecycle()
    val trackpad by detailViewModel.trackpadState.collectAsStateWithLifecycle()
    val remaps by detailViewModel.remapMap.collectAsStateWithLifecycle()
    // Reading each state ensures Compose subscribes this scope to every per-controller toggle store.
    val observed = deadzones.size + motion.size + rumble.size + mic.size + speaker.size + trackpad.size
    return remaps.takeUnless { observed < 0 && globals.lightBarMode.wireKey.isEmpty() }.orEmpty()
}

@Composable
private fun PairingCountdownTicker(
    active: Boolean,
    onTick: () -> Unit,
) {
    LaunchedEffect(active) {
        while (active) {
            delay(PAIRING_TICK_MS)
            onTick()
        }
    }
}

@Composable
internal fun resolveDarkTheme(mode: ThemeMode): Boolean =
    when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

private class ShellComposeSnapshot(
    val mainUi: MainUiState,
    val connUi: ConnectionsUiState,
    val settingsUi: SettingsScreenUi,
    val navState: ShellNavigationState,
    val remaps: Map<String, Map<RemapButton, RemapButton>>,
    val features: Map<String, HostFeatureSet>,
    val micState: MicIndicatorState,
    val playState: PlayState,
    val updateChip: DishUpdateChipUi?,
)

private fun buildShellUi(
    context: Context,
    detailViewModel: ControllerDetailViewModel,
    snapshot: ShellComposeSnapshot,
): DishMainShellUi {
    val navState = snapshot.navState
    val rows = controllerRowsFrom(snapshot.mainUi)
    val controllerCards = rows.map { controllerCardUiFrom(context, it, it.slot.id == navState.selectedSlotId) }
    val selectedRow = navState.selectedSlotId?.let { id -> rows.firstOrNull { it.slot.id == id } }
    val selectedDetail = selectedRow?.let(detailViewModel::detailFor)
    val pcCards = allPcCardsFrom(context, snapshot.connUi, navState.selectedConnectionId)
    val selectedPcDetail = navState.selectedConnectionId?.let { pcDetailUiFor(context, snapshot.connUi, it) }
    val sessionBar =
        mapSessionBar(
            connections = snapshot.mainUi.connections,
            features = snapshot.features,
            micState = snapshot.micState,
            playState = snapshot.playState,
            strings = sessionBarStringsFrom(context),
            canFloatTile = snapshot.settingsUi.canFloatTile,
        )
    return DishMainShellUi(
        place = navState.place,
        sessionBar = sessionBar,
        updateChip = snapshot.updateChip,
        controllers = controllerCards,
        showNoControllersEmpty = showNoControllersEmptyFor(snapshot.mainUi),
        selectedSlotId = navState.selectedSlotId,
        selectedControllerDetail = selectedDetail,
        showingRemapForSlotId = navState.showingRemapForSlotId,
        remapOverrides = navState.showingRemapForSlotId?.let { snapshot.remaps[it] }.orEmpty(),
        connections = pcCards,
        connectionBlockers = emptyList(),
        scanningConnections = snapshot.connUi.scanning || snapshot.connUi.moonlightScanning,
        selectedConnectionId = navState.selectedConnectionId,
        selectedPcDetail = selectedPcDetail,
        settings = snapshot.settingsUi,
        pairingSheet = pairingUiFor(navState.activePairing, snapshot.settingsUi.deviceName),
        showAddAddressSheet = navState.showAddAddressSheet,
    )
}

private fun pairingUiFor(
    active: ActivePairingState?,
    deviceName: String,
): PairingSheetUi? =
    active?.let {
        PairingSheetUi(
            pcName = it.server.name,
            clientPin = it.clientPin,
            deviceName = deviceName,
            pathBRemainingSec = it.remainingSec,
            awaitingApproval = it.awaitingApproval,
            submittingPin = it.submittingPin,
            wrongPinCount = it.wrongPinCount,
            errorMessage = it.errorMessage,
        )
    }

private const val PAIRING_TICK_MS = 1_000L
