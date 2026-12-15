// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.bluetoothActionDisplay
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.connections.moonlightActionDisplay
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.main.isTwinOfIdentity
import com.tinkernorth.dish.ui.main.mapControllerCard
import com.tinkernorth.dish.ui.main.refreshedWith
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val PAIRING_COUNTDOWN_SECONDS = 120

@Immutable
internal data class ActivePairingState(
    val server: DiscoveredServer,
    val clientPin: String,
    val remainingSec: Int = PAIRING_COUNTDOWN_SECONDS,
    val awaitingApproval: Boolean = true,
    val submittingPin: Boolean = false,
    val wrongPinCount: Int = 0,
    val errorMessage: String? = null,
)

@Immutable
internal data class ShellNavigationState(
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val updateChipDismissed: Boolean = false,
    val activePairing: ActivePairingState? = null,
    val pendingNavigation: ShellIntent? = null,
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
) {
    val mainViewModel: MainViewModel get() = viewModels.main
    val connectionsViewModel: ConnectionsViewModel get() = viewModels.connections
    val detailViewModel: ControllerDetailViewModel get() = viewModels.detail
    val bindingViewModel: ConfigureBindingsViewModel get() = viewModels.binding
    val settingsViewModel: DishSettingsViewModel get() = viewModels.settings
}

