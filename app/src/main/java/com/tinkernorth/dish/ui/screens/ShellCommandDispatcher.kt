// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEffect
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Stable
internal class MainShellSessionViewModels(
    val nav: MainShellNavigationViewModel,
    val pairing: SatellitePairingViewModel,
    val playSheets: PlaySheetsViewModel? = null,
    val appLibrary: AppLibraryViewModel? = null,
)

@Stable
internal class ShellHostServices(
    val satellite: SatelliteConnectionManager,
    val moonlight: MoonlightConnectionManager,
    val btRegistry: BluetoothGamepadRegistry,
    val hub: ConnectionCoordinator,
    val notifications: DishNotifications,
    val nav: DishNavigator,
    val isTelevision: Boolean = false,
    val localNetworkNeedsPermission: StateFlow<Boolean> = MutableStateFlow(false),
)

@Stable
internal class ShellScreenServices(
    val screenController: ScreenController? = null,
    val streamSettings: StreamSettingsRepository? = null,
    val viewerDeviceSource: ViewerDeviceSource? = null,
)

@Stable
internal interface ShellNavBridge {
    fun isEditBindingDirty(): Boolean

    fun notifyPlayNavigationChanged()

    fun selectConnection(
        connectionId: String?,
        scrollToScreenAndSound: Boolean = false,
    )

    fun openEditBinding(
        slotId: String,
        preselectedHostId: String? = null,
    )

    fun openAddAddressSheet(prefill: AddAddressPrefill? = null)

    fun openAppLibrary(connectionId: String)

    fun openPcStreamQuality(connectionId: String)

    fun navigatePlace(place: DishPlace)

    fun dispatch(intent: ShellIntent)
}

/**
 * Stateless, `@Stable` command dispatcher replacing the former 23-file `MainShellController`.
 * Routes pure [ShellIntent]s to owning `@HiltViewModel`s and cohesive non-extension domain handlers.
 */
