// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.AppArtLoader
import com.tinkernorth.dish.ui.common.LocalAppArtLoader
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishTileArtProvider
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.screens.AddAddressPrefill
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import com.tinkernorth.dish.ui.screens.BindControllerPickerDialog
import com.tinkernorth.dish.ui.screens.BluetoothHostSheet
import com.tinkernorth.dish.ui.screens.ConfirmForgetPcDialog
import com.tinkernorth.dish.ui.screens.ConnectionBlockerUi
import com.tinkernorth.dish.ui.screens.ConnectionsScreen
import com.tinkernorth.dish.ui.screens.ConnectionsScreenUi
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.MENU_PC_DISCONNECT
import com.tinkernorth.dish.ui.screens.MENU_PC_FORGET
import com.tinkernorth.dish.ui.screens.MENU_PC_OPEN
import com.tinkernorth.dish.ui.screens.MENU_PC_OPEN_MOUSE
import com.tinkernorth.dish.ui.screens.MENU_PC_PRIMARY
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.PcDetailScreen
import com.tinkernorth.dish.ui.screens.PcLiveTelemetryCardLeaf
import com.tinkernorth.dish.ui.screens.PcSessionTelemetryLeaf
import com.tinkernorth.dish.ui.screens.PcStatusTelemetryLeaf
import com.tinkernorth.dish.ui.screens.PendingBindControllerPicker
import com.tinkernorth.dish.ui.screens.PendingForgetPrompt
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.isSatelliteConnectedInUi
import com.tinkernorth.dish.ui.screens.pairingUiFor
import com.tinkernorth.dish.ui.screens.partitionedPcCardsForPlatform
import com.tinkernorth.dish.ui.screens.partitionedPcCardsFrom
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.pcDetailUiForPlatform
import com.tinkernorth.dish.ui.screens.rememberHomeTileArtBitmap
import com.tinkernorth.dish.ui.screens.resolveBoundNamesForConnection
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.screens.resolvePcCardMenuItems
import com.tinkernorth.dish.ui.screens.withActivePairingPin
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

@Stable
private class ConnectionsStandaloneModalHolder(
    private val actions: ConnectionsComposeActions,
) {
    var selectedId by mutableStateOf<String?>(null)
    var showAddSheet by mutableStateOf(false)
    var addressPrefill by mutableStateOf<AddAddressPrefill?>(null)
    var pendingBindPicker by mutableStateOf<PendingBindControllerPicker?>(null)
    var pendingForget by mutableStateOf<PendingForgetPrompt?>(null)

    fun selectConnection(id: String?) {
        selectedId = id
    }

    fun repointSelectedConnection(
        expectedOldId: String,
        newId: String,
    ) {
        if (selectedId == expectedOldId) selectedId = newId
    }

    fun openNewAddressSheet() {
        addressPrefill = null
        showAddSheet = true
    }

    fun openEditAddressSheet(connectionId: String) {
        val prefill = actions.editAddressPrefill(connectionId) ?: return
        addressPrefill = prefill
        showAddSheet = true
    }

    fun dismissAddressSheet() {
        showAddSheet = false
        addressPrefill = null
    }

    fun openBindController(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        pendingBindPicker = actions.buildBindPickerOrLaunch(connectionId, state)
    }

    fun pickBindController(
        slotId: String,
        connectionId: String,
    ) {
        pendingBindPicker = null
        actions.openConfigureBinding(slotId, connectionId)
    }

    fun dismissBindPicker() {
        pendingBindPicker = null
    }

    fun dispatchDetail(
        connectionId: String,
        intent: PcDetailIntent,
        state: ConnectionsUiState,
    ) {
        when (intent) {
            PcDetailIntent.EditAddress -> openEditAddressSheet(connectionId)
            PcDetailIntent.BindController -> openBindController(connectionId, state)
            else -> actions.pcDetail(connectionId, intent, state)
        }
    }

    fun dispatchContextMenu(
        connectionId: String,
        actionId: String,
        state: ConnectionsUiState,
    ) {
        when (actionId) {
            MENU_PC_OPEN -> selectedId = connectionId
            MENU_PC_PRIMARY -> actions.primaryAction(connectionId, state)
            MENU_PC_OPEN_MOUSE -> actions.pcDetail(connectionId, PcDetailIntent.OpenMouse, state)
            MENU_PC_DISCONNECT -> actions.disconnectOrCancel(connectionId, state)
            MENU_PC_FORGET -> {
                val (name, boundNames) = resolveBoundNamesForConnection(connectionId, state) ?: return
                pendingForget = PendingForgetPrompt(connectionId, name, boundNames)
            }
        }
    }

    fun confirmForget(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        actions.pcDetail(connectionId, PcDetailIntent.ForgetConfirmed, state)
        if (selectedId == connectionId) selectedId = null
        pendingForget = null
    }

    fun dismissForget() {
        pendingForget = null
    }
}

