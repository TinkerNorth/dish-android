// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState

@Immutable
internal data class PendingDeepLink(
    val token: Long,
    val link: DishDeepLink,
)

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

internal fun MainShellController.handleControllerContextMenu(
    slotId: String,
    actionId: String,
    mainUi: MainUiState,
) {
    when (actionId) {
        MENU_CTRL_OPEN, MENU_CTRL_CONFIGURE -> requestSelectController(slotId)
        MENU_CTRL_FIX -> handleControllerFix(slotId, mainUi)
        MENU_CTRL_PRIMARY -> handleControllerPrimary(slotId, mainUi)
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
        MENU_PC_OPEN -> selectConnection(connectionId)
        MENU_PC_PRIMARY -> handleConnectionPrimary(connectionId, connectionsUi)
        MENU_PC_OPEN_MOUSE -> openMouseForConnection(connectionId, connectionsUi)
        MENU_PC_DISCONNECT -> disconnectOrCancelConnection(connectionId, connectionsUi)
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

private fun MainShellController.disconnectOrCancelConnection(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val connectingBt =
        connectionsUi.bluetoothSummaries.any { it.id == connectionId && it.live == LinkState.Connecting }
    if (connectingBt) {
        deps.btRegistry.stop(connectionId)
    } else {
        disconnectConnection(connectionId)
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

internal fun resolveControllerCardMenuItems(
    context: Context,
    row: ControllerRow,
): DishList<DishCardMenuItem> =
    resolveCardMenuItems(controllerContextMenuSpecs(controllerMenuInputFor(row)), context::getString).toDishList()

internal fun resolvePcCardMenuItems(
    context: Context,
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): DishList<DishCardMenuItem> =
    resolveCardMenuItems(pcContextMenuSpecs(pcMenuInputFor(connectionId, connectionsUi)), context::getString).toDishList()
