// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.classifyShellPlaceTransition
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.resolveCurrentSlotId

@Composable
internal fun SessionBarLeaf(
    sources: MainShellComposeSources,
    compact: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val playState by sources.play.state.collectAsStateWithLifecycle()
    val micState by sources.micIndicator.state.collectAsStateWithLifecycle(initialValue = MicIndicatorState.HIDDEN)
    val features by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val mainVm = sources.viewModels.main
    val connections by mainVm.connections.collectAsStateWithLifecycle()
    val canFloatTile = sources.viewModels.settings.canFloatTile
    val strings = remember(context) { sessionBarStringsFrom(context) }
    val sessionBar =
        remember(connections, features, micState, playState, strings, canFloatTile) {
            mapSessionBar(
                connections = connections,
                features = features,
                micState = micState,
                playState = playState,
                strings = strings,
                canFloatTile = canFloatTile,
            )
        }
    if (sessionBar.visible) {
        DishSessionBar(
            ui = sessionBar,
            micLiveLabel = stringResource(id = R.string.session_bar_mic_live),
            openMouseLabel = stringResource(id = R.string.dish_open_mouse),
            dimLabel = stringResource(id = R.string.session_bar_dim),
            floatLabel = stringResource(id = R.string.streaming_notification_float),
            backgroundLabel = stringResource(id = R.string.settings_leave_background),
            compact = compact,
            onOpenMouse = { onIntent(ShellIntent.OpenSessionMouse(it)) },
            onDimNow = { onIntent(ShellIntent.DimNow) },
            onFloatTile = { onIntent(ShellIntent.FloatTile) },
            onKeepInBackground = { onIntent(ShellIntent.KeepInBackground) },
            onToggleMicMute = { onIntent(ShellIntent.ToggleMicMute) },
        )
    }
}

@Composable
internal fun ShellPlaceRouter(
    place: DishPlace,
    listStateFor: (DishPlace) -> LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    navState: ShellNavigationState,
    sources: MainShellComposeSources,
    onIntent: (ShellIntent) -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    AnimatedContent(
        targetState = place,
        transitionSpec = {
            val enteringDetail =
                (targetState == DishPlace.CONTROLLERS && navState.selectedSlotId != null) ||
                    (targetState == DishPlace.CONNECTIONS && navState.selectedConnectionId != null)
            val direction =
                classifyShellPlaceTransition(
                    leavingHome = initialState == DishPlace.HOME,
                    enteringDetail = enteringDetail,
                )
            dishContentTransform(direction = direction, reduceMotion = reduceMotion)
        },
        label = "dish_shell_place",
    ) { targetPlace ->
        val listState = listStateFor(targetPlace)
        when (targetPlace) {
            DishPlace.HOME ->
                HomePlaceHost(
                    sources = sources,
                    listState = listState,
                    compactUpdateSlot = compactUpdateSlot,
                    onIntent = onIntent,
                )
            DishPlace.CONTROLLERS ->
                ControllersPlaceHost(
                    sources = sources,
                    navState = navState,
                    listState = listState,
                    compactUpdateSlot = compactUpdateSlot,
                    onIntent = onIntent,
                )
            DishPlace.CONNECTIONS ->
                ConnectionsPlaceHost(
                    sources = sources,
                    selectedConnectionId = navState.selectedConnectionId,
                    listState = listState,
                    compactUpdateSlot = compactUpdateSlot,
                    onIntent = onIntent,
                )
            DishPlace.SETTINGS ->
                SettingsPlaceHost(
                    settingsViewModel = sources.viewModels.settings,
                    listState = listState,
                    compactUpdateSlot = compactUpdateSlot,
                    onIntent = onIntent,
                )
        }
    }
}

