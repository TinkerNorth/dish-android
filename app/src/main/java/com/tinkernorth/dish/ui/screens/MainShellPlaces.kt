// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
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
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun SessionBarLeaf(
    sources: MainShellComposeSources,
    compact: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val controller = sources.controller
    val isEditingBinding by remember(controller) {
        controller.state.map { it.editingBindingSlotId != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    if (isEditingBinding) return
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
    val isEditingBinding = navState.editingBindingSlotId != null
    val libraryConnectionId = navState.selectedLibraryConnectionId
    val hasFullScreenOverlay = isEditingBinding || libraryConnectionId != null
    Box(modifier = Modifier.fillMaxSize()) {
        val baseModifier =
            if (hasFullScreenOverlay) {
                Modifier.fillMaxSize().focusProperties { canFocus = false }.semantics { hideFromAccessibility() }
            } else {
                Modifier.fillMaxSize()
            }
        Box(modifier = baseModifier) {
            DishRetainedTabHost(activePlace = place) { targetPlace ->
                RetainedTabPlaceHost(
                    targetPlace = targetPlace,
                    listState = listStateFor(targetPlace),
                    navState = navState,
                    sources = sources,
                    compactUpdateSlot = compactUpdateSlot,
                    onIntent = onIntent,
                )
            }
        }
        if (isEditingBinding) {
            Box(modifier = Modifier.fillMaxSize().background(DishTheme.colors.background)) {
                EditBindingPlaceHost(sources = sources, navState = navState, onIntent = onIntent)
            }
        } else if (libraryConnectionId != null) {
            Box(modifier = Modifier.fillMaxSize().background(DishTheme.colors.background)) {
                AppLibraryPlaceHost(connectionId = libraryConnectionId, sources = sources, onIntent = onIntent)
            }
        }
    }
}

@Composable
private fun RetainedTabPlaceHost(
    targetPlace: DishPlace,
    listState: LazyListState,
    navState: ShellNavigationState,
    sources: MainShellComposeSources,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    when (targetPlace) {
        DishPlace.HOME -> HomePlaceHost(sources, listState, compactUpdateSlot, onIntent)
        DishPlace.CONTROLLERS -> ControllersPlaceHost(sources, navState, listState, compactUpdateSlot, onIntent)
        DishPlace.CONNECTIONS -> ConnectionsPlaceHost(sources, navState.selectedConnectionId, listState, compactUpdateSlot, onIntent)
        DishPlace.SETTINGS -> SettingsPlaceHost(sources.viewModels.settings, listState, compactUpdateSlot, onIntent)
    }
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
        EmptyDetailPane(backEnabled = showBack, onBack = { onIntent(ShellIntent.NavigateBack) })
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
        else -> EmptyDetailPane(backEnabled = showBack, onBack = { onIntent(ShellIntent.NavigateBack) })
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
    val initialPairing = remember(sources.controller) { sources.controller.state.value.activePairing }
    val activePairing by remember(sources.controller) { sources.controller.activePairing }
        .collectAsStateWithLifecycle(initialValue = initialPairing)
    val canPinShortcut = remember(context, isTv) { !isTv && ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val scrollToken = rememberScrollToScreenAndSoundToken(sources.controller)
    val screenUi = rememberConnectionsPlaceUi(sources, connUi, selectedConnectionId, isTv)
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
                CompositionLocalProvider(LocalActivePairingState provides activePairing) {
                    ConnectionsDetailPaneLeaf(connVm, connUi, animatedConnectionId, canPinShortcut, showBack, onIntent)
                }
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
    val activePairing = LocalActivePairingState.current
    val selectedPcDetail =
        remember(context, connUi, animatedConnectionId, canPinShortcut, isTelevision, activePairing) {
            animatedConnectionId?.let {
                pcDetailUiForPlatform(context, connUi, it, canPinShortcut = canPinShortcut, isTelevision = isTelevision)
                    ?.withActivePairingPin(activePairing)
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

internal fun resolveBindingMenuForSlot(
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
