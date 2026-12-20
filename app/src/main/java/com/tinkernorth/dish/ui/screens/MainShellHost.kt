// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.isAlreadyPromotedSameSlot
import com.tinkernorth.dish.ui.main.isTwinOfIdentity
import com.tinkernorth.dish.ui.main.mapControllerCard
import com.tinkernorth.dish.ui.main.refreshedWith
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val PAIRING_COUNTDOWN_MS = 120_000L

@Immutable
internal data class ActivePairingState(
    val server: DiscoveredServer,
    val clientPin: String,
    val expiresAtElapsedMs: Long? = null,
    val awaitingApproval: Boolean = true,
    val submittingPin: Boolean = false,
    val wrongPinCount: Int = 0,
    val errorMessage: String? = null,
)

@Immutable
internal data class ShellOverlayState(
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val showDiscardNavDialog: Boolean = false,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
)

@Immutable
internal data class ShellNavigationState(
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val updateChipDismissed: Boolean = false,
    val activePairing: ActivePairingState? = null,
    val pendingNavigation: ShellIntent? = null,
    val pendingDeepLink: PendingDeepLink? = null,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
)

internal class MainShellDeps(
    val context: Context,
    val viewModels: MainShellViewModels,
    val satellite: SatelliteConnectionManager,
    val moonlight: MoonlightConnectionManager,
    val btRegistry: BluetoothGamepadRegistry,
    val hub: ConnectionCoordinator,
    val notifications: DishNotifications,
    val nav: DishNavigator,
    val localNetworkNeedsPermission: StateFlow<Boolean> = MutableStateFlow(false),
) {
    val mainViewModel: MainViewModel get() = viewModels.main
    val connectionsViewModel: ConnectionsViewModel get() = viewModels.connections
    val detailViewModel: ControllerDetailViewModel get() = viewModels.detail
    val bindingViewModel: ConfigureBindingsViewModel get() = viewModels.binding
    val settingsViewModel: DishSettingsViewModel get() = viewModels.settings
    val hostFeatures: Map<String, HostFeatureSet> get() = mainViewModel.currentHostFeatures()
}

