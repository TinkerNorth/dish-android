// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishSessionBarUi
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class DishMainShellUi(
    val place: DishPlace,
    val sessionBar: DishSessionBarUi,
    val updateChip: DishUpdateChipUi?,
    val controllers: List<DishControllerCardUi>,
    val showNoControllersEmpty: Boolean,
    val selectedSlotId: String?,
    val selectedControllerDetail: ControllerDetailUi?,
    val showingRemapForSlotId: String?,
    val remapOverrides: Map<RemapButton, RemapButton>,
    val connections: List<DishPcCardUi>,
    val connectionBlockers: List<ConnectionBlockerUi>,
    val scanningConnections: Boolean,
    val selectedConnectionId: String?,
    val selectedPcDetail: PcDetailUi?,
    val settings: SettingsScreenUi,
    val pairingSheet: PairingSheetUi? = null,
    val showAddAddressSheet: Boolean = false,
)

@Immutable
sealed interface ShellIntent {
    data class SelectPlace(
        val place: DishPlace,
    ) : ShellIntent

    data class OpenSessionMouse(
        val connectionId: String?,
    ) : ShellIntent

    data object DimNow : ShellIntent

    data object FloatTile : ShellIntent

    data object KeepInBackground : ShellIntent

    data object ToggleMicMute : ShellIntent

    data object OpenUpdateDownload : ShellIntent

    data object DismissUpdateChip : ShellIntent

    data class SelectController(
        val slotId: String?,
    ) : ShellIntent

    data class ControllerPrimary(
        val slotId: String,
    ) : ShellIntent

    data class ControllerSecondary(
        val slotId: String,
    ) : ShellIntent

    data class ControllerFix(
        val slotId: String,
    ) : ShellIntent

    data object AddController : ShellIntent

    data class Detail(
        val slotId: String,
        val intent: ControllerDetailIntent,
    ) : ShellIntent

    data class SetRemap(
        val slotId: String,
        val source: RemapButton,
        val target: RemapButton,
    ) : ShellIntent

    data class ResetRemaps(
        val slotId: String,
    ) : ShellIntent

    data object CloseRemap : ShellIntent

    data object ScanConnections : ShellIntent

    data object OpenAddAddressSheet : ShellIntent

    data object DismissAddAddressSheet : ShellIntent

    data class SubmitManualSatellite(
        val address: ParsedSatelliteAddress,
    ) : ShellIntent

    data class SubmitManualMoonlight(
        val hostPort: ParsedHostPort,
    ) : ShellIntent

    data object AddBluetoothHost : ShellIntent

    data class BlockerAction(
        val blockerId: String,
    ) : ShellIntent

    data class SelectConnection(
        val connectionId: String?,
    ) : ShellIntent

    data class ConnectionPrimary(
        val connectionId: String,
    ) : ShellIntent

    data class ConnectionSecondary(
        val connectionId: String,
    ) : ShellIntent

    data class PcDetail(
        val connectionId: String,
        val intent: PcDetailIntent,
    ) : ShellIntent

    data class SubmitPairingPin(
        val pin: String,
    ) : ShellIntent

    data object RetryPairingApproval : ShellIntent

    data class SaveDeviceName(
        val name: String,
    ) : ShellIntent

    data object DismissPairingSheet : ShellIntent

    data class Settings(
        val intent: SettingsIntent,
    ) : ShellIntent
}

/**
 * Pure Compose 4-place Dish 1.0 shell (`Home`, `Controllers`, `Connections`, `Settings`).
 * Consumes immutable [DishMainShellUi] and dispatches explicit [ShellIntent] events.
 */