@Composable
internal fun ConnectionsActivityComposeBody(
    viewModel: ConnectionsViewModel,
    btPairingViewModel: BluetoothHostPairingViewModel,
    foregroundDiscovery: ForegroundDiscoveryCoordinator,
    blockerFeed: ConnectionsBlockerFeed,
    deviceNameStore: DeviceNameStore,
    themePreferenceStore: ThemePreferenceStore,
    actions: ConnectionsComposeActions,
    appArtLoader: AppArtLoader? = null,
) {
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }
    val isTv = remember(context) { context.isTelevision() }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(
            LocalDishReduceMotion provides reduceMotion,
            LocalIsTelevision provides isTv,
            LocalAppArtLoader provides appArtLoader,
            LocalDishTileArtProvider provides if (appArtLoader != null) ::rememberHomeTileArtBitmap else null,
        ) {
            ConnectionsActivityScreenLeaf(
                viewModel = viewModel,
                foregroundDiscovery = foregroundDiscovery,
                blockerFeed = blockerFeed,
                actions = actions,
            )
            ConnectionsPairingSheetLeaf(
                viewModel = viewModel,
                deviceNameStore = deviceNameStore,
                actions = actions,
            )
            ConnectionsBluetoothSheetLeaf(btPairingViewModel = btPairingViewModel)
        }
    }
}

@Composable
private fun ConnectionsActivityScreenLeaf(
    viewModel: ConnectionsViewModel,
    foregroundDiscovery: ForegroundDiscoveryCoordinator,
    blockerFeed: ConnectionsBlockerFeed,
    actions: ConnectionsComposeActions,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val fgDiscovery by foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val blockers by blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val holder = remember(actions) { ConnectionsStandaloneModalHolder(actions) }
    val blockersList = remember(blockers) { blockers.toDishList() }

    ConnectionsActivityScreenContent(
        viewModel = viewModel,
        state = state,
        blockers = blockersList,
        foregroundDiscoveryActive = fgDiscovery,
        localNetworkNeedsPermission = needsLocalNetwork,
        localNetworkDenied = deniedLocalNetwork,
        actions = actions,
        holder = holder,
    )
    ConnectionsActivityOverlays(
        state = state,
        actions = actions,
        holder = holder,
    )
}

@Composable
private fun ConnectionsActivityOverlays(
    state: ConnectionsUiState,
    actions: ConnectionsComposeActions,
    holder: ConnectionsStandaloneModalHolder,
) {
    val prefill = holder.addressPrefill
    val editingId = prefill?.editingConnectionId
    val submitSatellite =
        remember(actions, editingId, holder) {
            DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult> { addr ->
                actions.submitSatellite(addr, editingId, holder::repointSelectedConnection)
            }
        }
    val submitMoonlight =
        remember(actions, editingId, holder) {
            DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult> { hp ->
                actions.submitMoonlight(hp, editingId, holder::repointSelectedConnection)
            }
        }
    if (holder.showAddSheet) {
        val editing = editingId != null
        AddByAddressModalSheet(
            initialKind = prefill?.kind ?: AddHostTargetKind.SATELLITE,
            initialHostPort = prefill?.host.orEmpty(),
            initialUdpPort = prefill?.udpPort.orEmpty(),
            titleRes = if (editing) R.string.edit_address_title else R.string.dish_custom_connection,
            submitLabelRes = if (editing) R.string.edit_address_save else R.string.dish_connect,
            lockKind = editing,
            onSubmitSatellite = submitSatellite,
            onSubmitMoonlight = submitMoonlight,
            onDismiss = holder::dismissAddressSheet,
        )
    }
    val bindPicker = holder.pendingBindPicker
    if (bindPicker != null) {
        BindControllerPickerDialog(
            prompt = bindPicker,
            onSelect = { slotId -> holder.pickBindController(slotId, bindPicker.connectionId) },
            onDismiss = holder::dismissBindPicker,
        )
    }
    val forgetPrompt = holder.pendingForget
    if (forgetPrompt != null) {
        val boundNames = remember(forgetPrompt.boundControllerNames) { forgetPrompt.boundControllerNames.toDishList() }
        ConfirmForgetPcDialog(
            pcName = forgetPrompt.pcName,
            boundControllerNames = boundNames,
            onDismiss = holder::dismissForget,
            onConfirm = { holder.confirmForget(forgetPrompt.connectionId, state) },
        )
    }
}

