// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.main.ControllerFixTarget
import com.tinkernorth.dish.ui.main.ControllerPrimaryTarget
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.main.mapControllerCard
import kotlinx.coroutines.flow.StateFlow

private const val PAIRING_COUNTDOWN_SECONDS = 120

internal data class ActivePairingState(
    val server: DiscoveredServer,
    val clientPin: String,
    val remainingSec: Int = PAIRING_COUNTDOWN_SECONDS,
    val awaitingApproval: Boolean = true,
    val submittingPin: Boolean = false,
    val wrongPinCount: Int = 0,
    val errorMessage: String? = null,
)

internal data class ShellNavigationState(
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val updateChipDismissed: Boolean = false,
    val activePairing: ActivePairingState? = null,
)

internal class MainShellDeps(
    val context: Context,
    val mainViewModel: MainViewModel,
    val detailViewModel: ControllerDetailViewModel,
    val settingsViewModel: DishSettingsViewModel,
    val satellite: SatelliteConnectionManager,
    val moonlight: MoonlightConnectionManager,
    val hub: ConnectionCoordinator,
    val notifications: DishNotifications,
    val nav: DishNavigator,
)

internal class MainShellController(
    private val deps: MainShellDeps,
    private val navViewModel: MainShellNavigationViewModel,
    private val hooks: MainShellActivityHooks,
) {
    val state: StateFlow<ShellNavigationState> get() = navViewModel.state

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
        val id = satelliteConnectionIdFor(active.server)
        val connected =
            connections.satelliteRows.any {
                it is SatelliteRow.Known && it.summary.id == id && it.summary.live == LinkState.Connected
            }
        if (connected) navViewModel.update { it.copy(activePairing = null) }
    }

    fun tickPairingCountdown() {
        navViewModel.update { current ->
            val active = current.activePairing ?: return@update current
            if (!active.awaitingApproval || active.remainingSec <= 0) return@update current
            val next = active.remainingSec - 1
            current.copy(activePairing = active.copy(remainingSec = next, awaitingApproval = next > 0))
        }
    }

    fun handle(
        intent: ShellIntent,
        mainUi: MainUiState,
        connectionsUi: ConnectionsUiState,
    ) {
        if (handleChromeIntent(intent, connectionsUi)) return
        if (handleControllerIntent(intent, mainUi)) return
        if (handleConnectionIntent(intent, connectionsUi)) return
        handlePairingOrSettingsIntent(intent)
    }

    private fun handleChromeIntent(
        intent: ShellIntent,
        connectionsUi: ConnectionsUiState,
    ): Boolean {
        when (intent) {
            is ShellIntent.SelectPlace -> navViewModel.update { it.copy(place = intent.place, showingRemapForSlotId = null) }
            is ShellIntent.OpenSessionMouse -> openMouseForConnection(intent.connectionId, connectionsUi)
            ShellIntent.DimNow -> hooks.dimNow()
            ShellIntent.FloatTile -> hooks.leaveSession(SessionLeaveMode.FLOAT_TILE)
            ShellIntent.KeepInBackground -> hooks.leaveSession(SessionLeaveMode.BACKGROUND)
            ShellIntent.ToggleMicMute -> hooks.toggleMicMute()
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
            is ShellIntent.SelectController -> selectController(intent.slotId)
            is ShellIntent.ControllerPrimary -> handleControllerPrimary(intent.slotId, mainUi)
            is ShellIntent.ControllerSecondary -> deps.nav.toConfigureBindings(intent.slotId)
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
            ShellIntent.ScanConnections -> hooks.scanConnections()
            ShellIntent.OpenAddAddressSheet -> navViewModel.update { it.copy(showAddAddressSheet = true) }
            ShellIntent.DismissAddAddressSheet -> navViewModel.update { it.copy(showAddAddressSheet = false) }
            is ShellIntent.SubmitManualSatellite -> connectManualSatellite(intent.address)
            is ShellIntent.SubmitManualMoonlight -> connectManualMoonlight(intent.hostPort)
            ShellIntent.AddBluetoothHost -> deps.nav.toConnections()
            is ShellIntent.BlockerAction -> hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection -> selectConnection(intent.connectionId)
            is ShellIntent.ConnectionPrimary -> handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> deps.nav.toConnections()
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
            ShellIntent.DismissPairingSheet -> navViewModel.update { it.copy(activePairing = null) }
            is ShellIntent.Settings -> handleSettingsIntent(intent.intent)
            else -> Unit
        }
    }

    private fun selectController(slotId: String?) {
        navViewModel.update {
            it.copy(
                place = if (slotId != null) DishPlace.CONTROLLERS else it.place,
                selectedSlotId = slotId,
                showingRemapForSlotId = null,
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
            ControllerPrimaryTarget.OPEN_CONFIG -> deps.nav.toConfigureBindings(slotId)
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
            ControllerFixTarget.OPEN_CONFIG -> deps.nav.toConfigureBindings(slotId)
        }
    }

    private fun handleDetailIntent(
        slotId: String,
        intent: ControllerDetailIntent,
        mainUi: MainUiState,
    ) {
        if (handleDetailToggleIntent(slotId, intent)) return
        when (intent) {
            ControllerDetailIntent.OpenBindingEditor -> deps.nav.toConfigureBindings(slotId)
            ControllerDetailIntent.UnbindConfirmed -> performUnbind(slotId, mainUi)
            ControllerDetailIntent.OpenButtonRemap -> navViewModel.update { it.copy(showingRemapForSlotId = slotId) }
            ControllerDetailIntent.CheckButtons -> {
                val slot = mainUi.slots.firstOrNull { it.id == slotId }
                deps.nav.toInputInspector(slotId, slot?.name.orEmpty())
            }
            ControllerDetailIntent.OpenSettingsForwardedFeatures -> navViewModel.update { it.copy(place = DishPlace.SETTINGS) }
            ControllerDetailIntent.RequestMicPermission -> hooks.requestMicPermission()
            else -> Unit
        }
    }

    private fun handleDetailToggleIntent(
        slotId: String,
        intent: ControllerDetailIntent,
    ): Boolean {
        when (intent) {
            is ControllerDetailIntent.SetMotion -> deps.detailViewModel.setMotion(slotId, intent.enabled)
            is ControllerDetailIntent.SetRumble -> deps.detailViewModel.setRumble(slotId, intent.enabled)
            is ControllerDetailIntent.SetTrackpadPick -> deps.detailViewModel.setTrackpadPick(slotId, intent.pick)
            is ControllerDetailIntent.SetMic ->
                if (deps.detailViewModel.setMic(slotId, intent.enabled)) hooks.requestMicPermission()
            is ControllerDetailIntent.SetSpeaker -> deps.detailViewModel.setSpeaker(slotId, intent.enabled)
            is ControllerDetailIntent.SetUsbDirect -> deps.detailViewModel.setUsbDirect(slotId, intent.direct)
            is ControllerDetailIntent.SetDeadzones -> deps.detailViewModel.setDeadzones(slotId, intent.left, intent.right)
            ControllerDetailIntent.ResetDeadzones -> deps.detailViewModel.resetDeadzones(slotId)
            else -> return false
        }
        return true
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
        val moonDisc = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
        if (moonDisc != null) {
            hooks.pairMoonlight(moonDisc.host)
        } else {
            deps.nav.toConnections()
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
            PcDetailIntent.Disconnect -> deps.satellite.disconnect(connectionId)
            PcDetailIntent.PairAgain -> {
                val remembered = deps.satellite.remembered().firstOrNull { it.id == connectionId }
                if (remembered != null) openPairing(remembered.toDiscovered())
            }
            PcDetailIntent.ForgetConfirmed -> {
                deps.hub.forgetConnection(connectionId)
                navViewModel.update { it.copy(selectedConnectionId = null) }
            }
            PcDetailIntent.InspectHost -> {
                val label = deps.hub.summary(connectionId)?.label ?: connectionId
                deps.nav.toHostInspector(connectionId, label)
            }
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

    private fun connectManualSatellite(address: ParsedSatelliteAddress) {
        deps.satellite.connect(
            DiscoveredServer(
                name = address.host,
                ip = address.host,
                udpPort = address.udpPort,
                pairPort = address.httpsPort,
                httpPort = address.httpsPort,
                source = DiscoverySource.MANUAL,
            ),
        )
    }

    private fun connectManualMoonlight(hostPort: ParsedHostPort) {
        deps.moonlight.addManualHost(hostPort.host, hostPort.port)
    }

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

enum class SessionLeaveMode {
    FLOAT_TILE,
    BACKGROUND,
}

internal interface MainShellActivityHooks {
    fun dimNow()

    fun leaveSession(mode: SessionLeaveMode)

    fun toggleMicMute()

    fun scanConnections()

    fun onBlockerAction(blockerId: String)

    fun turnOnNotifications()

    fun requestMicPermission()

    fun pairMoonlight(host: MoonlightHost)

    fun openExternalUrl(url: String)

    fun showUnbindUndoToast(token: UnboundUndoToken)
}
