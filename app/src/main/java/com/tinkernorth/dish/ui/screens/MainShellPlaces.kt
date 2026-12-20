// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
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
    val micState by sources.micIndicator.state.collectAsStateWithLifecycle()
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
    DishRetainedTabHost(activePlace = place) { targetPlace ->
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
    val mainVm = sources.viewModels.main
    val connVm = sources.viewModels.connections
    val mainUi by mainVm.structuralUiState.collectAsStateWithLifecycle()
    val connUi by connVm.ui.collectAsStateWithLifecycle()
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val networkBlocked by sources.blockerFeed.isNetworkBlocked.collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val rowsById = remember(rows) { rows.associateBy { it.slot.id } }
    val controllerCards = remember(context, rows) { rows.map { controllerCardUiFrom(context, it, selected = false) } }
    val connectionCards = remember(context, connUi) { allPcCardsFrom(context, connUi, selectedId = null, includeLiveTelemetry = false) }
    val showNoControllersEmpty = remember(mainUi) { showNoControllersEmptyFor(mainUi) }
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    val homeUi =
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
    val resolveControllerMenu =
        remember(context, mainVm) {
            { slotId: String -> mainVm.rowFor(slotId)?.let { resolveControllerCardMenuItems(context, it) } ?: emptyDishList() }
        }
    val resolveConnectionMenu =
        remember(context, connVm) { { connectionId: String -> resolvePcCardMenuItems(context, connectionId, connVm.ui.value) } }
    HomeScreen(
        ui = homeUi,
        listState = listState,
        onIntent = { home -> onIntent(mapHomeIntent(home)) },
        headerAccessory = compactUpdateSlot,
        onResolveControllerMenuItems = resolveControllerMenu,
        onResolveConnectionMenuItems = resolveConnectionMenu,
        controllerBatteryBadge = { slotId -> ControllerBatteryLeaf(slotId = slotId, row = rowsById[slotId], main = mainVm) },
        controllerTelemetryFooter = { slotId -> ControllerRateLeaf(slotId = slotId, row = rowsById[slotId], main = mainVm) },
        connectionStatusSuffix = { connectionId -> PcStatusTelemetryLeaf(connectionId = connectionId, connections = connVm) },
        connectionSessionTelemetry = { card -> PcSessionTelemetryLeaf(card = card, connections = connVm) },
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
    val mainVm = sources.viewModels.main
    val mainUi by mainVm.structuralUiState.collectAsStateWithLifecycle()
    val devices by sources.viewModels.detail.devices
        .collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi).toDishList() }
    val rowsById = remember(rows) { rows.associateBy { it.slot.id } }
    val slotIds = remember(rows) { rows.mapTo(hashSetOf()) { it.slot.id } }
    val effectiveSlotId =
        remember(navState.selectedSlotId, navState.selectedControllerIdentity, devices, slotIds) {
            navState.selectedSlotId?.let { id ->
                navState.selectedControllerIdentity?.let { resolveCurrentSlotId(it, devices, slotIds) } ?: id
            }
        }
    val activeDevice = remember(effectiveSlotId, devices) { effectiveSlotId?.toIntOrNull()?.let(devices::get) }
    val activeWiredSwitch = remember(effectiveSlotId, rowsById) { rowsById[effectiveSlotId]?.pathCard?.wiredSwitchAvailable == true }
    LaunchedEffect(effectiveSlotId, navState.selectedSlotId, activeDevice, activeWiredSwitch) {
        syncSelectedSlotAndTwin(effectiveSlotId, navState.selectedSlotId, sources.controller, sources.viewModels.binding)
    }
    val controllerCards =
        remember(context, rows, effectiveSlotId) {
            rows.map { controllerCardUiFrom(context, it, it.slot.id == effectiveSlotId) }.toDishList()
        }
    val resolveControllerMenu =
        remember(context, mainVm) {
            { slotId: String -> mainVm.rowFor(slotId)?.let { resolveControllerCardMenuItems(context, it) } ?: emptyDishList() }
        }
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
        onResolveMenuItems = resolveControllerMenu,
        onCardMenuAction = { slotId, actionId -> onIntent(ShellIntent.ControllerContextMenu(slotId, actionId)) },
        batteryBadge = { slotId -> ControllerBatteryLeaf(slotId = slotId, row = rowsById[slotId], main = mainVm) },
        telemetryFooter = { slotId -> ControllerRateLeaf(slotId = slotId, row = rowsById[slotId], main = mainVm) },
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
    rows: DishList<ControllerRow>,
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
    val detailStores = collectSlotDetailStoreSnapshot(effectiveSlotId, vms.detail)
    val configState by vms.binding.ui.collectAsStateWithLifecycle()
    val applyState by vms.binding.applyState.collectAsStateWithLifecycle()
    val connUi by vms.connections.ui.collectAsStateWithLifecycle()
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    val detailRow =
        remember(rows, effectiveSlotId) {
            rows.firstOrNull { it.slot.id == effectiveSlotId }
        }
    val detailUi =
        remember(context, detailRow, detailStores, vms.detail, vms.binding, configState, applyState, hostMeta) {
            buildUnifiedControllerDetailUi(context, detailRow, vms.detail, vms.binding, configState, applyState, hostMeta)
        }
    when {
        showingRemapForSlotId != null && detailUi != null ->
            ButtonRemapScreen(
                controllerName = detailUi.name,
                overrides = detailStores.remaps,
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
                directPollBadge = {
                    DirectPollRateLeaf(
                        slotId = detailUi.slotId,
                        usbDirectEnabled = detailUi.usbDirectEnabled,
                        directVerified = detailUi.directVerified,
                        fallbackPollHz = detailUi.directPollHz,
                        binding = vms.binding,
                    )
                },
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
    val connVm = sources.viewModels.connections
    val connUi by connVm.ui.collectAsStateWithLifecycle()
    val blockers by sources.blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val partitionedCards =
        remember(context, connUi, selectedConnectionId) {
            partitionedPcCardsFrom(context, connUi, selectedConnectionId, includeLiveTelemetry = false)
        }
    val canPinShortcut = remember(context) { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    val screenUi =
        remember(partitionedCards, blockers, fgDiscovery, manualScanning, needsLocalNetwork, deniedLocalNetwork, selectedConnectionId) {
            ConnectionsScreenUi(
                pairedCards = partitionedCards.paired,
                foundCards = partitionedCards.found,
                blockers = blockers,
                scanning = fgDiscovery || manualScanning,
                manualScanning = manualScanning,
                localNetworkNeedsPermission = needsLocalNetwork,
                localNetworkDenied = deniedLocalNetwork,
                selectedConnectionId = selectedConnectionId,
            )
        }
    val resolveConnectionMenu =
        remember(context, connVm) { { connectionId: String -> resolvePcCardMenuItems(context, connectionId, connVm.ui.value) } }
    ConnectionsScreen(
        ui = screenUi,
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
        onResolveMenuItems = resolveConnectionMenu,
        onCardMenuAction = { connectionId, actionId -> onIntent(ShellIntent.PcContextMenu(connectionId, actionId)) },
        statusSuffix = { connectionId -> PcStatusTelemetryLeaf(connectionId = connectionId, connections = connVm) },
        sessionTelemetry = { card -> PcSessionTelemetryLeaf(card = card, connections = connVm) },
        detailPane = { showBack, animatedConnectionId ->
            ConnectionsDetailPaneLeaf(connUi, animatedConnectionId, canPinShortcut, showBack, onIntent)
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

private fun syncSelectedSlotAndTwin(
    effectiveSlotId: String?,
    navSelectedSlotId: String?,
    controller: MainShellController,
    bindingViewModel: ConfigureBindingsViewModel,
) {
    if (effectiveSlotId == null) return
    bindingViewModel.loadOrFollow(effectiveSlotId)
    if (effectiveSlotId != navSelectedSlotId || controller.state.value.selectedSlotId == effectiveSlotId) {
        controller.reconcileTwinSlot(effectiveSlotId)
    }
}
