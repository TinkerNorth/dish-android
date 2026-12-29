// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.BindingFixTarget
import com.tinkernorth.dish.ui.main.BindingPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.main.mapBindingCard
import com.tinkernorth.dish.ui.main.mapControllerCard

@Stable
internal class ShellControllerCardActions(
    private val handler: ShellControllerCommandHandler,
    private val viewModels: MainShellViewModels,
    private val sessionVms: MainShellSessionViewModels,
    private val hostServices: ShellHostServices,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
) {
    private val nav: MainShellNavigationViewModel get() = sessionVms.nav
    private val pairing: SatellitePairingViewModel get() = sessionVms.pairing

    fun handleBindingPrimary(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val features = row.slot.boundConnectionId?.let { viewModels.main.currentHostFeatures()[it] }
        when (mapBindingCard(row, hostFeatures = features)?.primaryAction?.target) {
            BindingPrimaryTarget.OPEN_GAMEPAD -> handler.openGamepadFor(slotId, mainUi)
            BindingPrimaryTarget.OPEN_TOUCHPAD -> handler.openTouchpadFor(slotId, mainUi)
            BindingPrimaryTarget.EDIT_BINDING -> handler.requestOpenEditBinding(slotId)
            BindingPrimaryTarget.RETRY_BIND -> viewModels.main.retryBind(slotId)
            null -> handler.requestOpenEditBinding(slotId)
        }
    }

    fun handleBindingFix(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val boundId = row.slot.boundConnectionId
        val features = boundId?.let { viewModels.main.currentHostFeatures()[it] }
        val fix = mapBindingCard(row, hostFeatures = features)?.status?.fix ?: return
        when (fix.target) {
            BindingFixTarget.PAIR_HOST -> boundId?.let(::pairHostForBindingFix)
            BindingFixTarget.RECONNECT_HOST -> boundId?.let(hostServices.hub::reconnectForThePerson)
            BindingFixTarget.USE_DIRECT -> viewModels.main.setInputPath(slotId, PathChoice.Direct)
            BindingFixTarget.ALLOW_MIC -> hooks.requestMicPermission()
            BindingFixTarget.EDIT_BINDING -> handler.requestOpenEditBinding(slotId)
        }
    }

    fun handleBindingContextMenu(
        slotId: String,
        actionId: String,
        mainUi: MainUiState,
    ) {
        when (actionId) {
            MENU_BINDING_OPEN, MENU_BINDING_EDIT -> handler.requestOpenEditBinding(slotId)
            MENU_BINDING_FIX -> handleBindingFix(slotId, mainUi)
            MENU_BINDING_PRIMARY -> handleBindingPrimary(slotId, mainUi)
            MENU_BINDING_UNBIND -> requestContextUnbind(slotId, mainUi)
        }
    }

    fun handleControllerPrimary(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        when (mapControllerCard(row).actionBar?.primaryTarget) {
            ControllerPrimaryTarget.OPEN_BINDING -> handler.requestOpenEditBinding(slotId)
            null -> Unit
        }
    }

    fun handleControllerFix(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val fix = mapControllerCard(row).status.fix ?: return
        when (fix.target) {
            ControllerFixTarget.USE_DIRECT -> viewModels.main.setInputPath(slotId, PathChoice.Direct)
            ControllerFixTarget.CHECK_BUTTONS -> hostServices.nav.toInputInspector(slotId, row.slot.name)
            ControllerFixTarget.OPEN_BINDING -> handler.requestOpenEditBinding(slotId)
        }
    }

    fun handleControllerContextMenu(
        slotId: String,
        actionId: String,
        mainUi: MainUiState,
    ) {
        when (actionId) {
            MENU_CTRL_OPEN -> handler.requestSelectController(slotId)
            MENU_CTRL_CONFIGURE -> handler.requestOpenEditBinding(slotId)
            MENU_CTRL_FIX -> handleControllerFix(slotId, mainUi)
            MENU_CTRL_PRIMARY -> handleControllerPrimary(slotId, mainUi)
            MENU_CTRL_UNBIND -> requestContextUnbind(slotId, mainUi)
        }
    }

    fun performUnbind(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi)
        val streaming = row != null && viewModels.detail.detailFor(row).isStreaming
        val token = viewModels.detail.unbindWithUndo(slotId) ?: return
        if (!streaming) hooks.showUnbindUndoToast(token)
    }

    fun startBindControllerToConnection(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val mainUi = viewModels.main.uiState.value
        val eligible = mainUi.slots.filter { !it.isDisconnecting && it.boundConnectionId != connectionId }
        when {
            eligible.isEmpty() -> hostServices.nav.toSetupInput()
            eligible.size == 1 -> handler.requestOpenEditBinding(eligible.first().id, preselectedHostId = connectionId)
            else -> {
                val pcName =
                    resolveBoundNamesForConnection(connectionId, connectionsUi)?.first
                        ?: hostServices.hub.summary(connectionId)?.label
                        ?: connectionId
                val options =
                    eligible
                        .map { slot ->
                            val host = slot.boundStatus?.label
                            val detail =
                                when {
                                    host == null -> platform.string(R.string.dish_not_bound)
                                    isSlotStreaming(slot.boundStatus, mainUi.slotAssignments[slot.id]) ->
                                        platform.string(R.string.card_prefix_and_name, platform.string(R.string.dish_streaming), host)
                                    else ->
                                        platform.string(R.string.card_prefix_and_name, platform.string(R.string.dish_waiting), host)
                                }
                            BindControllerOptionUi(slotId = slot.id, name = slot.name, detail = detail)
                        }.toDishList()
                nav.update {
                    it.copy(pendingBindControllerPicker = PendingBindControllerPicker(connectionId, pcName, options))
                }
            }
        }
    }

    fun findRow(
        slotId: String,
        mainUi: MainUiState,
    ): ControllerRow? = viewModels.main.rowFor(slotId) ?: controllerRowsFrom(mainUi).firstOrNull { it.slot.id == slotId }

    private fun pairHostForBindingFix(connectionId: String) {
        val rememberedSat = hostServices.satellite.remembered().firstOrNull { it.id == connectionId }
        if (rememberedSat != null) {
            pairing.openPairing(rememberedSat.toDiscovered())
            return
        }
        val moonlightHost = hostServices.moonlight.rememberedHost(connectionId)
        if (moonlightHost != null) {
            hooks.pairMoonlight(moonlightHost)
            return
        }
        if (isBluetoothSessionId(connectionId)) {
            hooks.onBlockerAction("bt-stale:$connectionId")
        }
    }

    private fun requestContextUnbind(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val detail = viewModels.detail.detailFor(row)
        if (detail.isStreaming) {
            nav.update {
                it.copy(
                    pendingContextUnbind =
                        PendingUnbindPrompt(slotId, row.slot.name, detail.boundHostLabel.orEmpty()),
                )
            }
        } else {
            performUnbind(slotId, mainUi)
        }
    }
}