@Stable
internal class ShellCommandDispatcher(
    private val viewModels: MainShellViewModels,
    private val sessionVms: MainShellSessionViewModels,
    private val hostServices: ShellHostServices,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
    private val screenServices: ShellScreenServices? = null,
) : ShellNavBridge {
    private val nav: MainShellNavigationViewModel get() = sessionVms.nav
    private val pairing: SatellitePairingViewModel get() = sessionVms.pairing

    private val playHandler: ShellPlayCommandHandler =
        ShellPlayCommandHandler(
            viewModels = viewModels,
            sessionVms = sessionVms,
            hostServices = hostServices,
            screenServices = screenServices,
            hooks = hooks,
            platform = platform,
            router = this,
            connectionPrimary = ::delegateConnectionPrimary,
            pairAgain = ::delegatePairAgain,
        )

    private val controllerHandler: ShellControllerCommandHandler =
        ShellControllerCommandHandler(
            viewModels = viewModels,
            sessionVms = sessionVms,
            hostServices = hostServices,
            hooks = hooks,
            platform = platform,
            router = this,
            isShowingPictureHere = playHandler::isShowingPictureHere,
        )

    private val connectionHandler: ShellConnectionCommandHandler =
        ShellConnectionCommandHandler(
            viewModels = viewModels,
            sessionVms = sessionVms,
            hostServices = hostServices,
            screenServices = screenServices,
            hooks = hooks,
            platform = platform,
            router = this,
            controllerHandler = controllerHandler,
            playHandler = playHandler,
        )

    private val deepLinkDispatcher: ShellDeepLinkDispatcher =
        ShellDeepLinkDispatcher(
            viewModels = viewModels,
            nav = nav,
            hostServices = hostServices,
            hooks = hooks,
            platform = platform,
            router = this,
            controllerHandler = controllerHandler,
            connectionHandler = connectionHandler,
        )

    val state: StateFlow<ShellNavigationState> get() = nav.state

    override fun isEditBindingDirty(): Boolean = nav.state.value.editingBindingSlotId != null && viewModels.binding.ui.value.isDirty

    override fun notifyPlayNavigationChanged() = playHandler.notifyPlayNavigationChanged()

    override fun selectConnection(
        connectionId: String?,
        scrollToScreenAndSound: Boolean,
    ) {
        if (isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.SelectConnection(connectionId, scrollToScreenAndSound)) }
            return
        }
        selectConnectionImmediate(connectionId, scrollToScreenAndSound)
    }

    override fun openEditBinding(
        slotId: String,
        preselectedHostId: String?,
    ) = controllerHandler.requestOpenEditBinding(slotId, preselectedHostId)

    override fun openAddAddressSheet(prefill: AddAddressPrefill?) {
        nav.update { it.copy(showAddAddressSheet = true, addAddressPrefill = prefill) }
    }

    override fun openAppLibrary(connectionId: String) {
        dispatchNav(ShellNavEvent.PushDetail(ShellEntry.AppLibrary(connectionId)))
        screenServices?.screenController?.refreshAsync(connectionId)
    }

    override fun openPcStreamQuality(connectionId: String) {
        nav.update { it.copy(streamQualityConnectionId = connectionId) }
    }

    override fun navigatePlace(place: DishPlace) {
        if (isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        applyPlaceSwitch(place)
    }

    override fun dispatch(intent: ShellIntent) = handle(intent)

    fun handle(intent: ShellIntent) {
        if (handleChromeIntent(intent)) return
        if (controllerHandler.handle(intent, viewModels.main.uiState.value)) return
        if (handleConnectionAndPlayIntent(intent, viewModels.connections.ui.value)) return
        handlePairingOrSettingsIntent(intent)
    }

    fun queuePendingDeepLink(deepLink: DishDeepLink) = nav.queuePendingDeepLink(deepLink)

    fun replayPendingDeepLink(
        pending: PendingDeepLink,
        mainUi: MainUiState,
        connectionsUi: ConnectionsUiState,
    ) {
        if (!nav.consumePendingDeepLink(pending)) return
        deepLinkDispatcher.dispatch(pending.link, mainUi, connectionsUi)
    }

    fun reconcileTwinSlot(newSlotId: String) = controllerHandler.reconcileTwinSlot(newSlotId)

    fun reconcileEditBindingTwinSlot(newSlotId: String) = controllerHandler.reconcileEditBindingTwinSlot(newSlotId)

    fun openButtonRemap(slotId: String) = controllerHandler.openButtonRemap(slotId)

    fun pruneStaleNavigationEntities(
        knownSlotIds: Set<String>,
        knownConnectionIds: Set<String>,
    ) {
        if (nav.pruneStaleEntities(knownSlotIds, knownConnectionIds, hostServices.isTelevision)) {
            viewModels.binding.clear()
        }
        notifyPlayNavigationChanged()
    }

    suspend fun submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult =
        connectionHandler.submitManualSatellite(address)

    suspend fun submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult =
        connectionHandler.submitManualMoonlight(hostPort)

    fun buildPlayAutoBindContext(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ): PlayAutoBindContext = playHandler.buildPlayAutoBindContext(connectionId, connectionsUi)

    fun handlePlayTile(
        connectionId: String,
        appId: String,
        connectionsUi: ConnectionsUiState,
    ) = playHandler.handlePlayTile(connectionId, appId, connectionsUi)

    private fun handleChromeIntent(intent: ShellIntent): Boolean {
        when (intent) {
            is ShellIntent.SelectPlace -> requestPlaceSwitch(intent.place)
            ShellIntent.NavigateBack -> handleKeyboardBack()
            is ShellIntent.OpenDeepLink ->
                deepLinkDispatcher.dispatch(intent.deepLink, viewModels.main.uiState.value, viewModels.connections.ui.value)
            ShellIntent.ConfirmDiscardNavigation -> confirmDiscardAndNavigate()
            ShellIntent.DismissDiscardNavigation -> nav.update { it.copy(pendingNavigation = null) }
            is ShellIntent.OpenSessionMouse -> connectionHandler.openMouseForConnection(intent.connectionId)
            ShellIntent.DimNow -> hooks.performSessionAction(ShellSessionAction.DimNow)
            ShellIntent.FloatTile -> hooks.performSessionAction(ShellSessionAction.FloatTile)
            ShellIntent.KeepInBackground -> hooks.performSessionAction(ShellSessionAction.Background)
            ShellIntent.ToggleMicMute -> hooks.performSessionAction(ShellSessionAction.ToggleMicMute)
            ShellIntent.OpenUpdateDownload -> connectionHandler.openUpdateDownload()
            ShellIntent.DismissUpdateChip -> nav.update { it.copy(updateChipDismissed = true) }
            else -> return false
        }
        return true
    }

    private fun handleConnectionAndPlayIntent(
        intent: ShellIntent,
        connectionsUi: ConnectionsUiState,
    ): Boolean {
        when (intent) {
            ShellIntent.ScanConnections -> {
                hooks.requestConnectionDiscovery(promptPermissionOnly = false)
                screenServices?.screenController?.refreshAllConnected()
            }
            ShellIntent.RequestLocalNetworkPermission -> hooks.requestConnectionDiscovery(promptPermissionOnly = true)
            ShellIntent.OpenAppSettings -> hooks.openAppSettings()
            ShellIntent.OpenAddAddressSheet -> openAddAddressSheet()
            ShellIntent.DismissAddAddressSheet -> nav.update { it.copy(showAddAddressSheet = false, addAddressPrefill = null) }
            ShellIntent.AddBluetoothHost -> if (!hostServices.isTelevision) hooks.addBluetoothHost()
            ShellIntent.OpenGetSatellite ->
                hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        platform.string(R.string.url_github),
                        platform.string(R.string.connections_get_satellite),
                    ),
                )
            is ShellIntent.BlockerAction -> hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection ->
                selectConnection(intent.connectionId, scrollToScreenAndSound = intent.scrollToScreenAndSound && intent.connectionId != null)
            is ShellIntent.PlayTile -> playHandler.handlePlayTile(intent.connectionId, intent.appId, connectionsUi)
            is ShellIntent.PlaySoundToggle -> playHandler.handlePlaySoundToggle(intent.connectionId, intent.currentlyOn)
            is ShellIntent.PlayStop -> playHandler.handlePlayStop(intent.connectionId)
            is ShellIntent.PlayFix -> playHandler.handlePlayFix(intent.connectionId, connectionsUi)
            is ShellIntent.PlayContextMenu -> playHandler.handlePlayContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.OpenPlayDestination -> playHandler.handleOpenPlayDestination(intent.connectionId)
            is ShellIntent.PlayLiveAction -> playHandler.handlePlayLiveAction(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.RefreshPlayHost -> screenServices?.screenController?.refreshAsync(intent.connectionId)
            is ShellIntent.OpenAppLibrary -> openAppLibrary(intent.connectionId)
            ShellIntent.CloseAppLibrary -> closeAppLibrary()
            is ShellIntent.OpenPcStreamQuality -> openPcStreamQuality(intent.connectionId)
            ShellIntent.DismissPcStreamQuality -> nav.update { it.copy(streamQualityConnectionId = null) }
            is ShellIntent.ConnectionPrimary -> connectionHandler.handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> selectConnection(intent.connectionId)
            is ShellIntent.PcContextMenu -> connectionHandler.handlePcContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.ConfirmContextForget -> connectionHandler.confirmForgetConnection(intent.connectionId)
            ShellIntent.DismissContextForget -> nav.update { it.copy(pendingContextForget = null) }
            is ShellIntent.PcDetail -> connectionHandler.handlePcDetail(intent.connectionId, intent.intent, connectionsUi)
            ShellIntent.DismissBindControllerPicker -> nav.update { it.copy(pendingBindControllerPicker = null) }
            is ShellIntent.SelectBindControllerFromPicker ->
                controllerHandler.requestOpenEditBinding(intent.slotId, preselectedHostId = intent.connectionId)
            ShellIntent.DismissPairRelay -> nav.update { it.copy(pendingPairRelay = null) }
            ShellIntent.OpenPcFromPairRelay -> connectionHandler.openPcFromPairRelay(connectionsUi)
            ShellIntent.CopyPairRelayCode -> connectionHandler.copyPairRelayCode()
            else -> return false
        }
        return true
    }

    private fun handlePairingOrSettingsIntent(intent: ShellIntent) {
        when (intent) {
            is ShellIntent.SubmitPairingPin -> pairing.submitPin(intent.pin)
            ShellIntent.RetryPairingApproval -> pairing.retryApproval()
            is ShellIntent.SaveDeviceName -> viewModels.settings.setDeviceName(intent.name)
            ShellIntent.DismissPairingSheet -> pairing.dismiss()
            is ShellIntent.Settings -> connectionHandler.handleSettingsIntent(intent.intent)
            else -> Unit
        }
    }

    private fun requestPlaceSwitch(place: DishPlace) {
        val current = nav.state.value
        if (isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        if (place == current.place) {
            if (current.editingBindingSlotId != null) {
                controllerHandler.closeEditBindingImmediate()
                return
            }
            val transition = dispatchNav(ShellNavEvent.SelectTab(current.place.toShellPlace()), skipDirtyGuard = true)
            if (transition.effect == ShellNavEffect.ScrollActiveTabToTop) {
                nav.emitScrollToTop(current.place)
            }
            return
        }
        applyPlaceSwitch(place)
    }

    private fun applyPlaceSwitch(place: DishPlace) {
        if (nav.state.value.editingBindingSlotId != null) viewModels.binding.clear()
        dispatchNav(ShellNavEvent.SelectTab(place.toShellPlace()), skipDirtyGuard = true)
    }

    private fun handleKeyboardBack() {
        val current = nav.state.value
        when {
            current.pendingPairRelay != null -> nav.update { it.copy(pendingPairRelay = null) }
            current.showTvAddControllerDialog -> nav.update { it.copy(showTvAddControllerDialog = false) }
            current.streamQualityConnectionId != null -> nav.update { it.copy(streamQualityConnectionId = null) }
            current.selectedLibraryConnectionId != null -> closeAppLibrary()
            current.showingRemapForSlotId != null -> dispatchNav(ShellNavEvent.PopDetail)
            current.editingBindingSlotId != null && current.showingControllerSettingsFromBinding ->
                controllerHandler.closeControllerSettingsFromBinding()
            current.editingBindingSlotId != null -> controllerHandler.requestCloseEditBinding()
            current.backStack.size > 1 -> dispatchNav(ShellNavEvent.BackPressed)
        }
    }

    private fun closeAppLibrary() {
        if (nav.state.value
                .toShellNavState()
                .topEntry is ShellEntry.AppLibrary
        ) {
            dispatchNav(ShellNavEvent.PopDetail)
        } else {
            nav.update { it.copy(selectedLibraryConnectionId = null) }
        }
    }

    private fun selectConnectionImmediate(
        connectionId: String?,
        scrollToScreenAndSound: Boolean,
    ) {
        if (nav.state.value.editingBindingSlotId != null) viewModels.binding.clear()
        if (scrollToScreenAndSound) nav.bumpScrollToScreenAndSound()
        if (connectionId != null) {
            dispatchNav(ShellNavEvent.PushDetail(ShellEntry.PcDetail(connectionId, scrollToScreenAndSound)), skipDirtyGuard = true)
            screenServices?.screenController?.refreshAsync(connectionId)
        } else if (nav.state.value
                .toShellNavState()
                .topEntry is ShellEntry.PcDetail
        ) {
            dispatchNav(ShellNavEvent.PopDetail, skipDirtyGuard = true)
        } else {
            nav.update {
                it.copy(
                    selectedConnectionId = null,
                    editingBindingSlotId = null,
                    editingBindingIdentity = null,
                    showingControllerSettingsFromBinding = false,
                    showingRemapForSlotId = null,
                    pendingNavigation = null,
                )
            }
            notifyPlayNavigationChanged()
        }
    }

    private fun confirmDiscardAndNavigate() {
        val pending = nav.state.value.pendingNavigation ?: return
        viewModels.binding.discardDraft()
        nav.update { it.copy(pendingNavigation = null) }
        when (pending) {
            is ShellIntent.SelectPlace -> applyPlaceSwitch(pending.place)
            ShellIntent.CloseEditBinding -> controllerHandler.closeEditBindingImmediate()
            is ShellIntent.OpenEditBinding -> controllerHandler.openEditBindingImmediate(pending.slotId, pending.preselectedHostId)
            is ShellIntent.SelectController -> controllerHandler.selectControllerImmediate(pending.slotId)
            is ShellIntent.SelectConnection ->
                selectConnectionImmediate(
                    pending.connectionId,
                    scrollToScreenAndSound = pending.scrollToScreenAndSound && pending.connectionId != null,
                )
            is ShellIntent.OpenDeepLink ->
                deepLinkDispatcher.dispatch(
                    deepLink = pending.deepLink,
                    mainUi = viewModels.main.uiState.value,
                    connectionsUi = viewModels.connections.ui.value,
                    skipDirtyGuard = true,
                )
            else -> handle(pending)
        }
    }

    private fun dispatchNav(
        event: ShellNavEvent,
        skipDirtyGuard: Boolean = false,
    ): ShellBackStackTransition {
        val result =
            nav.dispatchBackStack(
                event = event,
                editBindingDirty = isEditBindingDirty(),
                isTelevision = hostServices.isTelevision,
                skipDirtyGuard = skipDirtyGuard,
            )
        if (result.clearedEditBinding) viewModels.binding.clear()
        notifyPlayNavigationChanged()
        return result
    }

    private fun delegateConnectionPrimary(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) = connectionHandler.handleConnectionPrimary(connectionId, connectionsUi)

    private fun delegatePairAgain(connectionId: String) = connectionHandler.pairAgainConnection(connectionId)
}