@Composable
fun DishMainShell(
    ui: DishMainShellUi,
    snackbarHostState: SnackbarHostState,
    onIntent: (ShellIntent) -> Unit,
) {
    DishAppChrome(
        selectedPlace = ui.place,
        sessionBar = ui.sessionBar,
        updateChip = ui.updateChip,
        snackbarHostState = snackbarHostState,
        onSelectPlace = { onIntent(ShellIntent.SelectPlace(it)) },
        onOpenMouse = { onIntent(ShellIntent.OpenSessionMouse(it)) },
        onDimNow = { onIntent(ShellIntent.DimNow) },
        onFloatTile = { onIntent(ShellIntent.FloatTile) },
        onKeepInBackground = { onIntent(ShellIntent.KeepInBackground) },
        onToggleMicMute = { onIntent(ShellIntent.ToggleMicMute) },
        onOpenUpdate = { onIntent(ShellIntent.OpenUpdateDownload) },
        onDismissUpdate = { onIntent(ShellIntent.DismissUpdateChip) },
    ) { compactUpdateSlot ->
        DishMainShellPlaceContent(ui = ui, compactUpdateSlot = compactUpdateSlot, onIntent = onIntent)
    }

    DishMainShellSheets(ui = ui, onIntent = onIntent)
}

@Composable
private fun DishMainShellPlaceContent(
    ui: DishMainShellUi,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    when (ui.place) {
        DishPlace.HOME ->
            HomeScreen(
                ui =
                    HomeScreenUi(
                        controllers = ui.controllers,
                        connections = ui.connections,
                        showNoControllersEmpty = ui.showNoControllersEmpty,
                    ),
                onIntent = { home -> onIntent(mapHomeIntent(home)) },
                headerAccessory = compactUpdateSlot,
            )
        DishPlace.CONTROLLERS ->
            ControllersPlaceBody(ui = ui, compactUpdateSlot = compactUpdateSlot, onIntent = onIntent)
        DishPlace.CONNECTIONS ->
            ConnectionsPlaceBody(ui = ui, compactUpdateSlot = compactUpdateSlot, onIntent = onIntent)
        DishPlace.SETTINGS ->
            SettingsScreen(
                ui = ui.settings,
                onIntent = { onIntent(ShellIntent.Settings(it)) },
                headerAccessory = compactUpdateSlot,
            )
    }
}