internal class MainShellController(
    internal val deps: MainShellDeps,
    internal val navViewModel: MainShellNavigationViewModel,
    internal val hooks: MainShellActivityHooks,
) {
    private val _scrollToTopEvents =
        MutableSharedFlow<DishPlace>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val scrollToTopEvents: SharedFlow<DishPlace> = _scrollToTopEvents.asSharedFlow()

    private var nextDeepLinkToken = 0L

    val state: StateFlow<ShellNavigationState> get() = navViewModel.state
    val chromeState: Flow<ShellNavigationState>
        get() = navViewModel.state.map(::stripPairingForChrome).distinctUntilChanged()
    val overlayState: Flow<ShellOverlayState>
        get() = navViewModel.state.map(::overlayStateOf).distinctUntilChanged()
    val activePairing: Flow<ActivePairingState?>
        get() = navViewModel.state.map { it.activePairing }.distinctUntilChanged()
    val pendingDeepLink: Flow<PendingDeepLink?>
        get() = navViewModel.state.map { it.pendingDeepLink }.distinctUntilChanged()

    fun queuePendingDeepLink(deepLink: DishDeepLink) {
        nextDeepLinkToken += 1L
        val pending = PendingDeepLink(token = nextDeepLinkToken, link = deepLink)
        navViewModel.update { it.copy(pendingDeepLink = pending) }
    }

    internal fun replayPendingDeepLink(
        pending: PendingDeepLink,
        mainUi: MainUiState,
        connectionsUi: ConnectionsUiState,
    ) {
        if (state.value.pendingDeepLink != pending) return
        navViewModel.update { it.copy(pendingDeepLink = null) }
        dispatchDeepLink(deepLink = pending.link, mainUi = mainUi, connectionsUi = connectionsUi)
    }

    fun openPairing(server: DiscoveredServer) {
        val pin = generatePin()
        val deadline = SystemClock.elapsedRealtime() + PAIRING_COUNTDOWN_MS
        navViewModel.update {
            it.copy(
                activePairing =
                    ActivePairingState(
                        server = server,
                        clientPin = pin,
                        expiresAtElapsedMs = deadline,
                    ),
            )
        }
        deps.satellite.requestApproval(server, pin)
    }

    fun onPairingError(message: String) {
        navViewModel.update { current ->
            val active = current.activePairing ?: return@update current
            current.copy(
                activePairing =
                    active.copy(
                        expiresAtElapsedMs = null,
                        submittingPin = false,
                        awaitingApproval = false,
                        wrongPinCount = active.wrongPinCount + 1,
                        errorMessage = message,
                    ),
            )
        }
    }

    fun dismissPairingIfConnected(connections: ConnectionsUiState) {
        val active = state.value.activePairing ?: return
        if (isSatelliteConnectedInUi(connections, satelliteConnectionIdFor(active.server))) {
            navViewModel.update { it.copy(activePairing = null) }
        }
    }

    fun dismissPairingOnConnect() {
        navViewModel.update { it.copy(activePairing = null) }
    }

    fun handle(intent: ShellIntent) {
        if (handleChromeIntent(intent)) return
        if (handleControllerIntent(intent, deps.mainViewModel.uiState.value)) return
        if (handleConnectionIntent(intent, deps.connectionsViewModel.ui.value)) return
        handlePairingOrSettingsIntent(intent)
    }

    /** Re-points shell selection to [newSlotId] when a USB twin swap replaces the active ID (D-82). */
    fun reconcileTwinSlot(newSlotId: String) {
        deps.bindingViewModel.loadOrFollow(newSlotId)
        val current = state.value
        val dev = newSlotId.toIntOrNull()?.let { deps.detailViewModel.devices.value[it] }
        val keepPromotedUsb =
            dev != null &&
                isAlreadyPromotedSameSlot(current.selectedControllerIdentity, newSlotId, dev) &&
                deps.detailViewModel.hasLiveUsbModelFor(newSlotId)
        val hasInlineTwin = keepPromotedUsb || (dev != null && deps.detailViewModel.hasInlineUsbTwinFor(newSlotId))
        val nextIdentity =
            current.selectedControllerIdentity?.refreshedWith(newSlotId, dev, hasInlineTwin)
                ?: deps.detailViewModel.identityFor(newSlotId)
        if (current.selectedSlotId == newSlotId) {
            if (dev != null && current.selectedControllerIdentity != nextIdentity) {
                navViewModel.update {
                    if (it.selectedSlotId == newSlotId) it.copy(selectedControllerIdentity = nextIdentity) else it
                }
            }
            return
        }
        navViewModel.update {
            it.copy(
                selectedSlotId = newSlotId,
                selectedControllerIdentity = nextIdentity,
                showingRemapForSlotId = if (it.showingRemapForSlotId != null) newSlotId else null,
            )
        }
    }

    private fun handleChromeIntent(intent: ShellIntent): Boolean {
        when (intent) {
            is ShellIntent.SelectPlace -> requestPlaceSwitch(intent.place)
            ShellIntent.NavigateBack -> handleKeyboardBack()
            is ShellIntent.OpenDeepLink ->
                dispatchDeepLink(intent.deepLink, deps.mainViewModel.uiState.value, deps.connectionsViewModel.ui.value)
            ShellIntent.ConfirmDiscardNavigation -> confirmDiscardAndNavigate()
            ShellIntent.DismissDiscardNavigation -> navViewModel.update { it.copy(pendingNavigation = null) }
            is ShellIntent.OpenSessionMouse -> openMouseForConnection(intent.connectionId)
            ShellIntent.DimNow -> hooks.performSessionAction(ShellSessionAction.DimNow)
            ShellIntent.FloatTile -> hooks.performSessionAction(ShellSessionAction.FloatTile)
            ShellIntent.KeepInBackground -> hooks.performSessionAction(ShellSessionAction.Background)
            ShellIntent.ToggleMicMute -> hooks.performSessionAction(ShellSessionAction.ToggleMicMute)
            ShellIntent.OpenUpdateDownload -> openUpdateDownload()
            ShellIntent.DismissUpdateChip -> navViewModel.update { it.copy(updateChipDismissed = true) }
            else -> return false
        }
        return true
    }

    private fun handleControllerIntent(
        intent: ShellIntent,
        mainUi: MainUiState,
    ): Boolean {
        when (intent) {
            is ShellIntent.SelectController -> requestSelectController(intent.slotId)
            is ShellIntent.ControllerPrimary -> handleControllerPrimary(intent.slotId, mainUi)
            is ShellIntent.ControllerSecondary -> requestSelectController(intent.slotId)
            is ShellIntent.ControllerFix -> handleControllerFix(intent.slotId, mainUi)
            is ShellIntent.ControllerContextMenu -> handleControllerContextMenu(intent.slotId, intent.actionId, mainUi)
            is ShellIntent.ConfirmContextUnbind -> {
                navViewModel.update { it.copy(pendingContextUnbind = null) }
                performUnbind(intent.slotId, mainUi)
            }
            ShellIntent.DismissContextUnbind -> navViewModel.update { it.copy(pendingContextUnbind = null) }
            ShellIntent.AddController -> deps.nav.toSetupInput()
            is ShellIntent.Detail -> handleDetailIntent(intent.slotId, intent.intent, mainUi)
            is ShellIntent.SetRemap -> deps.detailViewModel.setRemap(intent.slotId, intent.source, intent.target)
            is ShellIntent.ResetRemaps -> deps.detailViewModel.resetRemaps(intent.slotId)
            ShellIntent.CloseRemap -> navViewModel.update { it.copy(showingRemapForSlotId = null) }
            else -> return false
        }
        return true
    }

    private fun handleConnectionIntent(
        intent: ShellIntent,
        connectionsUi: ConnectionsUiState,
    ): Boolean {
        when (intent) {
            ShellIntent.ScanConnections -> hooks.requestConnectionDiscovery(promptPermissionOnly = false)
            ShellIntent.RequestLocalNetworkPermission -> hooks.requestConnectionDiscovery(promptPermissionOnly = true)
            ShellIntent.OpenAppSettings -> hooks.openAppSettings()
            ShellIntent.OpenAddAddressSheet -> openAddAddressSheet()
            ShellIntent.DismissAddAddressSheet ->
                navViewModel.update { it.copy(showAddAddressSheet = false, addAddressPrefill = null) }
            ShellIntent.AddBluetoothHost -> hooks.addBluetoothHost()
            ShellIntent.OpenGetSatellite -> hooks.openExternalUrl(deps.context.getString(R.string.url_github))
            is ShellIntent.BlockerAction -> hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection -> selectConnection(intent.connectionId)
            is ShellIntent.ConnectionPrimary -> handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> selectConnection(intent.connectionId)
            is ShellIntent.PcContextMenu -> handlePcContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.ConfirmContextForget -> confirmForgetConnection(intent.connectionId)
            ShellIntent.DismissContextForget -> navViewModel.update { it.copy(pendingContextForget = null) }
            is ShellIntent.PcDetail -> handlePcDetail(intent.connectionId, intent.intent, connectionsUi)
            else -> return false
        }
        return true
    }

    private fun handlePairingOrSettingsIntent(intent: ShellIntent) {
        when (intent) {
            is ShellIntent.SubmitPairingPin -> submitPairingPin(intent.pin)
            ShellIntent.RetryPairingApproval -> retryPairingApproval()
            is ShellIntent.SaveDeviceName -> deps.settingsViewModel.setDeviceName(intent.name)
            ShellIntent.DismissPairingSheet -> {
                val active = state.value.activePairing
                navViewModel.update { it.copy(activePairing = null) }
                active?.server?.let { deps.satellite.cancelPairing(satelliteConnectionIdFor(it)) }
            }
            is ShellIntent.Settings -> handleSettingsIntent(intent.intent)
            else -> Unit
        }
    }

    private fun requestPlaceSwitch(place: DishPlace) {
        val current = state.value
        if (place == current.place) {
            handleActivePlaceRetap(current)
            return
        }
        if (current.selectedSlotId != null && deps.bindingViewModel.ui.value.isDirty) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        applyPlaceSwitch(place)
    }

    private fun handleActivePlaceRetap(current: ShellNavigationState) {
        when (current.place) {
            DishPlace.CONTROLLERS ->
                if (current.showingRemapForSlotId != null || current.selectedSlotId != null) {
                    requestSelectController(null)
                } else {
                    _scrollToTopEvents.tryEmit(DishPlace.CONTROLLERS)
                }
            DishPlace.CONNECTIONS ->
                if (current.selectedConnectionId != null) {
                    selectConnection(null)
                } else {
                    _scrollToTopEvents.tryEmit(DishPlace.CONNECTIONS)
                }
            DishPlace.HOME, DishPlace.SETTINGS -> _scrollToTopEvents.tryEmit(current.place)
        }
    }

    private fun handleKeyboardBack() {
        val current = state.value
        when {
            current.showingRemapForSlotId != null -> navViewModel.update { it.copy(showingRemapForSlotId = null) }
            current.place == DishPlace.CONTROLLERS && current.selectedSlotId != null -> requestSelectController(null)
            current.place == DishPlace.CONNECTIONS && current.selectedConnectionId != null -> selectConnection(null)
        }
    }

    internal fun navigatePlaceFromDeepLink(place: DishPlace) {
        val current = state.value
        if (current.selectedSlotId != null && deps.bindingViewModel.ui.value.isDirty) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        applyPlaceSwitch(place)
    }

    internal fun openDiagnosticsFromDeepLink() = deps.nav.toDiagnostics()

    internal fun openAddAddressPrefilled(link: DishDeepLink.CustomConnection) {
        navViewModel.update {
            it.copy(
                place = DishPlace.CONNECTIONS,
                showAddAddressSheet = true,
                addAddressPrefill =
                    AddAddressPrefill(
                        kind = link.kind ?: AddHostTargetKind.SATELLITE,
                        host = link.host.orEmpty(),
                        udpPort = link.udpPort.orEmpty(),
                    ),
            )
        }
    }

    internal fun openGamepadFromDeepLink(
        connectionId: String?,
        mainUi: MainUiState,
    ) {
        val slotId = findGamepadSlotForDeepLink(connectionId, mainUi) ?: return
        openGamepadFor(slotId, mainUi)
    }

    internal fun openTouchpadFromDeepLink(
        slotId: String?,
        mainUi: MainUiState,
    ) {
        val targetSlot = findTouchpadSlotForDeepLink(slotId, mainUi) ?: return
        openTouchpadFor(targetSlot, mainUi)
    }

    internal fun openMouseFromDeepLink(
        connectionId: String?,
        connectionsUi: ConnectionsUiState,
    ) = openMouseForConnection(connectionId, connectionsUi)

    private fun applyPlaceSwitch(place: DishPlace) {
        navViewModel.update { it.copy(place = place, showingRemapForSlotId = null, pendingNavigation = null) }
    }

    internal fun requestSelectController(slotId: String?) {
        val current = state.value
        val identity = current.selectedControllerIdentity
        if (slotId != null && identity != null && isTwinOfIdentity(identity, slotId, deps.detailViewModel.devices.value)) {
            reconcileTwinSlot(slotId)
            if (current.place != DishPlace.CONTROLLERS) applyPlaceSwitch(DishPlace.CONTROLLERS)
            return
        }
        if (current.selectedSlotId != null && slotId != current.selectedSlotId && deps.bindingViewModel.ui.value.isDirty) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectController(slotId)) }
            return
        }
        selectController(slotId)
    }

    private fun confirmDiscardAndNavigate() {
        val pending = state.value.pendingNavigation ?: return
        deps.bindingViewModel.discardDraft()
        navViewModel.update { it.copy(pendingNavigation = null) }
        when (pending) {
            is ShellIntent.SelectPlace -> applyPlaceSwitch(pending.place)
            is ShellIntent.SelectController -> selectController(pending.slotId)
            is ShellIntent.OpenDeepLink ->
                dispatchDeepLink(
                    deepLink = pending.deepLink,
                    mainUi = deps.mainViewModel.uiState.value,
                    connectionsUi = deps.connectionsViewModel.ui.value,
                    skipDirtyGuard = true,
                )
            else -> handle(pending)
        }
    }

    private fun selectController(slotId: String?) {
        if (slotId == null) {
            deps.bindingViewModel.clear()
            navViewModel.update {
                it.copy(
                    selectedSlotId = null,
                    selectedControllerIdentity = null,
                    showingRemapForSlotId = null,
                    pendingNavigation = null,
                )
            }
            return
        }
        val identity = deps.detailViewModel.identityFor(slotId)
        deps.bindingViewModel.loadOrFollow(slotId)
        navViewModel.update {
            it.copy(
                place = DishPlace.CONTROLLERS,
                selectedSlotId = slotId,
                selectedControllerIdentity = identity,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        }
    }

    internal fun selectConnection(connectionId: String?) {
        navViewModel.update {
            it.copy(
                place = if (connectionId != null) DishPlace.CONNECTIONS else it.place,
                selectedConnectionId = connectionId,
            )
        }
    }

    internal fun handleControllerPrimary(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        when (mapControllerCard(row).actionBar.primaryTarget) {
            ControllerPrimaryTarget.OPEN_CONFIG -> requestSelectController(slotId)
            ControllerPrimaryTarget.RETRY_BIND -> deps.mainViewModel.retryBind(slotId)
            ControllerPrimaryTarget.OPEN_GAMEPAD -> openGamepadFor(slotId, mainUi)
            ControllerPrimaryTarget.OPEN_TOUCHPAD -> openTouchpadFor(slotId, mainUi)
        }
    }

    internal fun handleControllerFix(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi) ?: return
        val fix = mapControllerCard(row).status.fix ?: return
        when (fix.target) {
            ControllerFixTarget.USE_DIRECT -> deps.mainViewModel.setInputPath(slotId, PathChoice.Direct)
            ControllerFixTarget.CHECK_BUTTONS -> deps.nav.toInputInspector(slotId, row.slot.name)
            ControllerFixTarget.OPEN_CONFIG -> requestSelectController(slotId)
        }
    }

    private fun handleDetailIntent(
        slotId: String,
        intent: ControllerDetailIntent,
        mainUi: MainUiState,
    ) {
        val name =
            findRow(slotId, mainUi)?.slot?.name ?: deps.bindingViewModel.ui.value.snapshot
                ?.name
                .orEmpty()
        val callbacks =
            UnifiedDetailCallbacks(
                onOpenButtonRemap = ::openButtonRemapFor,
                onCheckButtons = deps.nav::toInputInspector,
                onOpenSettings = ::openSettingsTab,
                onManageConnections = ::navigateToConnectionsPlace,
                onCustomConnection = ::openAddAddressSheet,
                onRequestMicPermission = hooks::requestMicPermission,
                onUnbindConfirmed = ::confirmUnbindFor,
            )
        dispatchUnifiedDetailIntent(
            slotId = slotId,
            controllerName = name,
            intent = intent,
            detailViewModel = deps.detailViewModel,
            bindingViewModel = deps.bindingViewModel,
            callbacks = callbacks,
        )
    }

    internal fun openButtonRemapFor(slotId: String) {
        navViewModel.update { it.copy(showingRemapForSlotId = slotId) }
    }

    private fun openSettingsTab() {
        requestPlaceSwitch(DishPlace.SETTINGS)
    }

    private fun navigateToConnectionsPlace() {
        requestPlaceSwitch(DishPlace.CONNECTIONS)
    }

    private fun openAddAddressSheet() {
        navViewModel.update { it.copy(showAddAddressSheet = true, addAddressPrefill = null) }
    }

    private fun confirmUnbindFor(slotId: String) {
        performUnbind(slotId, deps.mainViewModel.uiState.value)
    }

    internal fun performUnbind(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi)
        val streaming = row != null && deps.detailViewModel.detailFor(row).isStreaming
        val token = deps.detailViewModel.unbindWithUndo(slotId) ?: return
        if (!streaming) hooks.showUnbindUndoToast(token)
    }

    suspend fun submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult =
        deps.connectionsViewModel.submitManualSatellite(address, onPairingRequired = ::openPairing)

    suspend fun submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult =
        deps.connectionsViewModel.submitManualMoonlight(hostPort, onPairMoonlight = hooks::pairMoonlight)

    private fun submitPairingPin(pin: String) {
        val active = state.value.activePairing ?: return
        navViewModel.update { it.copy(activePairing = active.copy(submittingPin = true, errorMessage = null)) }
        deps.satellite.pairWithPin(active.server, pin)
    }

    private fun retryPairingApproval() {
        val active = state.value.activePairing ?: return
        val deadline = SystemClock.elapsedRealtime() + PAIRING_COUNTDOWN_MS
        navViewModel.update {
            it.copy(
                activePairing =
                    active.copy(
                        awaitingApproval = true,
                        expiresAtElapsedMs = deadline,
                        errorMessage = null,
                    ),
            )
        }
        deps.satellite.requestApproval(active.server, active.clientPin)
    }

    internal fun openUpdateDownload() {
        val url = deps.settingsViewModel.checkOrDownloadUrl() ?: return
        hooks.openExternalUrl(url)
    }

    private fun openGamepadFor(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val cid =
            mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: run {
                deps.notifications.info(
                    glyph = R.drawable.ic_gamepad,
                    title = deps.context.getString(R.string.notif_bind_first_title),
                    key = "bind-first",
                )
                return
            }
        deps.nav.toGamepad(connectionId = cid, skin = deps.mainViewModel.gamepadSkinFor(slotId))
    }

    private fun openTouchpadFor(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val cid = mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: return
        if (mainUi.pointerBySlot[slotId]?.touchpadOpenable != true) return
        deps.nav.toTouchpad(connectionId = cid, slotId = slotId)
    }

    internal fun findRow(
        slotId: String,
        mainUi: MainUiState,
    ): ControllerRow? = deps.mainViewModel.rowFor(slotId) ?: controllerRowsFrom(mainUi).firstOrNull { it.slot.id == slotId }
}