internal class MainShellController(
    private val deps: MainShellDeps,
    private val navViewModel: MainShellNavigationViewModel,
    private val hooks: MainShellActivityHooks,
) {
    val state: StateFlow<ShellNavigationState> get() = navViewModel.state
    val chromeState: Flow<ShellNavigationState>
        get() = navViewModel.state.map(::stripPairingForChrome).distinctUntilChanged()
    val activePairing: Flow<ActivePairingState?>
        get() = navViewModel.state.map { it.activePairing }.distinctUntilChanged()

    fun openPairing(server: DiscoveredServer) {
        val pin = generatePin()
        navViewModel.update { it.copy(activePairing = ActivePairingState(server = server, clientPin = pin)) }
        deps.satellite.requestApproval(server, pin)
    }

    fun onPairingError(message: String) {
        navViewModel.update { current ->
            val active = current.activePairing ?: return@update current
            current.copy(
                activePairing =
                    active.copy(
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

    fun tickPairingCountdown() {
        navViewModel.update { current ->
            val active = current.activePairing ?: return@update current
            if (!active.awaitingApproval || active.remainingSec <= 0) return@update current
            val next = active.remainingSec - 1
            current.copy(activePairing = active.copy(remainingSec = next, awaitingApproval = next > 0))
        }
    }

    fun handle(intent: ShellIntent) {
        val mainUi = deps.mainViewModel.uiState.value
        val connectionsUi = deps.connectionsViewModel.ui.value
        if (handleChromeIntent(intent, connectionsUi)) return
        if (handleControllerIntent(intent, mainUi)) return
        if (handleConnectionIntent(intent, connectionsUi)) return
        handlePairingOrSettingsIntent(intent)
    }

    /** Re-points shell selection to [newSlotId] when a USB twin swap replaces the active ID (D-82). */
    fun reconcileTwinSlot(newSlotId: String) {
        val current = state.value
        if (current.selectedSlotId == newSlotId) return
        val dev = newSlotId.toIntOrNull()?.let { deps.detailViewModel.devices.value[it] }
        val nextIdentity = current.selectedControllerIdentity?.refreshedWith(newSlotId, dev) ?: deps.detailViewModel.identityFor(newSlotId)
        deps.bindingViewModel.loadOrFollow(newSlotId)
        navViewModel.update {
            it.copy(
                selectedSlotId = newSlotId,
                selectedControllerIdentity = nextIdentity,
                showingRemapForSlotId = if (it.showingRemapForSlotId != null) newSlotId else null,
            )
        }
    }

    private fun handleChromeIntent(
        intent: ShellIntent,
        connectionsUi: ConnectionsUiState,
    ): Boolean {
        when (intent) {
            is ShellIntent.SelectPlace -> requestPlaceSwitch(intent.place)
            ShellIntent.ConfirmDiscardNavigation -> confirmDiscardAndNavigate()
            ShellIntent.DismissDiscardNavigation -> navViewModel.update { it.copy(pendingNavigation = null) }
            is ShellIntent.OpenSessionMouse -> openMouseForConnection(intent.connectionId, connectionsUi)
            ShellIntent.DimNow -> hooks.performSessionAction(ShellSessionAction.DIM_NOW)
            ShellIntent.FloatTile -> hooks.performSessionAction(ShellSessionAction.FLOAT_TILE)
            ShellIntent.KeepInBackground -> hooks.performSessionAction(ShellSessionAction.BACKGROUND)
            ShellIntent.ToggleMicMute -> hooks.performSessionAction(ShellSessionAction.TOGGLE_MIC_MUTE)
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
            ShellIntent.DismissAddAddressSheet -> navViewModel.update { it.copy(showAddAddressSheet = false) }
            ShellIntent.AddBluetoothHost -> hooks.addBluetoothHost()
            ShellIntent.OpenGetSatellite -> hooks.openExternalUrl(deps.context.getString(R.string.url_github))
            is ShellIntent.BlockerAction -> hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection -> selectConnection(intent.connectionId)
            is ShellIntent.ConnectionPrimary -> handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> selectConnection(intent.connectionId)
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
        if (place == state.value.place) return
        if (state.value.selectedSlotId != null && deps.bindingViewModel.ui.value.isDirty) {
            navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        applyPlaceSwitch(place)
    }

    private fun applyPlaceSwitch(place: DishPlace) {
        navViewModel.update { it.copy(place = place, showingRemapForSlotId = null, pendingNavigation = null) }
    }

    private fun requestSelectController(slotId: String?) {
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

    private fun selectConnection(connectionId: String?) {
        navViewModel.update {
            it.copy(
                place = if (connectionId != null) DishPlace.CONNECTIONS else it.place,
                selectedConnectionId = connectionId,
            )
        }
    }

    private fun handleControllerPrimary(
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

    private fun handleControllerFix(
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

    private fun openButtonRemapFor(slotId: String) {
        navViewModel.update { it.copy(showingRemapForSlotId = slotId) }
    }

    private fun openSettingsTab() {
        navViewModel.update { it.copy(place = DishPlace.SETTINGS) }
    }

    private fun navigateToConnectionsPlace() {
        requestPlaceSwitch(DishPlace.CONNECTIONS)
    }

    private fun openAddAddressSheet() {
        navViewModel.update { it.copy(showAddAddressSheet = true) }
    }

    private fun confirmUnbindFor(slotId: String) {
        performUnbind(slotId, deps.mainViewModel.uiState.value)
    }

    private fun performUnbind(
        slotId: String,
        mainUi: MainUiState,
    ) {
        val row = findRow(slotId, mainUi)
        val streaming = row != null && deps.detailViewModel.detailFor(row).isStreaming
        val token = deps.detailViewModel.unbindWithUndo(slotId) ?: return
        if (!streaming) hooks.showUnbindUndoToast(token)
    }

    private fun handleConnectionPrimary(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val satKnown = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
        if (satKnown != null) {
            handleSatelliteAction(satKnown)
            return
        }
        val satDisc =
            connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
                satelliteConnectionIdFor(it.server) == connectionId
            }
        if (satDisc != null) {
            deps.satellite.connect(satDisc.server)
            return
        }
        val moonKnown = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
        if (moonKnown != null) {
            handleMoonlightAction(moonKnown)
            return
        }
        val moonDisc = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
        if (moonDisc != null) {
            hooks.pairMoonlight(moonDisc.host)
            return
        }
        val btSummary = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
        if (btSummary != null) {
            handleBluetoothAction(btSummary)
        }
    }

    private fun handleMoonlightAction(row: MoonlightRow.Known) {
        val online = row.summary.live == LinkState.Connected
        val action = moonlightActionDisplay(row, online)
        when (action.kind) {
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
                val host = deps.moonlight.rememberedHost(row.summary.id) ?: return
                hooks.pairMoonlight(host)
            }
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> deps.moonlight.disconnect(row.summary.id)
            PcActionKind.OPEN_MOUSE -> selectConnection(row.summary.id)
            else -> Unit
        }
    }

    private fun handleBluetoothAction(summary: com.tinkernorth.dish.composer.ConnectionSummary) {
        val action = bluetoothActionDisplay(summary) ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(summary.id)
            PcActionKind.PAIR_AGAIN -> hooks.onBlockerAction("bt-stale:${summary.id}")
            PcActionKind.CANCEL -> deps.btRegistry.stop(summary.id)
            else -> Unit
        }
    }

    private fun handleSatelliteAction(row: SatelliteRow.Known) {
        val action = mapSatelliteKnownCard(row).action ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> deps.hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> deps.satellite.disconnect(row.summary.id)
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
                val remembered = deps.satellite.remembered().firstOrNull { it.id == row.summary.id }
                if (remembered != null) openPairing(remembered.toDiscovered())
            }
            PcActionKind.OPEN_MOUSE -> openMouseForSatellite(row)
            PcActionKind.HOW_TO_UPDATE, PcActionKind.UPDATE_DISH ->
                hooks.openExternalUrl(deps.context.getString(R.string.url_github))
        }
    }

    private fun handlePcDetail(
        connectionId: String,
        intent: PcDetailIntent,
        connectionsUi: ConnectionsUiState,
    ) {
        when (intent) {
            PcDetailIntent.PrimaryAction -> handleConnectionPrimary(connectionId, connectionsUi)
            PcDetailIntent.OpenMouse -> openMouseForConnection(connectionId, connectionsUi)
            PcDetailIntent.Disconnect -> disconnectConnection(connectionId)
            PcDetailIntent.PairAgain -> pairAgainConnection(connectionId)
            PcDetailIntent.ForgetConfirmed -> {
                deps.hub.forgetConnection(connectionId)
                navViewModel.update { it.copy(selectedConnectionId = null) }
            }
            PcDetailIntent.InspectHost -> {
                val label = deps.hub.summary(connectionId)?.label ?: connectionId
                deps.nav.toHostInspector(connectionId, label)
            }
            is PcDetailIntent.OpenController -> requestSelectController(intent.slotId)
        }
    }

    private fun disconnectConnection(connectionId: String) {
        deps.satellite.disconnect(connectionId)
        deps.moonlight.disconnect(connectionId)
        if (isBluetoothSessionId(connectionId)) deps.btRegistry.disconnect(connectionId)
    }

    private fun pairAgainConnection(connectionId: String) {
        val rememberedSat = deps.satellite.remembered().firstOrNull { it.id == connectionId }
        if (rememberedSat != null) {
            openPairing(rememberedSat.toDiscovered())
            return
        }
        val moonlightHost = deps.moonlight.rememberedHost(connectionId)
        if (moonlightHost != null) {
            hooks.pairMoonlight(moonlightHost)
        }
    }

    private fun openMouseForConnection(
        connectionId: String?,
        connectionsUi: ConnectionsUiState,
    ) {
        val target =
            if (connectionId != null) {
                connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
            } else {
                connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull {
                    it.summary.live == LinkState.Connected && it.mouseControlSupported
                }
            } ?: return
        openMouseForSatellite(target)
    }

    private fun openMouseForSatellite(row: SatelliteRow.Known) {
        if (row.summary.live != LinkState.Connected || !row.mouseControlSupported) return
        val slotId =
            row.summary.boundSlotIds.firstOrNull()
                ?: if (row.sessionScopedPointer) MouseOverlayActivity.SLOT_SESSION_POINTER else return
        deps.nav.toMouse(connectionId = row.summary.id, slotId = slotId)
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
        navViewModel.update {
            it.copy(
                activePairing =
                    active.copy(
                        awaitingApproval = true,
                        remainingSec = PAIRING_COUNTDOWN_SECONDS,
                        errorMessage = null,
                    ),
            )
        }
        deps.satellite.requestApproval(active.server, active.clientPin)
    }

    private fun handleSettingsIntent(intent: SettingsIntent) {
        if (handleSettingsPreferenceIntent(intent)) return
        handleSettingsNavigationIntent(intent)
    }

    private fun handleSettingsPreferenceIntent(intent: SettingsIntent): Boolean {
        when (intent) {
            is SettingsIntent.SetDeviceName -> deps.settingsViewModel.setDeviceName(intent.name)
            SettingsIntent.ResetDeviceName -> deps.settingsViewModel.resetDeviceName()
            is SettingsIntent.SetThemeMode -> deps.settingsViewModel.setThemeMode(intent.mode)
            is SettingsIntent.SetGlobalMotion -> deps.settingsViewModel.setGlobalMotion(intent.enabled)
            is SettingsIntent.SetGlobalRumble -> deps.settingsViewModel.setGlobalRumble(intent.enabled)
            is SettingsIntent.SetGlobalTouchpad -> deps.settingsViewModel.setGlobalTouchpad(intent.enabled)
            is SettingsIntent.SetGlobalLightBar -> deps.settingsViewModel.setGlobalLightBar(intent.mode)
            is SettingsIntent.SetDimTimeout -> deps.settingsViewModel.setDimTimeout(intent.timeout)
            is SettingsIntent.SetLeaveBehavior -> deps.settingsViewModel.setLeaveBehavior(intent.behavior)
            is SettingsIntent.SetUsbDefaultPath -> deps.settingsViewModel.setUsbDefaultPath(intent.path)
            is SettingsIntent.SetUsbAutoClaim -> deps.settingsViewModel.setUsbAutoClaim(intent.autoClaim)
            is SettingsIntent.SetPadTitleBar -> deps.settingsViewModel.setPadTitleBar(intent.shown)
            else -> return false
        }
        return true
    }

    private fun handleSettingsNavigationIntent(intent: SettingsIntent) {
        when (intent) {
            SettingsIntent.OpenPadArrange -> deps.nav.toPadArrange()
            is SettingsIntent.SetAppUpdateChecks -> deps.settingsViewModel.setAppUpdateChecks(intent.enabled)
            SettingsIntent.CheckOrDownloadAppUpdate -> openUpdateDownload()
            is SettingsIntent.SetControllerDbChecks -> deps.settingsViewModel.setControllerDbChecks(intent.enabled)
            SettingsIntent.CheckControllerDbNow -> deps.settingsViewModel.checkControllerDbNow()
            SettingsIntent.OpenSetupWizard -> deps.nav.toSetupInput()
            SettingsIntent.OpenHelp -> deps.nav.toHelp()
            SettingsIntent.TurnOnNotifications -> hooks.turnOnNotifications()
            SettingsIntent.OpenDiagnostics -> deps.nav.toDiagnostics()
            is SettingsIntent.SetCrashReporting -> deps.settingsViewModel.setCrashReporting(intent.enabled)
            SettingsIntent.OpenPrivacyPolicy ->
                hooks.openExternalUrl(deps.context.getString(R.string.url_privacy_policy))
            SettingsIntent.OpenLicenses -> deps.nav.toLicenses()
            SettingsIntent.OpenSupportDish -> deps.nav.toDonate()
            else -> Unit
        }
    }

    private fun openUpdateDownload() {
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

    private fun findRow(
        slotId: String,
        mainUi: MainUiState,
    ): ControllerRow? = controllerRowsFrom(mainUi).firstOrNull { it.slot.id == slotId }
}

enum class ShellSessionAction {
    DIM_NOW,
    FLOAT_TILE,
    BACKGROUND,
    TOGGLE_MIC_MUTE,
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

private fun stripPairingForChrome(state: ShellNavigationState): ShellNavigationState = state.copy(activePairing = null)

internal fun isSatelliteConnectedInUi(
    connections: ConnectionsUiState,
    connectionId: String,
): Boolean =
    connections.satelliteRows.any {
        it is SatelliteRow.Known && it.summary.id == connectionId && it.summary.live == LinkState.Connected
    }
