// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.os.Build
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
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainViewModel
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
    if (navState.editingBindingSlotId != null) {
        EditBindingPlaceHost(
            sources = sources,
            navState = navState,
            onIntent = onIntent,
        )
        return
    }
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
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val micPermissionGranted by sources.viewModels.detail.micPermissionGranted
        .collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val networkBlocked by sources.blockerFeed.isNetworkBlocked.collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val rowsById = remember(rows) { rows.associateBy { it.slot.id } }
    val playCards = rememberHomePlayCards(context, sources, connUi, hostFeatures)
    val bindingCards =
        remember(context, rows, hostFeatures, micPermissionGranted) {
            rows
                .mapNotNull { row ->
                    val features = row.slot.boundConnectionId?.let { hostFeatures[it] }
                    bindingCardUiFrom(context, row, hostFeatures = features, micPermissionGranted = micPermissionGranted)
                }.toDishList()
        }
    val availableControllers =
        remember(context, rows) {
            availableControllerRows(rows).map { controllerCardUiFrom(context, it) }.toDishList()
        }
    val availableConnections = remember(context, connUi, rowsById) { availableConnectionCards(context, connUi, rowsById) }
    val homeUi =
        homeScreenUiFor(
            playCards,
            bindingCards,
            availableControllers,
            availableConnections,
            connUi,
            needsLocalNetwork,
            deniedLocalNetwork,
            networkBlocked,
        )
    val resolveBindingMenu =
        remember(context, mainVm, sources.hostFeatures) {
            { slotId: String -> resolveBindingMenuForSlot(context, mainVm, sources.hostFeatures, slotId) }
        }
    HomeScreen(
        ui = homeUi,
        listState = listState,
        onIntent = { onIntent(mapHomeIntent(it)) },
        headerAccessory = compactUpdateSlot,
        cards =
            HomeCardCallbacks(
                controllerCardActions(mainVm, rowsById, onIntent),
                connectionCardActions(connVm, onIntent),
                resolveBindingMenu,
                rememberResolvePlayMenu(context, sources),
                { id -> ControllerBatteryLeaf(id, rowsById[id], mainVm) },
                { id -> BindingRateLeaf(id, rowsById[id], mainVm) },
            ),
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
        syncSelectedControllerTwin(effectiveSlotId, navState.selectedSlotId, sources.controller)
    }
    val controllerCards =
        remember(context, rows, effectiveSlotId) {
            rows.map { controllerCardUiFrom(context, it, it.slot.id == effectiveSlotId) }.toDishList()
        }
    val actions = controllerCardActions(mainVm, rowsById, onIntent)
    ControllersScreen(
        controllers = controllerCards,
        selectedSlotId = effectiveSlotId,
        showNoControllersEmpty = showNoControllersEmptyFor(mainUi),
        listState = listState,
        onSelectSlot = actions.onSelectSlot,
        onPrimaryAction = actions.onPrimaryAction,
        onFixAction = actions.onFixAction,
        onAddController = { onIntent(ShellIntent.AddController) },
        headerAccessory = compactUpdateSlot,
        onResolveMenuItems = actions.onResolveMenuItems,
        onCardMenuAction = actions.onCardMenuAction,
        batteryBadge = actions.batteryBadge,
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
    val vms = sources.viewModels
    val detailStores = collectSlotDetailStoreSnapshot(effectiveSlotId, vms.detail)
    val detailRow = remember(rows, effectiveSlotId) { rows.firstOrNull { it.slot.id == effectiveSlotId } }
    val detailUi =
        remember(detailRow, detailStores, vms.detail) {
            detailRow?.let(vms.detail::detailFor)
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
                hardwareTelemetry = {
                    ControllerRateLeaf(
                        slotId = detailUi.slotId,
                        row = detailRow,
                        main = vms.main,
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
    val isTv = sources.controller.deps.isTelevision
    val connVm = sources.viewModels.connections
    val connUi by connVm.ui.collectAsStateWithLifecycle()
    val blockers by sources.blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val partitionedCards =
        remember(context, connUi, selectedConnectionId, isTv) {
            partitionedPcCardsForPlatform(context, connUi, selectedConnectionId, includeLiveTelemetry = false, isTelevision = isTv)
        }
    val canPinShortcut = remember(context, isTv) { !isTv && ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val scrollToken = rememberScrollToScreenAndSoundToken(sources.controller)
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    val supportsBluetooth = !isTv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val screenUi =
        remember(
            partitionedCards,
            blockers,
            fgDiscovery,
            manualScanning,
            needsLocalNetwork,
            deniedLocalNetwork,
            selectedConnectionId,
            supportsBluetooth,
        ) {
            ConnectionsScreenUi(
                pairedCards = partitionedCards.paired,
                foundCards = partitionedCards.found,
                blockers = blockers,
                scanning = fgDiscovery || manualScanning,
                manualScanning = manualScanning,
                localNetworkNeedsPermission = needsLocalNetwork,
                localNetworkDenied = deniedLocalNetwork,
                selectedConnectionId = selectedConnectionId,
                supportsBluetoothHost = supportsBluetooth,
            )
        }
    val actions = connectionCardActions(connVm, onIntent)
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
        onSelectConnection = actions.onSelectConnection,
        onPrimaryAction = actions.onPrimaryAction,
        onSecondaryAction = actions.onSecondaryAction,
        headerAccessory = compactUpdateSlot,
        onResolveMenuItems = if (isTv) null else actions.onResolveMenuItems,
        onCardMenuAction = actions.onCardMenuAction,
        statusSuffix = actions.statusSuffix,
        sessionTelemetry = if (isTv) null else actions.sessionTelemetry,
        detailPane = { showBack, animatedConnectionId ->
            if (sources.controller.playSession != null) {
                ConnectionsDetailPaneWithScreenLeaf(sources, connUi, animatedConnectionId, canPinShortcut, scrollToken, showBack, onIntent)
            } else {
                ConnectionsDetailPaneLeaf(connVm, connUi, animatedConnectionId, canPinShortcut, showBack, onIntent)
            }
        },
    )
}

@Composable
private fun ConnectionsDetailPaneLeaf(
    connVm: ConnectionsViewModel,
    connUi: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val isTelevision = LocalIsTelevision.current
    val selectedPcDetail =
        remember(context, connUi, animatedConnectionId, canPinShortcut, isTelevision) {
            animatedConnectionId?.let {
                pcDetailUiForPlatform(context, connUi, it, canPinShortcut = canPinShortcut, isTelevision = isTelevision)
            }
        }
    if (selectedPcDetail == null) {
        EmptyDetailPane()
    } else {
        PcDetailScreen(
            ui = selectedPcDetail,
            showBackButton = showBack,
            onBack = { onIntent(ShellIntent.SelectConnection(null)) },
            onIntent = { onIntent(ShellIntent.PcDetail(selectedPcDetail.id, it)) },
            liveTelemetryCard = {
                PcLiveTelemetryCardLeaf(connectionId = selectedPcDetail.id, connections = connVm)
            },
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

private fun resolveBindingMenuForSlot(
    context: Context,
    mainVm: MainViewModel,
    hostFeatures: SatelliteHostFeaturesStore,
    slotId: String,
): DishList<DishCardMenuItem> {
    val row = mainVm.rowFor(slotId) ?: return emptyDishList()
    val features = row.slot.boundConnectionId?.let { hostFeatures.state.value[it] }
    return resolveBindingCardMenuItems(context, row, features)
}

private fun syncSelectedControllerTwin(
    effectiveSlotId: String?,
    navSelectedSlotId: String?,
    controller: MainShellController,
) {
    if (effectiveSlotId == null) return
    if (effectiveSlotId != navSelectedSlotId || controller.state.value.selectedSlotId == effectiveSlotId) {
        controller.reconcileTwinSlot(effectiveSlotId)
    }
}
