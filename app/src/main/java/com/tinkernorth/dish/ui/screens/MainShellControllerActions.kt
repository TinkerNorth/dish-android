// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LeavingPcAct
import com.tinkernorth.dish.composer.LeavingTvNote
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.leavingTvNoteFor
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.mapControllerCard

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
    val editingConnectionId: String? = null,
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
    val alsoStopsTvNote: String? = null,
)

@Immutable
internal data class BindControllerOptionUi(
    val slotId: String,
    val name: String,
    val detail: String,
)

@Immutable
internal data class PendingBindControllerPicker(
    val connectionId: String,
    val pcName: String,
    val options: DishList<BindControllerOptionUi>,
)

internal fun MainShellController.handleControllerAndBindingIntent(
    intent: ShellIntent,
    mainUi: MainUiState,
): Boolean {
    when (intent) {
        is ShellIntent.OpenEditBinding -> requestOpenEditBinding(intent.slotId, intent.preselectedHostId)
        ShellIntent.CloseEditBinding -> requestCloseEditBinding()
        ShellIntent.CloseControllerSettingsFromBinding -> closeControllerSettingsFromBinding()
        is ShellIntent.EditBinding -> handleEditBindingIntent(intent.slotId, intent.intent)
        is ShellIntent.BindingPrimary -> handleBindingPrimary(intent.slotId, mainUi)
        is ShellIntent.BindingEdit -> requestOpenEditBinding(intent.slotId)
        is ShellIntent.BindingFix -> handleBindingFix(intent.slotId, mainUi)
        is ShellIntent.BindingContextMenu -> handleBindingContextMenu(intent.slotId, intent.actionId, mainUi)
        is ShellIntent.SelectController -> requestSelectController(intent.slotId)
        is ShellIntent.ControllerPrimary -> handleControllerPrimary(intent.slotId, mainUi)
        is ShellIntent.ControllerFix -> handleControllerFix(intent.slotId, mainUi)
        is ShellIntent.ControllerContextMenu -> handleControllerContextMenu(intent.slotId, intent.actionId, mainUi)
        is ShellIntent.ConfirmContextUnbind -> {
            navViewModel.update { it.copy(pendingContextUnbind = null) }
            performUnbind(intent.slotId, mainUi)
        }
        ShellIntent.DismissContextUnbind -> navViewModel.update { it.copy(pendingContextUnbind = null) }
        ShellIntent.AddController ->
            if (deps.isTelevision) {
                navViewModel.update { it.copy(showTvAddControllerDialog = true) }
            } else {
                deps.nav.toSetupInput()
            }
        ShellIntent.DismissTvAddControllerDialog ->
            navViewModel.update { it.copy(showTvAddControllerDialog = false) }
        ShellIntent.OpenTvBluetoothAccessoryPairing -> {
            navViewModel.update { it.copy(showTvAddControllerDialog = false) }
            deps.nav.openTvBluetoothAccessoryPairing()
        }
        is ShellIntent.Detail -> handleDetailIntent(intent.slotId, intent.intent, mainUi)
        is ShellIntent.SetRemap -> deps.detailViewModel.setRemap(intent.slotId, intent.source, intent.target)
        is ShellIntent.ResetRemaps -> deps.detailViewModel.resetRemaps(intent.slotId)
        ShellIntent.CloseRemap -> {
            if (state.value.toShellNavState().topEntry is com.tinkernorth.dish.composer.ShellEntry.ButtonRemap) {
                dispatchBackStack(com.tinkernorth.dish.composer.ShellNavEvent.PopDetail, skipDirtyGuard = true)
            } else {
                navViewModel.update { it.copy(showingRemapForSlotId = null) }
            }
        }
        else -> return false
    }
    return true
}

internal fun MainShellController.handleControllerPrimary(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi) ?: return
    when (mapControllerCard(row).actionBar?.primaryTarget) {
        ControllerPrimaryTarget.OPEN_BINDING -> requestOpenEditBinding(slotId)
        null -> Unit
    }
}

internal fun MainShellController.handleControllerFix(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi) ?: return
    val fix = mapControllerCard(row).status.fix ?: return
    when (fix.target) {
        ControllerFixTarget.USE_DIRECT -> deps.mainViewModel.setInputPath(slotId, PathChoice.Direct)
        ControllerFixTarget.CHECK_BUTTONS -> deps.nav.toInputInspector(slotId, row.slot.name)
        ControllerFixTarget.OPEN_BINDING -> requestOpenEditBinding(slotId)
    }
}

internal fun MainShellController.handleControllerContextMenu(
    slotId: String,
    actionId: String,
    mainUi: MainUiState,
) {
    when (actionId) {
        MENU_CTRL_OPEN -> requestSelectController(slotId)
        MENU_CTRL_CONFIGURE -> requestOpenEditBinding(slotId)
        MENU_CTRL_FIX -> handleControllerFix(slotId, mainUi)
        MENU_CTRL_PRIMARY -> handleControllerPrimary(slotId, mainUi)
        MENU_CTRL_UNBIND -> requestContextUnbind(slotId, mainUi)
    }
}

internal fun MainShellController.handleDetailIntent(
    slotId: String,
    intent: ControllerDetailIntent,
    mainUi: MainUiState,
) {
    val name = findRow(slotId, mainUi)?.slot?.name.orEmpty()
    val callbacks =
        ControllerDetailCallbacks(
            onOpenBinding = ::openEditBindingFor,
            onOpenButtonRemap = ::openButtonRemapFor,
            onCheckButtons = deps.nav::toInputInspector,
            onOpenSettings = ::openSettingsFromDetail,
            onRequestMicPermission = hooks::requestMicPermission,
            onOpenPadArrange = ::openPadArrangeFromDetail,
        )
    dispatchControllerDetailIntent(
        slotId = slotId,
        controllerName = name,
        intent = intent,
        detailViewModel = deps.detailViewModel,
        callbacks = callbacks,
    )
}

internal fun MainShellController.requestContextUnbind(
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
        MENU_PC_OPEN -> requestSelectConnection(connectionId)
        MENU_PC_PRIMARY -> handleConnectionPrimary(connectionId, connectionsUi)
        MENU_PC_OPEN_MOUSE -> openMouseForConnection(connectionId, connectionsUi)
        MENU_PC_DISCONNECT -> disconnectOrCancelConnection(connectionId, connectionsUi)
        MENU_PC_FORGET -> {
            val (name, boundNames) = resolveBoundNamesForConnection(connectionId, connectionsUi) ?: return
            val screen = screenController?.screens?.screenOf(connectionId)
            val video = screen?.state?.video ?: ScreenPlace.Nowhere
            val tvNote =
                (leavingTvNoteFor(LeavingPcAct.FORGET, video) as? LeavingTvNote.AlsoStopsOn)?.let {
                    deps.context.getString(R.string.dish_also_stops_the_screen_on_s, it.tvName)
                }
            navViewModel.update {
                it.copy(
                    pendingContextForget =
                        PendingForgetPrompt(
                            connectionId = connectionId,
                            pcName = name,
                            boundControllerNames = boundNames,
                            alsoStopsTvNote = tvNote,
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

internal fun resolvePcCardMenuItems(
    context: Context,
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): DishList<DishCardMenuItem> =
    resolveCardMenuItems(pcContextMenuSpecs(pcMenuInputFor(connectionId, connectionsUi)), context::getString).toDishList()