@Composable
private fun HomePlaceHost(
    sources: MainShellComposeSources,
    listState: LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val mainUi by sources.viewModels.main.uiState
        .collectAsStateWithLifecycle()
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val blockers by sources.blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val networkBlocked = remember(blockers) { hasNetworkConnectivityBlocker(blockers) }
    val controllerCards =
        remember(context, mainUi) { controllerRowsFrom(mainUi).map { controllerCardUiFrom(context, it, selected = false) } }
    val controllerMenus = remember(context, mainUi) { buildControllerMenuMap(context, controllerRowsFrom(mainUi)) }
    val connectionCards = remember(context, connUi) { allPcCardsFrom(context, connUi, selectedId = null) }
    val connectionMenus = remember(context, connUi, connectionCards) { buildPcMenuMap(context, connectionCards.map { it.id }, connUi) }
    val showNoControllersEmpty = remember(mainUi) { showNoControllersEmptyFor(mainUi) }
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    val homeUi =
        remember(
            controllerCards,
            connectionCards,
            showNoControllersEmpty,
            fgDiscovery,
            manualScanning,
            needsLocalNetwork,
            deniedLocalNetwork,
            networkBlocked,
        ) {
            HomeScreenUi(
                controllers = controllerCards,
                connections = connectionCards,
                showNoControllersEmpty = showNoControllersEmpty,
                scanningConnections = fgDiscovery && !needsLocalNetwork,
                manualScanningConnections = manualScanning,
                localNetworkNeedsPermission = needsLocalNetwork,
                localNetworkDenied = deniedLocalNetwork,
                discoveryBlockedByNetwork = networkBlocked,
            )
        }
    HomeScreen(
        ui = homeUi,
        listState = listState,
        onIntent = { home -> onIntent(mapHomeIntent(home)) },
        headerAccessory = compactUpdateSlot,
        controllerMenuItemsFor = { controllerMenus[it].orEmpty() },
        connectionMenuItemsFor = { connectionMenus[it].orEmpty() },
    )
}

