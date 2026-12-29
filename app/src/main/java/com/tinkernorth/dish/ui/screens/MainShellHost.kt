// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.isAlreadyPromotedSameSlot
import com.tinkernorth.dish.ui.main.isTwinOfIdentity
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
) {
    fun isActiveFor(
        targetId: String,
        nowElapsedMs: Long,
    ): Boolean =
        awaitingApproval &&
            satelliteConnectionIdFor(server) == targetId &&
            (expiresAtElapsedMs ?: 0L) > nowElapsedMs
}

internal val LocalActivePairingState = compositionLocalOf<ActivePairingState?> { null }

internal fun PcDetailUi.withActivePairingPin(activePairing: ActivePairingState?): PcDetailUi {
    val pin =
        activePairing
            ?.takeIf { it.awaitingApproval && satelliteConnectionIdFor(it.server) == id }
            ?.clientPin
    return if (pin == activePairingPin) this else copy(activePairingPin = pin)
}

@Immutable
internal data class ShellOverlayState(
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val showDiscardNavDialog: Boolean = false,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
    val pendingBindControllerPicker: PendingBindControllerPicker? = null,
    val streamQualityConnectionId: String? = null,
    val showTvAddControllerDialog: Boolean = false,
    val pendingPairRelay: DishDeepLink.PairRelay? = null,
)

