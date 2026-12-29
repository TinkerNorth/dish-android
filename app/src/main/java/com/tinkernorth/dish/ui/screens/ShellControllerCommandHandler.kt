// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.BindingFixTarget
import com.tinkernorth.dish.ui.main.BindingPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.isAlreadyPromotedSameSlot
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.main.isTwinOfIdentity
import com.tinkernorth.dish.ui.main.mapBindingCard
import com.tinkernorth.dish.ui.main.mapControllerCard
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
    private val pairing: SatellitePairingViewModel get() = sessionVms.pairing

    fun handle(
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
                nav.update { it.copy(pendingContextUnbind = null) }
                performUnbind(intent.slotId, mainUi)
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
    ) {
        val mainUi = viewModels.main.uiState.value
        val eligible = mainUi.slots.filter { !it.isDisconnecting && it.boundConnectionId != connectionId }
        when {
            eligible.isEmpty() -> hostServices.nav.toSetupInput()
            eligible.size == 1 -> requestOpenEditBinding(eligible.first().id, preselectedHostId = connectionId)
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

    private fun handleAddController() {
        if (hostServices.isTelevision) {
            nav.update { it.copy(showTvAddControllerDialog = true) }
        } else {
            hostServices.nav.toSetupInput()
        }
    }

    private fun handleBindingPrimary(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val features = row.slot.boundConnectionId?.let { viewModels.main.currentHostFeatures()[it] }
        when (mapBindingCard(row, hostFeatures = features)?.primaryAction?.target) {
            BindingPrimaryTarget.OPEN_GAMEPAD -> openGamepadFor(slotId, mainUi)
            BindingPrimaryTarget.OPEN_TOUCHPAD -> openTouchpadFor(slotId, mainUi)
            BindingPrimaryTarget.EDIT_BINDING -> requestOpenEditBinding(slotId)
            BindingPrimaryTarget.RETRY_BIND -> viewModels.main.retryBind(slotId)
            null -> requestOpenEditBinding(slotId)
        }
    }

    private fun handleBindingFix(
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
            BindingFixTarget.EDIT_BINDING -> requestOpenEditBinding(slotId)
        }
    }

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

    private fun handleBindingContextMenu(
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

    private val callbackBridge by lazy {
        ShellControllerCallbackBridge(this, viewModels, hostServices, hooks, router)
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

    private fun handleControllerPrimary(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        when (mapControllerCard(row).actionBar?.primaryTarget) {
            ControllerPrimaryTarget.OPEN_BINDING -> requestOpenEditBinding(slotId)
            null -> Unit
        }
    }

    private fun handleControllerFix(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val fix = mapControllerCard(row).status.fix ?: return
        when (fix.target) {
            ControllerFixTarget.USE_DIRECT -> viewModels.main.setInputPath(slotId, PathChoice.Direct)
            ControllerFixTarget.CHECK_BUTTONS -> hostServices.nav.toInputInspector(slotId, row.slot.name)
            ControllerFixTarget.OPEN_BINDING -> requestOpenEditBinding(slotId)
        }
    }

    private fun handleControllerContextMenu(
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

    private fun handleDetailIntent(
        slotId: String,
        intent: ControllerDetailIntent,
        mainUi: MainUiState,
    ) {
        val name = findRow(slotId, mainUi)?.slot?.name.orEmpty()
        dispatchControllerDetailIntent(
            slotId = slotId,
            controllerName = name,
            intent = intent,
            detailViewModel = viewModels.detail,
            callbacks = callbackBridge.controllerDetailCallbacks(),
        )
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

    private fun performUnbind(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi)
        val streaming = row != null && viewModels.detail.detailFor(row).isStreaming
        val token = viewModels.detail.unbindWithUndo(slotId) ?: return
        if (!streaming) hooks.showUnbindUndoToast(token)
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
        performUnbind(slotId, viewModels.main.uiState.value)
        closeEditBindingImmediate()
    }

    private fun findRow(
        slotId: String,
        mainUi: MainUiState,
    ): ControllerRow? = viewModels.main.rowFor(slotId) ?: controllerRowsFrom(mainUi).firstOrNull { it.slot.id == slotId }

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

@Stable
private class ShellControllerCallbackBridge(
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