@Composable
private fun ControllersPlaceBody(
    ui: DishMainShellUi,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    ControllersScreen(
        controllers = ui.controllers,
        selectedSlotId = ui.selectedSlotId,
        showNoControllersEmpty = ui.showNoControllersEmpty,
        onSelectSlot = { onIntent(ShellIntent.SelectController(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ControllerPrimary(it)) },
        onSecondaryAction = { onIntent(ShellIntent.ControllerSecondary(it)) },
        onFixAction = { onIntent(ShellIntent.ControllerFix(it)) },
        onAddController = { onIntent(ShellIntent.AddController) },
        headerAccessory = compactUpdateSlot,
        detailPane = { showBack ->
            ControllersDetailPane(ui = ui, showBack = showBack, onIntent = onIntent)
        },
    )
}

@Composable
private fun ControllersDetailPane(
    ui: DishMainShellUi,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val detail = ui.selectedControllerDetail
    val remapSlot = ui.showingRemapForSlotId
    when {
        remapSlot != null && detail != null ->
            ButtonRemapScreen(
                controllerName = detail.name,
                overrides = ui.remapOverrides,
                onSetMapping = { src, dst -> onIntent(ShellIntent.SetRemap(remapSlot, src, dst)) },
                onResetAll = { onIntent(ShellIntent.ResetRemaps(remapSlot)) },
                onBack = { onIntent(ShellIntent.CloseRemap) },
            )
        detail != null ->
            ControllerDetailScreen(
                ui = detail,
                showBackButton = showBack,
                onBack = { onIntent(ShellIntent.SelectController(null)) },
                onIntent = { onIntent(ShellIntent.Detail(detail.slotId, it)) },
            )
        else -> EmptyDetailPane()
    }
}

@Composable
private fun ConnectionsPlaceBody(
    ui: DishMainShellUi,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    ConnectionsScreen(
        ui =
            ConnectionsScreenUi(
                cards = ui.connections,
                blockers = ui.connectionBlockers,
                scanning = ui.scanningConnections,
                selectedConnectionId = ui.selectedConnectionId,
            ),
        onScan = { onIntent(ShellIntent.ScanConnections) },
        onAddByAddress = { onIntent(ShellIntent.OpenAddAddressSheet) },
        onAddBluetooth = { onIntent(ShellIntent.AddBluetoothHost) },
        onBlockerAction = { onIntent(ShellIntent.BlockerAction(it)) },
        onSelectConnection = { onIntent(ShellIntent.SelectConnection(it)) },
        onPrimaryAction = { onIntent(ShellIntent.ConnectionPrimary(it)) },
        onSecondaryAction = { onIntent(ShellIntent.ConnectionSecondary(it)) },
        headerAccessory = compactUpdateSlot,
        detailPane = { showBack ->
            ConnectionsDetailPane(ui = ui, showBack = showBack, onIntent = onIntent)
        },
    )
}

@Composable
private fun ConnectionsDetailPane(
    ui: DishMainShellUi,
    showBack: Boolean,
    onIntent: (ShellIntent) -> Unit,
) {
    val detail = ui.selectedPcDetail
    if (detail == null) {
        EmptyDetailPane()
        return
    }
    PcDetailScreen(
        ui = detail,
        showBackButton = showBack,
        onBack = { onIntent(ShellIntent.SelectConnection(null)) },
        onIntent = { onIntent(ShellIntent.PcDetail(detail.id, it)) },
    )
}

@Composable
private fun DishMainShellSheets(
    ui: DishMainShellUi,
    onIntent: (ShellIntent) -> Unit,
) {
    val pairing = ui.pairingSheet
    if (pairing != null) {
        PairingModalSheet(
            ui = pairing,
            onSubmitPin = { onIntent(ShellIntent.SubmitPairingPin(it)) },
            onRetryApproval = { onIntent(ShellIntent.RetryPairingApproval) },
            onSaveDeviceName = { onIntent(ShellIntent.SaveDeviceName(it)) },
            onDismiss = { onIntent(ShellIntent.DismissPairingSheet) },
        )
    }
    if (ui.showAddAddressSheet) {
        AddByAddressModalSheet(
            onSubmitSatellite = { onIntent(ShellIntent.SubmitManualSatellite(it)) },
            onSubmitMoonlight = { onIntent(ShellIntent.SubmitManualMoonlight(it)) },
            onDismiss = { onIntent(ShellIntent.DismissAddAddressSheet) },
        )
    }
}

@Composable
private fun EmptyDetailPane() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxSize().padding(DishSpace.s12),
    ) {
        Text(
            text = stringResource(id = R.string.detail_select_item_placeholder),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
    }
}

private fun mapHomeIntent(intent: HomeIntent): ShellIntent =
    when (intent) {
        HomeIntent.AddController -> ShellIntent.AddController
        HomeIntent.AddConnection -> ShellIntent.OpenAddAddressSheet
        HomeIntent.SeeAllControllers -> ShellIntent.SelectPlace(DishPlace.CONTROLLERS)
        HomeIntent.SeeAllConnections -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        is HomeIntent.OpenController -> ShellIntent.SelectController(intent.slotId)
        is HomeIntent.ControllerPrimary -> ShellIntent.ControllerPrimary(intent.slotId)
        is HomeIntent.ControllerSecondary -> ShellIntent.ControllerSecondary(intent.slotId)
        is HomeIntent.ControllerFix -> ShellIntent.ControllerFix(intent.slotId)
        is HomeIntent.OpenConnection -> ShellIntent.SelectConnection(intent.connectionId)
        is HomeIntent.ConnectionPrimary -> ShellIntent.ConnectionPrimary(intent.connectionId)
        is HomeIntent.ConnectionSecondary -> ShellIntent.ConnectionSecondary(intent.connectionId)
    }
