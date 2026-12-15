// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetActions
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetUi
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure Compose 4-place Dish 1.0 shell (`Home`, `Controllers`, `Connections`, `Settings`).
 * Keeps per-tab [LazyListState] across tab switches and isolates session-bar and detail-pane
 * state collection into leaf composables so 500 ms telemetry ticks never trigger root churn (D-82).
 */
@Composable
internal fun DishMainShell(
    place: DishPlace,
    updateChip: DishUpdateChipUi?,
    pairingSheet: PairingSheetUi? = null,
    btSheetUi: BluetoothHostSheetUi = BluetoothHostSheetUi(),
    btSheetActions: BluetoothHostSheetActions? = null,
    showAddAddressSheet: Boolean,
    showDiscardNavDialog: Boolean,
    snackbarHostState: SnackbarHostState,
    onIntent: (ShellIntent) -> Unit,
    onSubmitManualSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitManualMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    placeContent: @Composable (
        place: DishPlace,
        listStateFor: (DishPlace) -> LazyListState,
        compactUpdateSlot: (@Composable () -> Unit)?,
    ) -> Unit,
) {
    val homeListState = rememberLazyListState()
    val controllersListState = rememberLazyListState()
    val connectionsListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    val listStates =
        remember(homeListState, controllersListState, connectionsListState, settingsListState) {
            ShellListStates(homeListState, controllersListState, connectionsListState, settingsListState)
        }
    val listStateFor = remember(listStates) { listStates::forPlace }

    DishAppChrome(
        selectedPlace = place,
        updateChip = updateChip,
        snackbarHostState = snackbarHostState,
        onSelectPlace = { onIntent(ShellIntent.SelectPlace(it)) },
        onOpenUpdate = { onIntent(ShellIntent.OpenUpdateDownload) },
        onDismissUpdate = { onIntent(ShellIntent.DismissUpdateChip) },
        sessionBarContent = sessionBarContent,
    ) { compactUpdateSlot ->
        placeContent(place, listStateFor, compactUpdateSlot)
    }

    DishMainShellSheets(
        pairingSheet = pairingSheet,
        btSheetUi = btSheetUi,
        btSheetActions = btSheetActions,
        showAddAddressSheet = showAddAddressSheet,
        showDiscardNavDialog = showDiscardNavDialog,
        onIntent = onIntent,
        onSubmitManualSatellite = onSubmitManualSatellite,
        onSubmitManualMoonlight = onSubmitManualMoonlight,
    )
}

@Composable
private fun DishMainShellSheets(
    pairingSheet: PairingSheetUi?,
    btSheetUi: BluetoothHostSheetUi,
    btSheetActions: BluetoothHostSheetActions?,
    showAddAddressSheet: Boolean,
    showDiscardNavDialog: Boolean,
    onIntent: (ShellIntent) -> Unit,
    onSubmitManualSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitManualMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
) {
    if (pairingSheet != null) {
        PairingModalSheet(
            ui = pairingSheet,
            onSubmitPin = { onIntent(ShellIntent.SubmitPairingPin(it)) },
            onRetryApproval = { onIntent(ShellIntent.RetryPairingApproval) },
            onSaveDeviceName = { onIntent(ShellIntent.SaveDeviceName(it)) },
            onDismiss = { onIntent(ShellIntent.DismissPairingSheet) },
        )
    }
    if (btSheetUi.open && btSheetActions != null) {
        BluetoothHostSheet(
            ui = btSheetUi,
            actions = btSheetActions,
        )
    }
    if (showAddAddressSheet) {
        AddByAddressModalSheet(
            onSubmitSatellite = onSubmitManualSatellite,
            onSubmitMoonlight = onSubmitManualMoonlight,
            onDismiss = { onIntent(ShellIntent.DismissAddAddressSheet) },
        )
    }
    if (showDiscardNavDialog) {
        UnifiedDiscardDraftDialog(
            onStay = { onIntent(ShellIntent.DismissDiscardNavigation) },
            onDiscard = { onIntent(ShellIntent.ConfirmDiscardNavigation) },
        )
    }
}

@Composable
internal fun EmptyDetailPane() {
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

internal fun mapHomeIntent(intent: HomeIntent): ShellIntent =
    when (intent) {
        HomeIntent.AddController -> ShellIntent.AddController
        HomeIntent.AddConnection -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        HomeIntent.CustomConnection -> ShellIntent.OpenAddAddressSheet
        HomeIntent.GrantLocalNetworkPermission -> ShellIntent.RequestLocalNetworkPermission
        HomeIntent.OpenLocalNetworkSettings -> ShellIntent.OpenAppSettings
        HomeIntent.SeeAllControllers -> ShellIntent.SelectPlace(DishPlace.CONTROLLERS)
        HomeIntent.ManageConnections -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        is HomeIntent.OpenController -> ShellIntent.SelectController(intent.slotId)
        is HomeIntent.ControllerPrimary -> ShellIntent.ControllerPrimary(intent.slotId)
        is HomeIntent.ControllerSecondary -> ShellIntent.ControllerSecondary(intent.slotId)
        is HomeIntent.ControllerFix -> ShellIntent.ControllerFix(intent.slotId)
        is HomeIntent.OpenConnection -> ShellIntent.SelectConnection(intent.connectionId)
        is HomeIntent.ConnectionPrimary -> ShellIntent.ConnectionPrimary(intent.connectionId)
        is HomeIntent.ConnectionSecondary -> ShellIntent.ConnectionSecondary(intent.connectionId)
    }
