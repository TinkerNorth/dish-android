// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.source.system.reportPcShortcutUsed
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState

@Immutable
internal data class AddAddressPrefill(
    val kind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    val host: String = "",
    val udpPort: String = "",
)

@Immutable
internal data class PendingUnbindPrompt(
    val slotId: String,
    val controllerName: String,
    val hostName: String,
)

@Immutable
internal data class PendingForgetPrompt(
    val connectionId: String,
    val pcName: String,
    val boundControllerNames: List<String>,
)

internal fun MainShellController.dispatchDeepLink(
    deepLink: DishDeepLink,
    mainUi: MainUiState,
    connectionsUi: ConnectionsUiState,
) {
    when (deepLink) {
        DishDeepLink.Home -> navigatePlaceFromDeepLink(DishPlace.HOME)
        DishDeepLink.Controllers -> navigatePlaceFromDeepLink(DishPlace.CONTROLLERS)
        is DishDeepLink.ControllerDetail -> openControllerFromDeepLink(deepLink.slotId, mainUi)
        DishDeepLink.Connections -> navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
        is DishDeepLink.PcDetail -> openPcFromDeepLink(deepLink.connectionId, connectionsUi)
        DishDeepLink.Settings -> navigatePlaceFromDeepLink(DishPlace.SETTINGS)
        DishDeepLink.Diagnostics -> openDiagnosticsFromDeepLink()
        DishDeepLink.Setup -> handle(ShellIntent.AddController)
        DishDeepLink.Scan -> {
            navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
            handle(ShellIntent.ScanConnections)
        }
        is DishDeepLink.CustomConnection -> openAddAddressPrefilled(deepLink)
        is DishDeepLink.PlayGamepad -> openGamepadFromDeepLink(deepLink.connectionId, mainUi)
        is DishDeepLink.PlayTouchpad -> openTouchpadFromDeepLink(deepLink.slotId, mainUi)
        is DishDeepLink.PlayMouse -> openMouseFromDeepLink(deepLink.connectionId, connectionsUi)
        DishDeepLink.Dim -> handle(ShellIntent.DimNow)
    }
}

private fun MainShellController.openControllerFromDeepLink(
    slotId: String,
    mainUi: MainUiState,
) {
    if (mainUi.slots.any { it.id == slotId }) {
        handle(ShellIntent.SelectController(slotId))
    } else {
        navigatePlaceFromDeepLink(DishPlace.CONTROLLERS)
    }
}

private fun MainShellController.openPcFromDeepLink(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    if (hasConnectionId(connectionId, connectionsUi)) {
        reportPcShortcutUsed(deps.context, connectionId)
        handle(ShellIntent.SelectConnection(connectionId))
    } else {
        navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
    }
}

internal fun MainShellController.handleControllerContextMenu(
    slotId: String,
    actionId: String,
    mainUi: MainUiState,
) {
    when (actionId) {
        MENU_CTRL_CONFIGURE -> requestSelectController(slotId)
        MENU_CTRL_PRIMARY -> handleControllerPrimary(slotId, mainUi)
        MENU_CTRL_CHECK_BUTTONS -> {
            val name = findRow(slotId, mainUi)?.slot?.name.orEmpty()
            deps.nav.toInputInspector(slotId, name)
        }
        MENU_CTRL_REMAP -> {
            requestSelectController(slotId)
            if (state.value.selectedSlotId == slotId) openButtonRemapFor(slotId)
        }
        MENU_CTRL_UNBIND -> requestContextUnbind(slotId, mainUi)
    }
}

private fun MainShellController.requestContextUnbind(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi) ?: return
    val detail = deps.detailViewModel.detailFor(row)
    if (detail.isStreaming) {
        navViewModel.update {
            it.copy(
                pendingContextUnbind =
                    PendingUnbindPrompt(
                        slotId = slotId,
                        controllerName = row.slot.name,
                        hostName = detail.boundHostLabel.orEmpty(),
                    ),
            )
        }
    } else {
        performUnbind(slotId, mainUi)
    }
}

internal fun MainShellController.handlePcContextMenu(
    connectionId: String,
    actionId: String,
    connectionsUi: ConnectionsUiState,
) {
    when (actionId) {
        MENU_PC_PRIMARY -> handleConnectionPrimary(connectionId, connectionsUi)
        MENU_PC_OPEN_MOUSE -> openMouseForConnection(connectionId, connectionsUi)
        MENU_PC_DISCONNECT -> disconnectConnection(connectionId)
        MENU_PC_INSPECT -> {
            val label = deps.hub.summary(connectionId)?.label ?: connectionId
            deps.nav.toHostInspector(connectionId, label)
        }
        MENU_PC_FORGET -> {
            val (name, boundNames) = resolveBoundNamesForConnection(connectionId, connectionsUi) ?: return
            navViewModel.update {
                it.copy(
                    pendingContextForget =
                        PendingForgetPrompt(
                            connectionId = connectionId,
                            pcName = name,
                            boundControllerNames = boundNames,
                        ),
                )
            }
        }
    }
}

internal fun MainShellController.confirmForgetConnection(connectionId: String) {
    deps.hub.forgetConnection(connectionId)
    navViewModel.update {
        it.copy(
            pendingContextForget = null,
            selectedConnectionId = if (it.selectedConnectionId == connectionId) null else it.selectedConnectionId,
        )
    }
}

internal fun buildControllerMenuMap(
    context: Context,
    rows: List<ControllerRow>,
): Map<String, List<DishCardMenuItem>> =
    rows.associate { row ->
        row.slot.id to resolveCardMenuItems(controllerContextMenuSpecs(controllerMenuInputFor(row)), context::getString)
    }

internal fun buildPcMenuMap(
    context: Context,
    ids: List<String>,
    connectionsUi: ConnectionsUiState,
): Map<String, List<DishCardMenuItem>> =
    ids.associateWith { id ->
        resolveCardMenuItems(pcContextMenuSpecs(pcMenuInputFor(id, connectionsUi)), context::getString)
    }
