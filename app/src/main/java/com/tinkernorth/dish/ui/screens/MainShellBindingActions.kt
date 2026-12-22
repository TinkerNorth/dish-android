// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.BindingFixTarget
import com.tinkernorth.dish.ui.main.BindingPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.main.mapBindingCard

internal fun MainShellController.handleBindingPrimary(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi) ?: return
    val features = row.slot.boundConnectionId?.let { deps.hostFeatures[it] }
    when (mapBindingCard(row, hostFeatures = features)?.primaryAction?.target) {
        BindingPrimaryTarget.OPEN_GAMEPAD -> openGamepadFor(slotId, mainUi)
        BindingPrimaryTarget.OPEN_TOUCHPAD -> openTouchpadFor(slotId, mainUi)
        BindingPrimaryTarget.EDIT_BINDING -> requestOpenEditBinding(slotId)
        BindingPrimaryTarget.RETRY_BIND -> deps.mainViewModel.retryBind(slotId)
        null -> requestOpenEditBinding(slotId)
    }
}

internal fun MainShellController.handleBindingFix(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi) ?: return
    val boundId = row.slot.boundConnectionId
    val features = boundId?.let { deps.hostFeatures[it] }
    val fix = mapBindingCard(row, hostFeatures = features)?.status?.fix ?: return
    when (fix.target) {
        BindingFixTarget.PAIR_HOST -> boundId?.let(::pairHostForBindingFix)
        BindingFixTarget.RECONNECT_HOST -> boundId?.let(deps.hub::reconnectForThePerson)
        BindingFixTarget.USE_DIRECT -> deps.mainViewModel.setInputPath(slotId, PathChoice.Direct)
        BindingFixTarget.ALLOW_MIC -> hooks.requestMicPermission()
        BindingFixTarget.EDIT_BINDING -> requestOpenEditBinding(slotId)
    }
}

private fun MainShellController.pairHostForBindingFix(connectionId: String) {
    val rememberedSat = deps.satellite.remembered().firstOrNull { it.id == connectionId }
    if (rememberedSat != null) {
        openPairing(rememberedSat.toDiscovered())
        return
    }
    val moonlightHost = deps.moonlight.rememberedHost(connectionId)
    if (moonlightHost != null) {
        hooks.pairMoonlight(moonlightHost)
        return
    }
    if (isBluetoothSessionId(connectionId)) {
        hooks.onBlockerAction("bt-stale:$connectionId")
    }
}

internal fun MainShellController.handleBindingContextMenu(
    slotId: String,
    actionId: String,
    mainUi: MainUiState,
) {
    when (actionId) {
        MENU_BINDING_OPEN, MENU_BINDING_EDIT -> requestOpenEditBinding(slotId)
        MENU_BINDING_FIX -> handleBindingFix(slotId, mainUi)
        MENU_BINDING_PRIMARY -> handleBindingPrimary(slotId, mainUi)
        MENU_BINDING_UNBIND -> requestContextUnbind(slotId, mainUi)
    }
}

internal fun MainShellController.handleEditBindingIntent(
    slotId: String,
    intent: EditBindingIntent,
) {
    val callbacks =
        EditBindingCallbacks(
            onOpenControllerSettings = ::openControllerSettingsFromBinding,
            onManageConnections = ::openManageConnectionsFromBinding,
            onCustomConnection = ::openCustomConnectionFromBinding,
            onRequestMicPermission = hooks::requestMicPermission,
            onOpenGamepad = ::openGamepadForLive,
            onOpenTouchpad = ::openTouchpadForLive,
            onUnbindConfirmed = ::unbindAndCloseEditBinding,
        )
    dispatchEditBindingIntent(
        slotId = slotId,
        intent = intent,
        detailViewModel = deps.detailViewModel,
        bindingViewModel = deps.bindingViewModel,
        callbacks = callbacks,
    )
}

private fun MainShellController.unbindAndCloseEditBinding(slotId: String) {
    performUnbind(slotId, deps.mainViewModel.uiState.value)
    closeEditBindingImmediate()
}

internal fun MainShellController.startBindControllerToConnection(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val mainUi = deps.mainViewModel.uiState.value
    val eligible = mainUi.slots.filter { !it.isDisconnecting && it.boundConnectionId != connectionId }
    when {
        eligible.isEmpty() -> deps.nav.toSetupInput()
        eligible.size == 1 -> requestOpenEditBinding(eligible.first().id, preselectedHostId = connectionId)
        else -> {
            val pcName =
                resolveBoundNamesForConnection(connectionId, connectionsUi)?.first
                    ?: deps.hub.summary(connectionId)?.label
                    ?: connectionId
            val options =
                eligible
                    .map { slot ->
                        val host = slot.boundStatus?.label
                        val detail =
                            when {
                                host == null -> deps.context.getString(R.string.dish_not_bound)
                                isSlotStreaming(slot.boundStatus, mainUi.slotAssignments[slot.id]) ->
                                    deps.context.getString(
                                        R.string.card_prefix_and_name,
                                        deps.context.getString(R.string.dish_streaming),
                                        host,
                                    )
                                else ->
                                    deps.context.getString(
                                        R.string.card_prefix_and_name,
                                        deps.context.getString(R.string.dish_waiting),
                                        host,
                                    )
                            }
                        BindControllerOptionUi(slotId = slot.id, name = slot.name, detail = detail)
                    }.toDishList()
            navViewModel.update {
                it.copy(
                    pendingBindControllerPicker =
                        PendingBindControllerPicker(
                            connectionId = connectionId,
                            pcName = pcName,
                            options = options,
                        ),
                )
            }
        }
    }
}

internal fun MainShellController.openEditAddressForConnection(connectionId: String) {
    val satPrefill = deps.connectionsViewModel.rememberedSatelliteAddressPrefill(connectionId)
    if (satPrefill != null) {
        openAddAddressSheet(
            AddAddressPrefill(
                kind = AddHostTargetKind.SATELLITE,
                host = satPrefill.first,
                udpPort = satPrefill.second,
                editingConnectionId = connectionId,
            ),
        )
        return
    }
    val moonPrefill = deps.connectionsViewModel.rememberedMoonlightAddressPrefill(connectionId)
    if (moonPrefill != null) {
        openAddAddressSheet(
            AddAddressPrefill(
                kind = AddHostTargetKind.MOONLIGHT,
                host = moonPrefill,
                editingConnectionId = connectionId,
            ),
        )
    }
}

internal fun resolveBindingCardMenuItems(
    context: Context,
    row: ControllerRow,
    hostFeatures: HostFeatureSet? = null,
): DishList<DishCardMenuItem> {
    val input = bindingMenuInputFor(row, hostFeatures) ?: return emptyDishList()
    return resolveCardMenuItems(bindingContextMenuSpecs(input), context::getString).toDishList()
}

internal fun resolveControllerCardMenuItems(
    context: Context,
    row: ControllerRow,
): DishList<DishCardMenuItem> =
    resolveCardMenuItems(controllerContextMenuSpecs(controllerMenuInputFor(row)), context::getString).toDishList()