@Stable
internal class ShellControllerCallbackBridge(
    private val handler: ShellControllerCommandHandler,
    private val viewModels: MainShellViewModels,
    private val hostServices: ShellHostServices,
    private val hooks: MainShellActivityHooks,
    private val router: ShellNavBridge,
) {
    fun editBindingCallbacks(): EditBindingCallbacks =
        EditBindingCallbacks(
            onOpenControllerSettings = handler::openControllerSettingsFromBinding,
            onManageConnections = ::openManageConnections,
            onCustomConnection = ::openCustomConnection,
            onRequestMicPermission = hooks::requestMicPermission,
            onOpenGamepad = ::openGamepadForLive,
            onOpenTouchpad = ::openTouchpadForLive,
            onUnbindConfirmed = handler::unbindAndCloseEditBinding,
        )

    fun controllerDetailCallbacks(): ControllerDetailCallbacks =
        ControllerDetailCallbacks(
            onOpenBinding = ::openEditBindingFor,
            onOpenButtonRemap = handler::openButtonRemap,
            onCheckButtons = hostServices.nav::toInputInspector,
            onOpenSettings = ::openSettingsFromDetail,
            onRequestMicPermission = hooks::requestMicPermission,
            onOpenPadArrange = ::openPadArrangeFromDetail,
        )

    private fun openEditBindingFor(slotId: String) = handler.requestOpenEditBinding(slotId)

    private fun openManageConnections() = handler.pushCrossTab(DishPlace.CONNECTIONS)

    private fun openCustomConnection() = router.openAddAddressSheet()

    private fun openGamepadForLive(slotId: String) = handler.openGamepadFor(slotId, viewModels.main.uiState.value)

    private fun openTouchpadForLive(slotId: String) = handler.openTouchpadFor(slotId, viewModels.main.uiState.value)

    private fun openSettingsFromDetail() = handler.pushCrossTab(DishPlace.SETTINGS)

    private fun openPadArrangeFromDetail() = hostServices.nav.toPadArrange(viewModels.detail.padArrangeSkin())
}