sealed interface ShellSessionAction {
    data object DimNow : ShellSessionAction

    data object FloatTile : ShellSessionAction

    data object Background : ShellSessionAction

    data object ToggleMicMute : ShellSessionAction

    data object RequestAddQsTile : ShellSessionAction

    data class PinPcShortcut(
        val connectionId: String,
        val label: String,
        val kind: ConnectionKind,
    ) : ShellSessionAction

    data class ShowNotice(
        @param:StringRes val messageRes: Int,
    ) : ShellSessionAction
}

internal interface MainShellActivityHooks {
    fun performSessionAction(action: ShellSessionAction)

    fun requestConnectionDiscovery(promptPermissionOnly: Boolean)

    fun openAppSettings()

    fun addBluetoothHost()

    fun onBlockerAction(blockerId: String)

    fun turnOnNotifications()

    fun requestMicPermission()

    fun pairMoonlight(host: MoonlightHost)

    fun openExternalUrl(url: String)

    fun showUnbindUndoToast(token: UnboundUndoToken)
}

internal fun stripPairingForChrome(state: ShellNavigationState): ShellNavigationState =
    state.copy(
        showAddAddressSheet = false,
        addAddressPrefill = null,
        activePairing = null,
        pendingNavigation = null,
        pendingDeepLink = null,
        pendingContextUnbind = null,
        pendingContextForget = null,
    )

internal fun overlayStateOf(state: ShellNavigationState): ShellOverlayState =
    ShellOverlayState(
        showAddAddressSheet = state.showAddAddressSheet,
        addAddressPrefill = state.addAddressPrefill,
        showDiscardNavDialog = state.pendingNavigation != null,
        pendingContextUnbind = state.pendingContextUnbind,
        pendingContextForget = state.pendingContextForget,
    )

internal fun isSatelliteConnectedInUi(
    connections: ConnectionsUiState,
    connectionId: String,
): Boolean =
    connections.satelliteRows.any {
        it is SatelliteRow.Known && it.summary.id == connectionId && it.summary.live == LinkState.Connected
    }