@Composable
private fun ConnectionsActivityScreenContent(
    viewModel: ConnectionsViewModel,
    state: ConnectionsUiState,
    blockers: DishList<ConnectionBlockerUi>,
    foregroundDiscoveryActive: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    actions: ConnectionsComposeActions,
    holder: ConnectionsStandaloneModalHolder,
) {
    val context = LocalContext.current
    val isTv = LocalIsTelevision.current
    val selectedId = holder.selectedId
    val manualScanning = state.scanning || state.moonlightScanning
    val canPinShortcut = remember(context) { !context.isTelevision() && ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val partitioned =
        remember(context, state, selectedId) {
            if (context.isTelevision()) {
                partitionedPcCardsForPlatform(context, state, selectedId, includeLiveTelemetry = false, isTelevision = true)
            } else {
                partitionedPcCardsFrom(context, state, selectedId, includeLiveTelemetry = false)
            }
        }
    val resolveMenu =
        remember(context, viewModel) { { connectionId: String -> resolvePcCardMenuItems(context, connectionId, viewModel.ui.value) } }
    val screenUi =
        ConnectionsScreenUi(
            pairedCards = partitioned.paired,
            foundCards = partitioned.found,
            blockers = blockers,
            scanning = foregroundDiscoveryActive || manualScanning,
            manualScanning = manualScanning,
            localNetworkNeedsPermission = localNetworkNeedsPermission,
            localNetworkDenied = localNetworkDenied,
            selectedConnectionId = selectedId,
            supportsBluetoothHost = !isTv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
        )
    ConnectionsScreen(
        ui = screenUi,
        onScan = actions::scan,
        onAddByAddress = holder::openNewAddressSheet,
        onAddBluetooth = actions::addBluetooth,
        onGetSatellite = actions::getSatellite,
        onGrantLocalNetwork = actions::grantLocalNetwork,
        onOpenLocalNetworkSettings = actions::openAppSettings,
        onBlockerAction = actions::blockerAction,
        onSelectConnection = holder::selectConnection,
        onPrimaryAction = { id -> actions.primaryAction(id, state) },
        onSecondaryAction = holder::selectConnection,
        onResolveMenuItems = if (isTv) null else resolveMenu,
        onCardMenuAction = { id, actionId -> holder.dispatchContextMenu(id, actionId, state) },
        statusSuffix = { connectionId -> PcStatusTelemetryLeaf(connectionId = connectionId, connections = viewModel) },
        sessionTelemetry = if (isTv) null else { card -> PcSessionTelemetryLeaf(card = card, connections = viewModel) },
        showTitle = false,
        extraBottomPadding = STANDALONE_CONNECTIONS_PILL_CLEARANCE,
        detailPane = { showBack, animatedConnectionId ->
            ConnectionsActivityDetailPane(viewModel, state, animatedConnectionId, canPinShortcut, isTv, showBack, holder)
        },
    )
}

@Composable
private fun ConnectionsActivityDetailPane(
    viewModel: ConnectionsViewModel,
    state: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    isTelevision: Boolean,
    showBack: Boolean,
    holder: ConnectionsStandaloneModalHolder,
) {
    val context = LocalContext.current
    val activePairing by viewModel.activePairing.collectAsStateWithLifecycle()
    val detail =
        remember(context, state, animatedConnectionId, canPinShortcut) {
            animatedConnectionId?.let {
                if (isTelevision) {
                    pcDetailUiForPlatform(context, state, it, canPinShortcut = canPinShortcut, isTelevision = true)
                } else {
                    pcDetailUiFor(context, state, it, canPinShortcut = canPinShortcut)
                }
            }
        }
    val displayedDetail = remember(detail, activePairing) { detail?.withActivePairingPin(activePairing) }
    if (displayedDetail != null) {
        PcDetailScreen(
            ui = displayedDetail,
            showBackButton = showBack,
            onBack = { holder.selectConnection(null) },
            onIntent = { intent -> holder.dispatchDetail(displayedDetail.id, intent, state) },
            liveTelemetryCard = { PcLiveTelemetryCardLeaf(connectionId = displayedDetail.id, connections = viewModel) },
        )
    }
}

@Composable
private fun ConnectionsPairingSheetLeaf(
    viewModel: ConnectionsViewModel,
    deviceNameStore: DeviceNameStore,
    actions: ConnectionsComposeActions,
) {
    val pairing by viewModel.activePairing.collectAsStateWithLifecycle()
    val expiresAtElapsedMs by viewModel.activePairingExpiresAtElapsedMs.collectAsStateWithLifecycle()
    val pairingId = pairing?.server?.let(::satelliteConnectionIdFor)
    LaunchedEffect(pairingId, viewModel) {
        val targetId = pairingId ?: return@LaunchedEffect
        viewModel.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { actions.dismissPairing() }
    }
    val active = pairing ?: return
    val deviceName by deviceNameStore.state.collectAsStateWithLifecycle()
    val sheetUi =
        remember(active, expiresAtElapsedMs, deviceName) {
            pairingUiFor(active.copy(expiresAtElapsedMs = expiresAtElapsedMs ?: active.expiresAtElapsedMs), deviceName)
        } ?: return
    PairingModalSheet(
        ui = sheetUi,
        onSubmitPin = actions::submitPin,
        onRetryApproval = actions::retryApproval,
        onSaveDeviceName = actions::saveDeviceName,
        onDismiss = actions::dismissPairing,
    )
}

@Composable
private fun ConnectionsBluetoothSheetLeaf(btPairingViewModel: BluetoothHostPairingViewModel) {
    val btSheetUi by btPairingViewModel.ui.collectAsStateWithLifecycle()
    val btSheetActions = remember(btPairingViewModel) { bluetoothHostSheetActions(btPairingViewModel) }
    if (btSheetUi.open) {
        BluetoothHostSheet(
            ui = btSheetUi,
            actions = btSheetActions,
        )
    }
}

private val STANDALONE_CONNECTIONS_PILL_CLEARANCE = 96.dp