@Composable
private fun ControllersPlaceHost(
    sources: MainShellComposeSources,
    navState: ShellNavigationState,
    listState: LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val mainUi by sources.viewModels.main.uiState
        .collectAsStateWithLifecycle()
    val devices by sources.viewModels.detail.devices
        .collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val slotIds = remember(rows) { rows.mapTo(hashSetOf()) { it.slot.id } }
    val effectiveSlotId =
        remember(navState.selectedSlotId, navState.selectedControllerIdentity, devices, slotIds) {
            navState.selectedSlotId?.let { id ->
                navState.selectedControllerIdentity?.let { identity ->
                    resolveCurrentSlotId(identity, devices, slotIds)
                } ?: id
            }
        }
    LaunchedEffect(effectiveSlotId, navState.selectedSlotId) {
        syncSelectedSlotAndTwin(
            effectiveSlotId = effectiveSlotId,
            navSelectedSlotId = navState.selectedSlotId,
            controller = sources.controller,
            bindingViewModel = sources.viewModels.binding,
        )
    }
    val controllerCards =
        remember(context, rows, effectiveSlotId) {
            rows.map { controllerCardUiFrom(context, it, it.slot.id == effectiveSlotId) }
        }
    val controllerMenus = remember(context, rows) { buildControllerMenuMap(context, rows) }
    ControllersScreen(
        controllers = controllerCards,
        selectedSlotId = effectiveSlotId,
        showNoControllersEmpty = showNoControllersEmptyFor(mainUi),
        listState = listState,
        onSelectSlot = { onIntent(ShellIntent.SelectController(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ControllerPrimary(it)) },
        onSecondaryAction = { onIntent(ShellIntent.ControllerSecondary(it)) },
        onFixAction = { onIntent(ShellIntent.ControllerFix(it)) },
        onAddController = { onIntent(ShellIntent.AddController) },
        headerAccessory = compactUpdateSlot,
        menuItemsFor = { controllerMenus[it].orEmpty() },
        onCardMenuAction = { slotId, actionId -> onIntent(ShellIntent.ControllerContextMenu(slotId, actionId)) },
        detailPane = { showBack, animatedSlotId ->
            ControllersDetailPane(
                sources = sources,
                rows = rows,
                effectiveSlotId = animatedSlotId,
                showingRemapForSlotId = navState.showingRemapForSlotId,
                showBack = showBack,
                onIntent = onIntent,
            )
        },
    )
}

@Composable
private fun ControllersDetailPane(
    sources: MainShellComposeSources,
    rows: List<ControllerRow>,
    effectiveSlotId: String?,
    showingRemapForSlotId: String?,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    if (effectiveSlotId == null) {
        EmptyDetailPane()
        return
    }
    val context = LocalContext.current
    val vms = sources.viewModels
    val detailStores = collectDetailStoreSnapshot(vms.detail)
    val configState by vms.binding.ui.collectAsStateWithLifecycle()
    val applyState by vms.binding.applyState.collectAsStateWithLifecycle()
    val connUi by vms.connections.ui.collectAsStateWithLifecycle()
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    val detailRow =
        remember(rows, effectiveSlotId) {
            rows.firstOrNull { it.slot.id == effectiveSlotId }?.copy(inputRates = null, screenPeakHz = 0)
        }
    val detailUi =
        remember(context, detailRow, detailStores, vms.detail, vms.binding, configState, applyState, hostMeta) {
            buildUnifiedControllerDetailUi(context, detailRow, vms.detail, vms.binding, configState, applyState, hostMeta)
        }
    when {
        showingRemapForSlotId != null && detailUi != null ->
            ButtonRemapScreen(
                controllerName = detailUi.name,
                overrides = detailStores.remaps[showingRemapForSlotId].orEmpty(),
                onSetMapping = { src, dst -> onIntent(ShellIntent.SetRemap(showingRemapForSlotId, src, dst)) },
                onResetAll = { onIntent(ShellIntent.ResetRemaps(showingRemapForSlotId)) },
                onBack = { onIntent(ShellIntent.CloseRemap) },
            )
        detailUi != null ->
            ControllerDetailScreen(
                ui = detailUi,
                showBackButton = showBack,
                onBack = { onIntent(ShellIntent.SelectController(null)) },
                onIntent = { onIntent(ShellIntent.Detail(detailUi.slotId, it)) },
            )
        else -> EmptyDetailPane()
    }
}

@Composable
private fun ConnectionsPlaceHost(
    sources: MainShellComposeSources,
    selectedConnectionId: String?,
    listState: LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    val blockers by sources.blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val partitionedCards =
        remember(context, connUi, selectedConnectionId) {
            partitionedPcCardsFrom(context, connUi, selectedConnectionId)
        }
    val connectionMenus =
        remember(context, connUi, partitionedCards) {
            val ids = partitionedCards.paired.map { it.id } + partitionedCards.found.map { it.id }
            buildPcMenuMap(context, ids, connUi)
        }
    val canPinShortcut = remember(context) { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    ConnectionsScreen(
        ui =
            ConnectionsScreenUi(
                pairedCards = partitionedCards.paired,
                foundCards = partitionedCards.found,
                blockers = blockers,
                scanning = fgDiscovery || manualScanning,
                manualScanning = manualScanning,
                localNetworkNeedsPermission = needsLocalNetwork,
                localNetworkDenied = deniedLocalNetwork,
                selectedConnectionId = selectedConnectionId,
            ),
        listState = listState,
        onScan = { onIntent(ShellIntent.ScanConnections) },
        onAddByAddress = { onIntent(ShellIntent.OpenAddAddressSheet) },
        onAddBluetooth = { onIntent(ShellIntent.AddBluetoothHost) },
        onGetSatellite = { onIntent(ShellIntent.OpenGetSatellite) },
        onGrantLocalNetwork = { onIntent(ShellIntent.RequestLocalNetworkPermission) },
        onOpenLocalNetworkSettings = { onIntent(ShellIntent.OpenAppSettings) },
        onBlockerAction = { onIntent(ShellIntent.BlockerAction(it)) },
        onSelectConnection = { onIntent(ShellIntent.SelectConnection(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ConnectionPrimary(it)) },
        onSecondaryAction = { onIntent(ShellIntent.ConnectionSecondary(it)) },
        headerAccessory = compactUpdateSlot,
        menuItemsFor = { connectionMenus[it].orEmpty() },
        onCardMenuAction = { connectionId, actionId -> onIntent(ShellIntent.PcContextMenu(connectionId, actionId)) },
        detailPane = { showBack, animatedConnectionId ->
            ConnectionsDetailPaneLeaf(
                connUi = connUi,
                animatedConnectionId = animatedConnectionId,
                canPinShortcut = canPinShortcut,
                showBack = showBack,
                onIntent = onIntent,
            )
        },
    )
}

@Composable
private fun ConnectionsDetailPaneLeaf(
    connUi: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val selectedPcDetail =
        remember(context, connUi, animatedConnectionId, canPinShortcut) {
            animatedConnectionId?.let { pcDetailUiFor(context, connUi, it, canPinShortcut = canPinShortcut) }
        }
    if (selectedPcDetail == null) {
        EmptyDetailPane()
    } else {
        PcDetailScreen(
            ui = selectedPcDetail,
            showBackButton = showBack,
            onBack = { onIntent(ShellIntent.SelectConnection(null)) },
            onIntent = { onIntent(ShellIntent.PcDetail(selectedPcDetail.id, it)) },
        )
    }
}

@Composable
private fun SettingsPlaceHost(
    settingsViewModel: DishSettingsViewModel,
    listState: LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    val settingsUi by settingsViewModel.ui.collectAsStateWithLifecycle()
    SettingsScreen(
        ui = settingsUi,
        listState = listState,
        onIntent = { onIntent(ShellIntent.Settings(it)) },
        headerAccessory = compactUpdateSlot,
    )
}

@Immutable
private data class DetailStoreSnapshot(
    val deadzones: Map<String, StickDeadzones>,
    val globals: GlobalFeatureSettings,
    val motion: Map<String, Boolean>,
    val rumble: Map<String, Boolean>,
    val mic: Map<String, Boolean>,
    val speaker: Map<String, Boolean>,
    val trackpad: Map<String, TrackpadPick>,
    val remaps: Map<String, Map<RemapButton, RemapButton>>,
)

@Composable
private fun collectDetailStoreSnapshot(detailViewModel: ControllerDetailViewModel): DetailStoreSnapshot {
    val deadzones by detailViewModel.deadzoneMap.collectAsStateWithLifecycle()
    val globals by detailViewModel.globalFeatures.collectAsStateWithLifecycle()
    val motion by detailViewModel.motionState.collectAsStateWithLifecycle()
    val rumble by detailViewModel.rumbleState.collectAsStateWithLifecycle()
    val mic by detailViewModel.micState.collectAsStateWithLifecycle()
    val speaker by detailViewModel.speakerState.collectAsStateWithLifecycle()
    val trackpad by detailViewModel.trackpadState.collectAsStateWithLifecycle()
    val remaps by detailViewModel.remapMap.collectAsStateWithLifecycle()
    return remember(deadzones, globals, motion, rumble, mic, speaker, trackpad, remaps) {
        DetailStoreSnapshot(deadzones, globals, motion, rumble, mic, speaker, trackpad, remaps)
    }
}

private fun syncSelectedSlotAndTwin(
    effectiveSlotId: String?,
    navSelectedSlotId: String?,
    controller: MainShellController,
    bindingViewModel: ConfigureBindingsViewModel,
) {
    if (effectiveSlotId == null) return
    bindingViewModel.loadOrFollow(effectiveSlotId)
    if (effectiveSlotId != navSelectedSlotId) {
        controller.reconcileTwinSlot(effectiveSlotId)
    }
}