@Immutable
internal data class ShellNavigationState(
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val editingBindingSlotId: String? = null,
    val editingBindingIdentity: LogicalControllerIdentity? = null,
    val showingControllerSettingsFromBinding: Boolean = false,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val selectedLibraryConnectionId: String? = null,
    val streamQualityConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val updateChipDismissed: Boolean = false,
    val activePairing: ActivePairingState? = null,
    val pendingNavigation: ShellIntent? = null,
    val pendingDeepLink: PendingDeepLink? = null,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
    val pendingBindControllerPicker: PendingBindControllerPicker? = null,
    val showTvAddControllerDialog: Boolean = false,
    val pendingPairRelay: DishDeepLink.PairRelay? = null,
) {
    val hasOpenModal: Boolean
        get() =
            showAddAddressSheet ||
                streamQualityConnectionId != null ||
                pendingNavigation != null ||
                activePairing != null ||
                pendingContextUnbind != null ||
                pendingContextForget != null ||
                pendingBindControllerPicker != null ||
                showTvAddControllerDialog ||
                pendingPairRelay != null
}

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
    val isTelevision: Boolean get() = context.isTelevision()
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
    internal val playSession: PlaySessionCoordinator? = null,
    internal val streamSettings: StreamSettingsRepository? = null,
    internal val viewerDeviceSource: ViewerDeviceSource? = null,
) {
    internal val screenController: ScreenController? get() = playSession?.screenController
    private val _scrollToTopEvents =
        MutableSharedFlow<DishPlace>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val scrollToTopEvents: SharedFlow<DishPlace> = _scrollToTopEvents.asSharedFlow()

    private val _scrollToScreenAndSoundToken = MutableStateFlow(0)
    val scrollToScreenAndSoundToken: StateFlow<Int> = _scrollToScreenAndSoundToken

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

    internal fun isEditBindingDirty(): Boolean = state.value.editingBindingSlotId != null && deps.bindingViewModel.ui.value.isDirty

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
        val targetId = satelliteConnectionIdFor(server)
        val now = SystemClock.elapsedRealtime()
        if (state.value.activePairing?.isActiveFor(targetId, now) == true) return
        val pin = generatePin()
        val deadline = now + PAIRING_COUNTDOWN_MS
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

    fun onPairingError(
        message: String,
        error: ConnectionError? = null,
    ) {
        navViewModel.update { current ->
            val active = current.activePairing ?: return@update current
            current.copy(activePairing = reducePairingError(active, message, error))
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
        if (handleControllerAndBindingIntent(intent, deps.mainViewModel.uiState.value)) return
        if (handleConnectionIntent(intent, deps.connectionsViewModel.ui.value)) return
        handlePairingOrSettingsIntent(intent)
    }

    /** Re-points hardware Controller Detail selection to [newSlotId] across USB twin swaps. */
    fun reconcileTwinSlot(newSlotId: String) {
        val current = state.value
        val nextIdentity = refreshedIdentityFor(current.selectedControllerIdentity, newSlotId)
        if (current.selectedSlotId == newSlotId) {
            if (current.selectedControllerIdentity != nextIdentity) {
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

    /** Re-points active Edit Binding draft to [newSlotId] across USB twin swaps. */
    fun reconcileEditBindingTwinSlot(newSlotId: String) {
        deps.bindingViewModel.loadOrFollow(newSlotId)
        val current = state.value
        val nextIdentity = refreshedIdentityFor(current.editingBindingIdentity, newSlotId)
        if (current.editingBindingSlotId == newSlotId) {
            if (current.editingBindingIdentity != nextIdentity) {
                navViewModel.update {
                    if (it.editingBindingSlotId == newSlotId) it.copy(editingBindingIdentity = nextIdentity) else it
                }
            }
            return
        }
        navViewModel.update {
            it.copy(
                editingBindingSlotId = newSlotId,
                editingBindingIdentity = nextIdentity,
                showingRemapForSlotId = if (it.showingRemapForSlotId != null) newSlotId else null,
            )
        }
    }

    private fun refreshedIdentityFor(
        existing: LogicalControllerIdentity?,
        newSlotId: String,
    ): LogicalControllerIdentity {
        val dev = newSlotId.toIntOrNull()?.let { deps.detailViewModel.devices.value[it] }
        val keepPromotedUsb =
            dev != null &&
                isAlreadyPromotedSameSlot(existing, newSlotId, dev) &&
                deps.detailViewModel.hasLiveUsbModelFor(newSlotId)
        val hasInlineTwin = keepPromotedUsb || (dev != null && deps.detailViewModel.hasInlineUsbTwinFor(newSlotId))
        return existing?.refreshedWith(newSlotId, dev, hasInlineTwin) ?: deps.detailViewModel.identityFor(newSlotId)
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

    private fun handleConnectionIntent(
        intent: ShellIntent,
        connectionsUi: ConnectionsUiState,
    ): Boolean {
        when (intent) {
            ShellIntent.ScanConnections -> {
                hooks.requestConnectionDiscovery(promptPermissionOnly = false)
                screenController?.refreshAllConnected()
            }
            ShellIntent.RequestLocalNetworkPermission -> hooks.requestConnectionDiscovery(promptPermissionOnly = true)
            ShellIntent.OpenAppSettings -> hooks.openAppSettings()
            ShellIntent.OpenAddAddressSheet -> openAddAddressSheet()
            ShellIntent.DismissAddAddressSheet ->
                navViewModel.update { it.copy(showAddAddressSheet = false, addAddressPrefill = null) }
            ShellIntent.AddBluetoothHost -> if (!deps.isTelevision) hooks.addBluetoothHost()
            ShellIntent.OpenGetSatellite ->
                hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        deps.context.getString(R.string.url_github),
                        deps.context.getString(R.string.connections_get_satellite),
                    ),
                )
            is ShellIntent.BlockerAction -> hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection ->
                if (intent.scrollToScreenAndSound && intent.connectionId != null) {
                    requestSelectConnectionAtScreenAndSound(intent.connectionId)
                } else {
                    requestSelectConnection(intent.connectionId)
                }
            is ShellIntent.PlayTile -> handlePlayTile(intent.connectionId, intent.appId, connectionsUi)
            is ShellIntent.PlaySoundToggle -> handlePlaySoundToggle(intent.connectionId, intent.currentlyOn)
            is ShellIntent.PlayStop -> handlePlayStop(intent.connectionId)
            is ShellIntent.PlayFix -> handlePlayFix(intent.connectionId, connectionsUi)
            is ShellIntent.PlayContextMenu -> handlePlayContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.OpenPlayDestination -> handleOpenPlayDestination(intent.connectionId)
            is ShellIntent.PlayLiveAction -> handlePlayLiveAction(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.OpenAppLibrary -> openAppLibrary(intent.connectionId)
            ShellIntent.CloseAppLibrary -> closeAppLibrary()
            is ShellIntent.OpenPcStreamQuality -> openPcStreamQuality(intent.connectionId)
            ShellIntent.DismissPcStreamQuality -> dismissPcStreamQuality()
            is ShellIntent.ConnectionPrimary -> handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> requestSelectConnection(intent.connectionId)
            is ShellIntent.PcContextMenu -> handlePcContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.ConfirmContextForget -> confirmForgetConnection(intent.connectionId)
            ShellIntent.DismissContextForget -> navViewModel.update { it.copy(pendingContextForget = null) }
            is ShellIntent.PcDetail -> handlePcDetail(intent.connectionId, intent.intent, connectionsUi)
            ShellIntent.DismissBindControllerPicker ->
                navViewModel.update { it.copy(pendingBindControllerPicker = null) }
            is ShellIntent.SelectBindControllerFromPicker ->
                requestOpenEditBinding(intent.slotId, preselectedHostId = intent.connectionId)
            ShellIntent.DismissPairRelay -> navViewModel.update { it.copy(pendingPairRelay = null) }
            ShellIntent.OpenPcFromPairRelay -> openPcFromPairRelay(connectionsUi)
            ShellIntent.CopyPairRelayCode -> copyPairRelayCode()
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

    internal fun requestPlaceSwitch(place: DishPlace) {
        val current = state.value
        if (isEditBindingDirty()) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        if (place == current.place) {
            handleActivePlaceRetap(current)
            return
        }
        applyPlaceSwitch(place)
    }

    private fun handleActivePlaceRetap(current: ShellNavigationState) {
        if (current.editingBindingSlotId != null) {
            closeEditBindingImmediate()
            return
        }
        when (current.place) {
            DishPlace.CONTROLLERS ->
                if (current.showingRemapForSlotId != null || current.selectedSlotId != null) {
                    selectControllerImmediate(null)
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
            current.pendingPairRelay != null -> navViewModel.update { it.copy(pendingPairRelay = null) }
            current.showTvAddControllerDialog -> navViewModel.update { it.copy(showTvAddControllerDialog = false) }
            current.streamQualityConnectionId != null -> dismissPcStreamQuality()
            current.selectedLibraryConnectionId != null -> closeAppLibrary()
            current.showingRemapForSlotId != null -> navViewModel.update { it.copy(showingRemapForSlotId = null) }
            current.editingBindingSlotId != null && current.showingControllerSettingsFromBinding ->
                closeControllerSettingsFromBinding()
            current.editingBindingSlotId != null -> requestCloseEditBinding()
            current.place == DishPlace.CONTROLLERS && current.selectedSlotId != null -> selectControllerImmediate(null)
            current.place == DishPlace.CONNECTIONS && current.selectedConnectionId != null -> selectConnection(null)
        }
    }

    internal fun navigatePlaceFromDeepLink(place: DishPlace) {
        if (isEditBindingDirty()) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        applyPlaceSwitch(place)
    }

    internal fun openDiagnosticsFromDeepLink() = deps.nav.toDiagnostics()

    internal fun openAddAddressPrefilled(link: DishDeepLink.CustomConnection) {
        deps.bindingViewModel.clear()
        navViewModel.update {
            it.copy(
                place = DishPlace.CONNECTIONS,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                showAddAddressSheet = true,
                addAddressPrefill =
                    AddAddressPrefill(
                        kind = link.kind ?: AddHostTargetKind.SATELLITE,
                        host = link.host.orEmpty(),
                        udpPort = link.udpPort.orEmpty(),
                    ),
            )
        }
        notifyPlayNavigationChanged()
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
        if (state.value.editingBindingSlotId != null) deps.bindingViewModel.clear()
        navViewModel.update {
            it.copy(
                place = place,
                selectedLibraryConnectionId = null,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        }
        notifyPlayNavigationChanged()
    }

    internal fun requestOpenEditBinding(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val current = state.value
        val identity = current.editingBindingIdentity
        val matchesCurrentEditing =
            current.editingBindingSlotId == slotId ||
                (identity != null && isTwinOfIdentity(identity, slotId, deps.detailViewModel.devices.value))
        if (current.editingBindingSlotId != null && preselectedHostId == null && matchesCurrentEditing) {
            if (current.showingControllerSettingsFromBinding) closeControllerSettingsFromBinding()
            if (current.editingBindingSlotId != slotId) reconcileEditBindingTwinSlot(slotId)
            return
        }
        if (isEditBindingDirty() && current.editingBindingSlotId != slotId) {
            navViewModel.update {
                it.copy(pendingNavigation = ShellIntent.OpenEditBinding(slotId, preselectedHostId))
            }
            return
        }
        openEditBindingImmediate(slotId, preselectedHostId)
    }

    internal fun openEditBindingImmediate(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val identity = deps.detailViewModel.identityFor(slotId)
        if (preselectedHostId != null) {
            deps.bindingViewModel.load(slotId, preselectedHostId = preselectedHostId)
        } else {
            deps.bindingViewModel.loadOrFollow(slotId)
        }
        navViewModel.update {
            it.copy(
                editingBindingSlotId = slotId,
                editingBindingIdentity = identity,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
                pendingBindControllerPicker = null,
            )
        }
        notifyPlayNavigationChanged()
    }

    internal fun requestCloseEditBinding() {
        if (isEditBindingDirty()) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.CloseEditBinding) }
            return
        }
        closeEditBindingImmediate()
    }

    internal fun closeEditBindingImmediate() {
        deps.bindingViewModel.clear()
        navViewModel.update {
            it.copy(
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        }
        notifyPlayNavigationChanged()
    }

    internal fun requestSelectController(slotId: String?) {
        if (isEditBindingDirty()) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectController(slotId)) }
            return
        }
        val current = state.value
        val identity = current.selectedControllerIdentity
        if (slotId != null && identity != null && isTwinOfIdentity(identity, slotId, deps.detailViewModel.devices.value)) {
            if (current.editingBindingSlotId != null) closeEditBindingImmediate()
            reconcileTwinSlot(slotId)
            if (current.place != DishPlace.CONTROLLERS) applyPlaceSwitch(DishPlace.CONTROLLERS)
            return
        }
        selectControllerImmediate(slotId)
    }

    internal fun selectControllerImmediate(slotId: String?) {
        if (state.value.editingBindingSlotId != null) deps.bindingViewModel.clear()
        if (slotId == null) {
            navViewModel.update {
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
            return
        }
        val identity = deps.detailViewModel.identityFor(slotId)
        navViewModel.update {
            it.copy(
                place = DishPlace.CONTROLLERS,
                selectedSlotId = slotId,
                selectedControllerIdentity = identity,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        }
        notifyPlayNavigationChanged()
    }

    internal fun requestSelectConnection(connectionId: String?) {
        if (isEditBindingDirty()) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectConnection(connectionId)) }
            return
        }
        selectConnection(connectionId)
    }

    internal fun requestSelectConnectionAtScreenAndSound(connectionId: String) {
        if (isEditBindingDirty()) {
            navViewModel.update {
                it.copy(pendingNavigation = ShellIntent.SelectConnection(connectionId, scrollToScreenAndSound = true))
            }
            return
        }
        selectConnectionAtScreenAndSound(connectionId)
    }

    internal fun selectConnection(connectionId: String?) {
        selectConnectionInternal(connectionId, scrollToScreenAndSound = false)
    }

    internal fun selectConnectionAtScreenAndSound(connectionId: String) {
        selectConnectionInternal(connectionId, scrollToScreenAndSound = true)
    }

    private fun selectConnectionInternal(
        connectionId: String?,
        scrollToScreenAndSound: Boolean,
    ) {
        if (state.value.editingBindingSlotId != null) deps.bindingViewModel.clear()
        if (scrollToScreenAndSound) _scrollToScreenAndSoundToken.value += 1
        navViewModel.update {
            it.copy(
                place = if (connectionId != null) DishPlace.CONNECTIONS else it.place,
                selectedConnectionId = connectionId,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        }
        notifyPlayNavigationChanged()
    }

    private fun notifyPlayNavigationChanged() {
        val current = state.value
        playSession?.onNavigationChanged(
            place = current.place,
            selectedConnectionId = current.selectedConnectionId,
            editingBinding = current.editingBindingSlotId != null,
        )
    }

    private fun confirmDiscardAndNavigate() {
        val pending = state.value.pendingNavigation ?: return
        deps.bindingViewModel.discardDraft()
        navViewModel.update { it.copy(pendingNavigation = null) }
        when (pending) {
            is ShellIntent.SelectPlace -> applyPlaceSwitch(pending.place)
            ShellIntent.CloseEditBinding -> closeEditBindingImmediate()
            is ShellIntent.OpenEditBinding -> openEditBindingImmediate(pending.slotId, pending.preselectedHostId)
            is ShellIntent.SelectController -> selectControllerImmediate(pending.slotId)
            is ShellIntent.SelectConnection ->
                if (pending.scrollToScreenAndSound && pending.connectionId != null) {
                    selectConnectionAtScreenAndSound(pending.connectionId)
                } else {
                    selectConnection(pending.connectionId)
                }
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

    internal fun openAddAddressSheet(prefill: AddAddressPrefill? = null) {
        navViewModel.update { it.copy(showAddAddressSheet = true, addAddressPrefill = prefill) }
    }

    internal fun openUpdateDownload() {
        val url = deps.settingsViewModel.checkOrDownloadUrl() ?: return
        hooks.openExternalUrl(url)
    }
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

    data class OpenExternalUrl(
        val url: String,
        val title: String,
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
        streamQualityConnectionId = null,
        activePairing = null,
        pendingNavigation = null,
        pendingDeepLink = null,
        pendingContextUnbind = null,
        pendingContextForget = null,
        pendingBindControllerPicker = null,
        showTvAddControllerDialog = false,
        pendingPairRelay = null,
    )

internal fun overlayStateOf(state: ShellNavigationState): ShellOverlayState =
    ShellOverlayState(
        showAddAddressSheet = state.showAddAddressSheet,
        addAddressPrefill = state.addAddressPrefill,
        showDiscardNavDialog = state.pendingNavigation != null,
        pendingContextUnbind = state.pendingContextUnbind,
        pendingContextForget = state.pendingContextForget,
        pendingBindControllerPicker = state.pendingBindControllerPicker,
        streamQualityConnectionId = state.streamQualityConnectionId,
        showTvAddControllerDialog = state.showTvAddControllerDialog,
        pendingPairRelay = state.pendingPairRelay,
    )

internal fun isSatelliteConnectedInUi(
    connections: ConnectionsUiState,
    connectionId: String,
): Boolean =
    connections.satelliteRows.any {
        it is SatelliteRow.Known && it.summary.id == connectionId && it.summary.live == LinkState.Connected
    }

internal fun isPathBTerminalPairingError(error: ConnectionError?): Boolean =
    when (error) {
        ConnectionError.ApprovalDeclined,
        ConnectionError.ApprovalTimedOut,
        ConnectionError.PairingWindowClosed,
        ConnectionError.IdentityChanged,
        ConnectionError.SatelliteUpdateRequired,
        ConnectionError.AppUpdateRequired,
        -> true
        else -> false
    }

/**
 * Isolates Path A PIN submission errors from the active Path B approval countdown: a wrong PIN
 * reports the error and clears `submittingPin` while keeping `awaitingApproval` and
 * `expiresAtElapsedMs` intact so confirming the code on the PC still succeeds.
 */
internal fun reducePairingError(
    active: ActivePairingState,
    message: String,
    error: ConnectionError? = null,
): ActivePairingState {
    val isPinAttemptError =
        error is ConnectionError.PairingRefused ||
            error is ConnectionError.PairingFailed ||
            (active.submittingPin && !isPathBTerminalPairingError(error))
    if (isPinAttemptError) {
        return active.copy(
            submittingPin = false,
            wrongPinCount = active.wrongPinCount + 1,
            errorMessage = message,
        )
    }
    return active.copy(
        expiresAtElapsedMs = null,
        submittingPin = false,
        awaitingApproval = false,
        errorMessage = message,
    )
}
