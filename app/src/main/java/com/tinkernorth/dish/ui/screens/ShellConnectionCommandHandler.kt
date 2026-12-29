// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LeavingPcAct
import com.tinkernorth.dish.composer.LeavingTvNote
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.leavingTvNoteFor
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.resolveServerById
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.bluetoothActionDisplay
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.connections.moonlightActionDisplay
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import kotlinx.coroutines.flow.StateFlow

@Stable
internal class ShellConnectionCommandHandler(
    private val viewModels: MainShellViewModels,
    private val sessionVms: MainShellSessionViewModels,
    private val hostServices: ShellHostServices,
    private val screenServices: ShellScreenServices?,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
    private val router: ShellNavBridge,
    private val controllerHandler: ShellControllerCommandHandler,
    private val playHandler: ShellPlayCommandHandler,
) {
    private val nav: MainShellNavigationViewModel get() = sessionVms.nav
    private val pairing: SatellitePairingViewModel get() = sessionVms.pairing

    fun handleConnectionPrimary(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val satKnown = connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
        val satDisc =
            connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
                satelliteConnectionIdFor(it.server) == connectionId
            }
        val moonKnown = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
        val moonDisc = connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
        val btSummary = connectionsUi.bluetoothSummaries.firstOrNull { it.id == connectionId }
        when {
            satKnown != null -> handleSatelliteAction(satKnown)
            satDisc != null -> pairing.openPairing(satDisc.server)
            moonKnown != null -> handleMoonlightAction(moonKnown)
            moonDisc != null -> hooks.pairMoonlight(moonDisc.host)
            btSummary != null -> handleBluetoothAction(btSummary)
        }
    }

    fun handlePcDetail(
        connectionId: String,
        intent: PcDetailIntent,
        connectionsUi: ConnectionsUiState,
    ) {
        when (intent) {
            PcDetailIntent.PrimaryAction -> handleConnectionPrimary(connectionId, connectionsUi)
            PcDetailIntent.OpenMouse -> openMouseForConnection(connectionId, connectionsUi)
            PcDetailIntent.Disconnect -> disconnectConnection(connectionId)
            PcDetailIntent.PairAgain, PcDetailIntent.ReopenPairing -> pairAgainConnection(connectionId)
            PcDetailIntent.ForgetConfirmed -> {
                hostServices.hub.forgetConnection(connectionId)
                nav.update { it.copy(selectedConnectionId = null) }
            }
            PcDetailIntent.InspectHost -> {
                val label = hostServices.hub.summary(connectionId)?.label ?: connectionId
                hostServices.nav.toHostInspector(connectionId, label)
            }
            PcDetailIntent.PinToHomeScreen -> {
                val (label, kind) = resolveConnectionKindForShortcut(connectionId, connectionsUi) ?: return
                hooks.performSessionAction(ShellSessionAction.PinPcShortcut(connectionId, label, kind))
            }
            PcDetailIntent.BindController -> controllerHandler.startBindControllerToConnection(connectionId, connectionsUi)
            PcDetailIntent.EditAddress -> openEditAddressForConnection(connectionId)
            PcDetailIntent.CopyAddress -> copyConnectionAddress(connectionId, connectionsUi)
            is PcDetailIntent.OpenController -> router.openEditBinding(intent.slotId)
            else -> playHandler.handlePcDetailPlayIntent(connectionId, intent, connectionsUi)
        }
    }

    fun handlePcContextMenu(
        connectionId: String,
        actionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        when (actionId) {
            MENU_PC_OPEN -> router.selectConnection(connectionId)
            MENU_PC_PRIMARY -> handleConnectionPrimary(connectionId, connectionsUi)
            MENU_PC_OPEN_MOUSE -> openMouseForConnection(connectionId, connectionsUi)
            MENU_PC_DISCONNECT -> disconnectOrCancelConnection(connectionId, connectionsUi)
            MENU_PC_FORGET -> promptForgetConnection(connectionId, connectionsUi)
        }
    }

    fun confirmForgetConnection(connectionId: String) {
        hostServices.hub.forgetConnection(connectionId)
        nav.update {
            it.copy(
                pendingContextForget = null,
                selectedConnectionId = if (it.selectedConnectionId == connectionId) null else it.selectedConnectionId,
            )
        }
    }

    fun pairAgainConnection(connectionId: String) {
        if (pairing.openPairingById(connectionId)) return
        val satServer = hostServices.satellite.resolveServerById(connectionId)
        if (satServer != null) {
            pairing.openPairing(satServer)
            return
        }
        hostServices.moonlight.rememberedHost(connectionId)?.let(hooks::pairMoonlight)
    }

    fun openMouseForConnection(
        connectionId: String?,
        connectionsUi: ConnectionsUiState = ConnectionsUiState.Empty,
    ) {
        val connectionsFlow: StateFlow<*> = hostServices.hub.connections
        val liveConns = (connectionsFlow.value as? List<*>)?.filterIsInstance<ConnectionSummary>().orEmpty()
        if (liveConns.isNotEmpty()) {
            val (targetId, slotId) =
                resolveLiveMouseTarget(connectionId, liveConns, viewModels.main.currentHostFeatures()) ?: return
            if (playHandler.isShowingPictureHere(targetId)) {
                hostServices.nav.toPlaySurface(connectionId = targetId, initialLayer = PlayLayer.MOUSE)
            } else {
                hostServices.nav.toMouse(connectionId = targetId, slotId = slotId)
            }
            return
        }
        val target =
            if (connectionId != null) {
                connectionsUi.satelliteRows
                    .filterIsInstance<SatelliteRow.Known>()
                    .firstOrNull { it.summary.id == connectionId }
            } else {
                connectionsUi.satelliteRows
                    .filterIsInstance<SatelliteRow.Known>()
                    .firstOrNull { it.summary.live == LinkState.Connected && it.mouseControlSupported }
            } ?: return
        openMouseForSatellite(target)
    }

    suspend fun submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult {
        val editingId =
            nav.state.value.addAddressPrefill
                ?.editingConnectionId
        return if (editingId != null) {
            viewModels.connections.updateRememberedSatelliteAddress(
                connectionId = editingId,
                address = address,
                onHostIdChanged = nav::repointSelectedConnectionId,
                onPairingRequired = pairing::openPairing,
            )
        } else {
            viewModels.connections.submitManualSatellite(
                address = address,
                onPairingRequired = pairing::openPairing,
                onPairMoonlight = hooks::pairMoonlight,
            )
        }
    }

    suspend fun submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult {
        val editingId =
            nav.state.value.addAddressPrefill
                ?.editingConnectionId
        return if (editingId != null) {
            viewModels.connections.updateRememberedMoonlightAddress(
                connectionId = editingId,
                hostPort = hostPort,
                onHostIdChanged = nav::repointSelectedConnectionId,
                onPairMoonlight = hooks::pairMoonlight,
            )
        } else {
            viewModels.connections.submitManualMoonlight(hostPort, onPairMoonlight = hooks::pairMoonlight)
        }
    }

    fun openPcFromPairRelay(connectionsUi: ConnectionsUiState) {
        val relay = nav.state.value.pendingPairRelay ?: return
        nav.update { it.copy(pendingPairRelay = null) }
        val wantMoonlight = relay.protocol.equals("moonlight", ignoreCase = true)
        val matchId = findConnectionIdForPairRelay(relay, connectionsUi, wantMoonlight)
        if (matchId != null) {
            val discoveredSat =
                connectionsUi.satelliteRows
                    .filterIsInstance<SatelliteRow.Discovered>()
                    .firstOrNull { satelliteConnectionIdFor(it.server) == matchId }
            if (discoveredSat != null) {
                router.navigatePlace(DishPlace.CONNECTIONS)
                pairing.openPairing(discoveredSat.server)
            } else {
                router.dispatch(ShellIntent.SelectConnection(matchId))
            }
            return
        }
        val hostText = relay.host.orEmpty()
        if (hostText.isNotBlank()) {
            viewModels.binding.clear()
            nav.openAddAddressPrefilled(
                DishDeepLink.CustomConnection(
                    kind = if (wantMoonlight) AddHostTargetKind.MOONLIGHT else AddHostTargetKind.SATELLITE,
                    host = hostText,
                ),
            )
            router.notifyPlayNavigationChanged()
        } else {
            router.navigatePlace(DishPlace.CONNECTIONS)
        }
    }

    fun copyPairRelayCode() {
        val relay = nav.state.value.pendingPairRelay ?: return
        platform.copyToClipboard("Dish pairing code", relay.pin)
        hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.dish_tv_pair_code_copied))
    }

    fun handleSettingsIntent(intent: SettingsIntent) {
        dispatchSettingsIntent(
            intent = intent,
            viewModel = viewModels.settings,
            callbacks = ShellSettingsCallbacks(viewModels.settings, hostServices.nav, hooks, platform),
        )
    }

    fun openUpdateDownload() {
        val url = viewModels.settings.checkOrDownloadUrl() ?: return
        hooks.openExternalUrl(url)
    }

    private fun handleMoonlightAction(row: MoonlightRow.Known) {
        val online = row.summary.live == LinkState.Connected
        val action = moonlightActionDisplay(row, online)
        when (action.kind) {
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
                val host = hostServices.moonlight.rememberedHost(row.summary.id) ?: return
                hooks.pairMoonlight(host)
            }
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hostServices.hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> hostServices.moonlight.disconnect(row.summary.id)
            PcActionKind.OPEN_MOUSE -> router.selectConnection(row.summary.id)
            else -> Unit
        }
    }

    private fun handleBluetoothAction(summary: ConnectionSummary) {
        val action = bluetoothActionDisplay(summary) ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hostServices.hub.reconnectForThePerson(summary.id)
            PcActionKind.PAIR_AGAIN -> hooks.onBlockerAction("bt-stale:${summary.id}")
            PcActionKind.CANCEL -> hostServices.btRegistry.stop(summary.id)
            else -> Unit
        }
    }

    private fun handleSatelliteAction(row: SatelliteRow.Known) {
        val action = mapSatelliteKnownCard(row).action ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hostServices.hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> hostServices.satellite.disconnect(row.summary.id)
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> {
                if (!pairing.openPairingById(row.summary.id)) {
                    hostServices.satellite.resolveServerById(row.summary.id)?.let(pairing::openPairing)
                }
            }
            PcActionKind.OPEN_MOUSE -> openMouseForSatellite(row)
            PcActionKind.HOW_TO_UPDATE ->
                hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        platform.string(R.string.url_github),
                        platform.string(R.string.dish_how_to_update),
                    ),
                )
            PcActionKind.UPDATE_DISH ->
                hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        platform.string(R.string.url_github),
                        platform.string(R.string.dish_update_dish),
                    ),
                )
        }
    }

    private fun disconnectConnection(connectionId: String) {
        hostServices.satellite.disconnect(connectionId)
        hostServices.moonlight.disconnect(connectionId)
        if (isBluetoothSessionId(connectionId)) hostServices.btRegistry.disconnect(connectionId)
    }

    private fun disconnectOrCancelConnection(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val connectingBt = connectionsUi.bluetoothSummaries.any { it.id == connectionId && it.live == LinkState.Connecting }
        if (connectingBt) hostServices.btRegistry.stop(connectionId) else disconnectConnection(connectionId)
    }

    private fun promptForgetConnection(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val (name, boundNames) = resolveBoundNamesForConnection(connectionId, connectionsUi) ?: return
        val screen = screenServices?.screenController?.screens?.screenOf(connectionId)
        val video = screen?.state?.video ?: ScreenPlace.Nowhere
        val tvNote =
            (leavingTvNoteFor(LeavingPcAct.FORGET, video) as? LeavingTvNote.AlsoStopsOn)?.let {
                platform.string(R.string.dish_also_stops_the_screen_on_s, it.tvName)
            }
        nav.update {
            it.copy(pendingContextForget = PendingForgetPrompt(connectionId, name, boundNames, tvNote))
        }
    }

    private fun openEditAddressForConnection(connectionId: String) {
        val satPrefill = viewModels.connections.rememberedSatelliteAddressPrefill(connectionId)
        if (satPrefill != null) {
            router.openAddAddressSheet(
                AddAddressPrefill(
                    kind = AddHostTargetKind.SATELLITE,
                    host = satPrefill.first,
                    udpPort = satPrefill.second,
                    editingConnectionId = connectionId,
                ),
            )
            return
        }
        val moonPrefill = viewModels.connections.rememberedMoonlightAddressPrefill(connectionId)
        if (moonPrefill != null) {
            router.openAddAddressSheet(
                AddAddressPrefill(
                    kind = AddHostTargetKind.MOONLIGHT,
                    host = moonPrefill,
                    editingConnectionId = connectionId,
                ),
            )
        }
    }

    private fun copyConnectionAddress(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val address = platform.pcAddressForCopy(connectionsUi, connectionId) ?: return
        if (platform.copyToClipboard(platform.string(R.string.pc_detail_copy_address), address)) {
            hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.pc_detail_address_copied))
        }
    }

    private fun openMouseForSatellite(row: SatelliteRow.Known) {
        if (row.summary.live != LinkState.Connected || !row.mouseControlSupported) return
        val slotId =
            row.summary.boundSlotIds.firstOrNull()
                ?: if (row.sessionScopedPointer) MouseOverlayActivity.SLOT_SESSION_POINTER else return
        if (playHandler.isShowingPictureHere(row.summary.id)) {
            hostServices.nav.toPlaySurface(connectionId = row.summary.id, initialLayer = PlayLayer.MOUSE)
        } else {
            hostServices.nav.toMouse(connectionId = row.summary.id, slotId = slotId)
        }
    }
}
