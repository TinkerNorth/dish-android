// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.isAlreadyPromotedSameSlot
import com.tinkernorth.dish.ui.main.isTwinOfIdentity
import com.tinkernorth.dish.ui.main.refreshedWith

@Stable
internal class ShellControllerCommandHandler(
    private val viewModels: MainShellViewModels,
    private val sessionVms: MainShellSessionViewModels,
    private val hostServices: ShellHostServices,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
    private val router: ShellNavBridge,
    private val isShowingPictureHere: (String) -> Boolean,
) {
    private val nav: MainShellNavigationViewModel get() = sessionVms.nav

    private val cardActions by lazy {
        ShellControllerCardActions(this, viewModels, sessionVms, hostServices, hooks, platform)
    }

    private val callbackBridge by lazy {
        ShellControllerCallbackBridge(this, viewModels, hostServices, hooks, router)
    }

    fun handle(
        intent: ShellIntent,
        mainUi: MainUiState,
    ): Boolean {
        when (intent) {
            is ShellIntent.OpenEditBinding -> requestOpenEditBinding(intent.slotId, intent.preselectedHostId)
            ShellIntent.CloseEditBinding -> requestCloseEditBinding()
            ShellIntent.CloseControllerSettingsFromBinding -> closeControllerSettingsFromBinding()
            is ShellIntent.EditBinding -> handleEditBindingIntent(intent.slotId, intent.intent)
            is ShellIntent.BindingPrimary -> cardActions.handleBindingPrimary(intent.slotId, mainUi)
            is ShellIntent.BindingEdit -> requestOpenEditBinding(intent.slotId)
            is ShellIntent.BindingFix -> cardActions.handleBindingFix(intent.slotId, mainUi)
            is ShellIntent.BindingContextMenu -> cardActions.handleBindingContextMenu(intent.slotId, intent.actionId, mainUi)
            is ShellIntent.SelectController -> requestSelectController(intent.slotId)
            is ShellIntent.ControllerPrimary -> cardActions.handleControllerPrimary(intent.slotId, mainUi)
            is ShellIntent.ControllerFix -> cardActions.handleControllerFix(intent.slotId, mainUi)
            is ShellIntent.ControllerContextMenu -> cardActions.handleControllerContextMenu(intent.slotId, intent.actionId, mainUi)
            is ShellIntent.ConfirmContextUnbind -> {
                nav.update { it.copy(pendingContextUnbind = null) }
                cardActions.performUnbind(intent.slotId, mainUi)
            }
            ShellIntent.DismissContextUnbind -> nav.update { it.copy(pendingContextUnbind = null) }
            ShellIntent.AddController -> handleAddController()
            ShellIntent.DismissTvAddControllerDialog -> nav.update { it.copy(showTvAddControllerDialog = false) }
            ShellIntent.OpenTvBluetoothAccessoryPairing -> {
                nav.update { it.copy(showTvAddControllerDialog = false) }
                hostServices.nav.openTvBluetoothAccessoryPairing()
            }
            is ShellIntent.Detail -> handleDetailIntent(intent.slotId, intent.intent, mainUi)
            is ShellIntent.SetRemap -> viewModels.detail.setRemap(intent.slotId, intent.source, intent.target)
            is ShellIntent.ResetRemaps -> viewModels.detail.resetRemaps(intent.slotId)
            ShellIntent.CloseRemap -> closeButtonRemap()
            else -> return false
        }
        return true
    }

    fun requestOpenEditBinding(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val current = nav.state.value
        val identity = current.editingBindingIdentity
        val matchesCurrentEditing =
            current.editingBindingSlotId == slotId ||
                (identity != null && isTwinOfIdentity(identity, slotId, viewModels.detail.devices.value))
        if (current.editingBindingSlotId != null && preselectedHostId == null && matchesCurrentEditing) {
            if (current.showingControllerSettingsFromBinding) closeControllerSettingsFromBinding()
            if (current.editingBindingSlotId != slotId) reconcileEditBindingTwinSlot(slotId)
            return
        }
        if (router.isEditBindingDirty() && current.editingBindingSlotId != slotId) {
            nav.update { it.copy(pendingNavigation = ShellIntent.OpenEditBinding(slotId, preselectedHostId)) }
            return
        }
        openEditBindingImmediate(slotId, preselectedHostId)
    }

    fun openEditBindingImmediate(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val identity = viewModels.detail.identityFor(slotId)
        if (preselectedHostId != null) {
            viewModels.binding.load(slotId, preselectedHostId = preselectedHostId)
        } else {
            viewModels.binding.loadOrFollow(slotId)
        }
        dispatchNav(
            ShellNavEvent.PushDetail(ShellEntry.EditBinding(slotId = slotId, preselectedHostId = preselectedHostId)),
            skipDirtyGuard = true,
        )
        nav.update { it.copy(editingBindingIdentity = identity) }
    }

    fun requestCloseEditBinding() {
        if (router.isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.CloseEditBinding) }
            return
        }
        closeEditBindingImmediate()
    }

    fun closeEditBindingImmediate() {
        viewModels.binding.clear()
        dispatchNav(ShellNavEvent.PopDetail, skipDirtyGuard = true)
        nav.update { it.copy(editingBindingIdentity = null) }
    }

    fun requestSelectController(slotId: String?) {
        if (router.isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.SelectController(slotId)) }
            return
        }
        val current = nav.state.value
        val identity = current.selectedControllerIdentity
        if (slotId != null && identity != null && isTwinOfIdentity(identity, slotId, viewModels.detail.devices.value)) {
            if (current.editingBindingSlotId != null) closeEditBindingImmediate()
            reconcileTwinSlot(slotId)
            if (current.place != DishPlace.CONTROLLERS) router.navigatePlace(DishPlace.CONTROLLERS)
            return
        }
        selectControllerImmediate(slotId)
    }

    fun selectControllerImmediate(slotId: String?) {
        if (nav.state.value.editingBindingSlotId != null) viewModels.binding.clear()
        if (slotId == null) {
            if (nav.state.value
                    .toShellNavState()
                    .topEntry is ShellEntry.ControllerDetail
            ) {
                dispatchNav(ShellNavEvent.PopDetail, skipDirtyGuard = true)
            } else {
                nav.update {
                    it.copy(
                        selectedSlotId = null,
                        selectedControllerIdentity = null,
                        editingBindingSlotId = null,
                        editingBindingIdentity = null,
                        showingControllerSettingsFromBinding = false,
                        showingRemapForSlotId = null,
                        pendingNavigation = null,
                    )
                }
            }
            return
        }
        val identity = viewModels.detail.identityFor(slotId)
        dispatchNav(ShellNavEvent.PushDetail(ShellEntry.ControllerDetail(slotId)), skipDirtyGuard = true)
        nav.update { it.copy(selectedControllerIdentity = identity) }
    }

    fun reconcileTwinSlot(newSlotId: String) {
        val nextIdentity = refreshedIdentityFor(nav.state.value.selectedControllerIdentity, newSlotId)
        nav.reconcileTwinSlot(newSlotId, nextIdentity)
    }

    fun reconcileEditBindingTwinSlot(newSlotId: String) {
        viewModels.binding.loadOrFollow(newSlotId)
        val nextIdentity = refreshedIdentityFor(nav.state.value.editingBindingIdentity, newSlotId)
        nav.reconcileEditBindingTwinSlot(newSlotId, nextIdentity)
    }

    fun openButtonRemap(slotId: String) {
        dispatchNav(ShellNavEvent.PushDetail(ShellEntry.ButtonRemap(slotId)), skipDirtyGuard = true)
    }

    fun closeControllerSettingsFromBinding() {
        if (nav.state.value
                .toShellNavState()
                .topEntry is ShellEntry.ControllerDetail
        ) {
            dispatchNav(ShellNavEvent.PopDetail, skipDirtyGuard = true)
        } else {
            nav.update { it.copy(showingControllerSettingsFromBinding = false, showingRemapForSlotId = null) }
        }
    }

    fun startBindControllerToConnection(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) = cardActions.startBindControllerToConnection(connectionId, connectionsUi)

    fun openGamepadFor(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val cid =
            mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: run {
                hostServices.notifications.info(
                    glyph = R.drawable.ic_gamepad,
                    title = platform.string(R.string.notif_bind_first_title),
                    key = "bind-first",
                )
                return
            }
        if (isShowingPictureHere(cid)) {
            hostServices.nav.toPlaySurface(connectionId = cid, initialLayer = PlayLayer.GAMEPAD)
        } else {
            hostServices.nav.toGamepad(connectionId = cid, skin = viewModels.main.gamepadSkinFor(slotId))
        }
    }

    fun openTouchpadFor(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val cid = mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: return
        if (mainUi.pointerBySlot[slotId]?.touchpadOpenable != true) return
        if (isShowingPictureHere(cid)) {
            hostServices.nav.toPlaySurface(connectionId = cid, initialLayer = PlayLayer.TOUCHPAD)
        } else {
            hostServices.nav.toTouchpad(connectionId = cid, slotId = slotId)
        }
    }

    internal fun openControllerSettingsFromBinding(slotId: String) {
        val activeSlot =
            nav.state.value.editingBindingSlotId
                ?.takeIf(String::isNotBlank) ?: slotId
        dispatchNav(ShellNavEvent.PushDetail(ShellEntry.ControllerDetail(activeSlot)), skipDirtyGuard = true)
    }

    internal fun pushCrossTab(place: DishPlace) {
        if (nav.pushCrossTabFromDetail(place, router.isEditBindingDirty())) {
            router.notifyPlayNavigationChanged()
        }
    }

    internal fun unbindAndCloseEditBinding(slotId: String) {
        cardActions.performUnbind(slotId, viewModels.main.uiState.value)
        closeEditBindingImmediate()
    }

    private fun handleAddController() {
        if (hostServices.isTelevision) {
            nav.update { it.copy(showTvAddControllerDialog = true) }
        } else {
            hostServices.nav.toSetupInput()
        }
    }

    private fun handleEditBindingIntent(
        slotId: String,
        intent: EditBindingIntent,
    ) {
        dispatchEditBindingIntent(
            slotId = slotId,
            intent = intent,
            detailViewModel = viewModels.detail,
            bindingViewModel = viewModels.binding,
            callbacks = callbackBridge.editBindingCallbacks(),
        )
    }

    private fun handleDetailIntent(
        slotId: String,
        intent: ControllerDetailIntent,
        mainUi: MainUiState,
    ) {
        val name =
            cardActions
                .findRow(slotId, mainUi)
                ?.slot
                ?.name
                .orEmpty()
        dispatchControllerDetailIntent(
            slotId = slotId,
            controllerName = name,
            intent = intent,
            detailViewModel = viewModels.detail,
            callbacks = callbackBridge.controllerDetailCallbacks(),
        )
    }

    private fun closeButtonRemap() {
        if (nav.state.value
                .toShellNavState()
                .topEntry is ShellEntry.ButtonRemap
        ) {
            dispatchNav(ShellNavEvent.PopDetail, skipDirtyGuard = true)
        } else {
            nav.update { it.copy(showingRemapForSlotId = null) }
        }
    }

    private fun refreshedIdentityFor(
        existing: LogicalControllerIdentity?,
        newSlotId: String,
    ): LogicalControllerIdentity {
        val dev = newSlotId.toIntOrNull()?.let { viewModels.detail.devices.value[it] }
        val keepPromotedUsb =
            dev != null &&
                isAlreadyPromotedSameSlot(existing, newSlotId, dev) &&
                viewModels.detail.hasLiveUsbModelFor(newSlotId)
        val hasInlineTwin = keepPromotedUsb || (dev != null && viewModels.detail.hasInlineUsbTwinFor(newSlotId))
        return existing?.refreshedWith(newSlotId, dev, hasInlineTwin) ?: viewModels.detail.identityFor(newSlotId)
    }

    private fun dispatchNav(
        event: ShellNavEvent,
        skipDirtyGuard: Boolean = false,
    ) {
        val result =
            nav.dispatchBackStack(
                event = event,
                editBindingDirty = router.isEditBindingDirty(),
                isTelevision = hostServices.isTelevision,
                skipDirtyGuard = skipDirtyGuard,
            )
        if (result.clearedEditBinding) viewModels.binding.clear()
        router.notifyPlayNavigationChanged()
    }
}
