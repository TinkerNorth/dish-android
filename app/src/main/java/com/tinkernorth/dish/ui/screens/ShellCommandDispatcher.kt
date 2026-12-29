// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.refreshAsync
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
    hooks: MainShellActivityHooks,
    platform: ShellPlatformBridge,
    private val screenServices: ShellScreenServices? = null,
) : ShellNavBridge {
    private val nav: MainShellNavigationViewModel get() = sessionVms.nav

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

    private val intentRouter: ShellIntentRouter =
        ShellIntentRouter(
            deps =
                ShellIntentRouteDeps(
                    viewModels = viewModels,
                    sessionVms = sessionVms,
                    hostServices = hostServices,
                    screenServices = screenServices,
                    hooks = hooks,
                    platform = platform,
                    playHandler = playHandler,
                    controllerHandler = controllerHandler,
                    connectionHandler = connectionHandler,
                ),
            deepLinkDispatcher = deepLinkDispatcher,
            bridge = this,
            dispatchNav = ::dispatchNav,
            confirmDiscard = ::confirmDiscardAndNavigate,
            closeAppLibrary = ::closeAppLibrary,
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

    fun handle(intent: ShellIntent) = intentRouter.route(intent)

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

    private fun applyPlaceSwitch(place: DishPlace) {
        if (nav.state.value.editingBindingSlotId != null) viewModels.binding.clear()
        dispatchNav(ShellNavEvent.SelectTab(place.toShellPlace()), skipDirtyGuard = true)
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
