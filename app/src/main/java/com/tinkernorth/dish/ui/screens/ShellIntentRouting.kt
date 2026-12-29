// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ShellNavEffect
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.source.screen.refreshAllConnected
import com.tinkernorth.dish.source.screen.refreshAsync
import com.tinkernorth.dish.ui.connections.ConnectionsUiState

internal class ShellIntentRouteDeps(
    val viewModels: MainShellViewModels,
    val sessionVms: MainShellSessionViewModels,
    val hostServices: ShellHostServices,
    val screenServices: ShellScreenServices?,
    val hooks: MainShellActivityHooks,
    val platform: ShellPlatformBridge,
    val playHandler: ShellPlayCommandHandler,
    val controllerHandler: ShellControllerCommandHandler,
    val connectionHandler: ShellConnectionCommandHandler,
)

/**
 * Pure intent routing table extracted from [ShellCommandDispatcher] to keep the dispatcher lean.
 */
internal class ShellIntentRouter(
    private val deps: ShellIntentRouteDeps,
    private val deepLinkDispatcher: ShellDeepLinkDispatcher,
    private val bridge: ShellNavBridge,
    private val dispatchNav: (ShellNavEvent, Boolean) -> ShellBackStackTransition,
    private val confirmDiscard: () -> Unit,
    private val closeAppLibrary: () -> Unit,
) {
    private val nav: MainShellNavigationViewModel get() = deps.sessionVms.nav
    private val pairing: SatellitePairingViewModel get() = deps.sessionVms.pairing

    fun route(intent: ShellIntent) {
        if (handleChromeIntent(intent)) return
        if (deps.controllerHandler.handle(intent, deps.viewModels.main.uiState.value)) return
        if (handleConnectionAndPlayIntent(intent, deps.viewModels.connections.ui.value)) return
        handlePairingOrSettingsIntent(intent)
    }

    private fun handleChromeIntent(intent: ShellIntent): Boolean {
        when (intent) {
            is ShellIntent.SelectPlace -> requestPlaceSwitch(intent.place)
            ShellIntent.NavigateBack -> handleKeyboardBack()
            is ShellIntent.OpenDeepLink ->
                deepLinkDispatcher.dispatch(
                    intent.deepLink,
                    deps.viewModels.main.uiState.value,
                    deps.viewModels.connections.ui.value,
                )
            ShellIntent.ConfirmDiscardNavigation -> confirmDiscard()
            ShellIntent.DismissDiscardNavigation -> nav.update { it.copy(pendingNavigation = null) }
            is ShellIntent.OpenSessionMouse -> deps.connectionHandler.openMouseForConnection(intent.connectionId)
            ShellIntent.DimNow -> deps.hooks.performSessionAction(ShellSessionAction.DimNow)
            ShellIntent.FloatTile -> deps.hooks.performSessionAction(ShellSessionAction.FloatTile)
            ShellIntent.KeepInBackground -> deps.hooks.performSessionAction(ShellSessionAction.Background)
            ShellIntent.ToggleMicMute -> deps.hooks.performSessionAction(ShellSessionAction.ToggleMicMute)
            ShellIntent.OpenUpdateDownload -> deps.connectionHandler.openUpdateDownload()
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
                deps.hooks.requestConnectionDiscovery(promptPermissionOnly = false)
                deps.screenServices?.screenController?.refreshAllConnected()
            }
            ShellIntent.RequestLocalNetworkPermission -> deps.hooks.requestConnectionDiscovery(promptPermissionOnly = true)
            ShellIntent.OpenAppSettings -> deps.hooks.openAppSettings()
            ShellIntent.OpenAddAddressSheet -> bridge.openAddAddressSheet()
            ShellIntent.DismissAddAddressSheet -> nav.update { it.copy(showAddAddressSheet = false, addAddressPrefill = null) }
            ShellIntent.AddBluetoothHost -> if (!deps.hostServices.isTelevision) deps.hooks.addBluetoothHost()
            ShellIntent.OpenGetSatellite ->
                deps.hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        deps.platform.string(R.string.url_github),
                        deps.platform.string(R.string.connections_get_satellite),
                    ),
                )
            is ShellIntent.BlockerAction -> deps.hooks.onBlockerAction(intent.blockerId)
            is ShellIntent.SelectConnection ->
                bridge.selectConnection(
                    intent.connectionId,
                    scrollToScreenAndSound = intent.scrollToScreenAndSound && intent.connectionId != null,
                )
            is ShellIntent.PlayTile -> deps.playHandler.handlePlayTile(intent.connectionId, intent.appId, connectionsUi)
            is ShellIntent.PlaySoundToggle -> deps.playHandler.handlePlaySoundToggle(intent.connectionId, intent.currentlyOn)
            is ShellIntent.PlayStop -> deps.playHandler.handlePlayStop(intent.connectionId)
            is ShellIntent.PlayFix -> deps.playHandler.handlePlayFix(intent.connectionId, connectionsUi)
            is ShellIntent.PlayContextMenu -> deps.playHandler.handlePlayContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.OpenPlayDestination -> deps.playHandler.handleOpenPlayDestination(intent.connectionId)
            is ShellIntent.PlayLiveAction -> deps.playHandler.handlePlayLiveAction(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.RefreshPlayHost -> deps.screenServices?.screenController?.refreshAsync(intent.connectionId)
            is ShellIntent.OpenAppLibrary -> bridge.openAppLibrary(intent.connectionId)
            ShellIntent.CloseAppLibrary -> closeAppLibrary()
            is ShellIntent.OpenPcStreamQuality -> bridge.openPcStreamQuality(intent.connectionId)
            ShellIntent.DismissPcStreamQuality -> nav.update { it.copy(streamQualityConnectionId = null) }
            is ShellIntent.ConnectionPrimary -> deps.connectionHandler.handleConnectionPrimary(intent.connectionId, connectionsUi)
            is ShellIntent.ConnectionSecondary -> bridge.selectConnection(intent.connectionId)
            is ShellIntent.PcContextMenu -> deps.connectionHandler.handlePcContextMenu(intent.connectionId, intent.actionId, connectionsUi)
            is ShellIntent.ConfirmContextForget -> deps.connectionHandler.confirmForgetConnection(intent.connectionId)
            ShellIntent.DismissContextForget -> nav.update { it.copy(pendingContextForget = null) }
            is ShellIntent.PcDetail -> deps.connectionHandler.handlePcDetail(intent.connectionId, intent.intent, connectionsUi)
            ShellIntent.DismissBindControllerPicker -> nav.update { it.copy(pendingBindControllerPicker = null) }
            is ShellIntent.SelectBindControllerFromPicker ->
                deps.controllerHandler.requestOpenEditBinding(intent.slotId, preselectedHostId = intent.connectionId)
            ShellIntent.DismissPairRelay -> nav.update { it.copy(pendingPairRelay = null) }
            ShellIntent.OpenPcFromPairRelay -> deps.connectionHandler.openPcFromPairRelay(connectionsUi)
            ShellIntent.CopyPairRelayCode -> deps.connectionHandler.copyPairRelayCode()
            else -> return false
        }
        return true
    }

    private fun handlePairingOrSettingsIntent(intent: ShellIntent) {
        when (intent) {
            is ShellIntent.SubmitPairingPin -> pairing.submitPin(intent.pin)
            ShellIntent.RetryPairingApproval -> pairing.retryApproval()
            is ShellIntent.SaveDeviceName -> deps.viewModels.settings.setDeviceName(intent.name)
            ShellIntent.DismissPairingSheet -> pairing.dismiss()
            is ShellIntent.Settings -> deps.connectionHandler.handleSettingsIntent(intent.intent)
            else -> Unit
        }
    }

    private fun requestPlaceSwitch(place: DishPlace) {
        val current = nav.state.value
        if (bridge.isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
            return
        }
        if (place == current.place) {
            if (current.editingBindingSlotId != null) {
                deps.controllerHandler.closeEditBindingImmediate()
                return
            }
            val transition = dispatchNav(ShellNavEvent.SelectTab(current.place.toShellPlace()), true)
            if (transition.effect == ShellNavEffect.ScrollActiveTabToTop) {
                nav.emitScrollToTop(current.place)
            }
            return
        }
        bridge.navigatePlace(place)
    }

    private fun handleKeyboardBack() {
        val current = nav.state.value
        when {
            current.pendingPairRelay != null -> nav.update { it.copy(pendingPairRelay = null) }
            current.showTvAddControllerDialog -> nav.update { it.copy(showTvAddControllerDialog = false) }
            current.streamQualityConnectionId != null -> nav.update { it.copy(streamQualityConnectionId = null) }
            current.selectedLibraryConnectionId != null -> closeAppLibrary()
            current.showingRemapForSlotId != null -> dispatchNav(ShellNavEvent.PopDetail, false).let { Unit }
            current.editingBindingSlotId != null && current.showingControllerSettingsFromBinding ->
                deps.controllerHandler.closeControllerSettingsFromBinding()
            current.editingBindingSlotId != null -> deps.controllerHandler.requestCloseEditBinding()
            current.backStack.size > 1 -> dispatchNav(ShellNavEvent.BackPressed, false).let { Unit }
        }
    }
}
