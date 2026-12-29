// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ALL_APPS_TILE_ID
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.PcLiveActionKind
import com.tinkernorth.dish.composer.PendingPlayOrigin
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamHdrPreference
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SCREEN
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.SlotInputType
import kotlinx.coroutines.launch

@Stable
internal class ShellPlayCommandHandler(
    private val viewModels: MainShellViewModels,
    private val sessionVms: MainShellSessionViewModels,
    private val hostServices: ShellHostServices,
    private val screenServices: ShellScreenServices?,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
    private val router: ShellNavBridge,
    private val connectionPrimary: (String, ConnectionsUiState) -> Unit,
    private val pairAgain: (String) -> Unit,
) {
    private val playSheets: PlaySheetsViewModel? get() = sessionVms.playSheets
    private val screenController get() = screenServices?.screenController

    fun isShowingPictureHere(connectionId: String): Boolean =
        screenController
            ?.screens
            ?.screenOf(connectionId)
            ?.viewing
            ?.picture != null

    fun notifyPlayNavigationChanged() {
        val current = sessionVms.nav.state.value
        playSheets?.onNavigationChanged(
            place = current.place,
            selectedConnectionId = current.selectedConnectionId,
            editingBinding = current.editingBindingSlotId != null,
        )
    }

    fun handlePcDetailPlayIntent(
        connectionId: String,
        intent: PcDetailIntent,
        connectionsUi: ConnectionsUiState,
    ) {
        when (intent) {
            is PcDetailIntent.PlayApp -> handlePcDetailPlayApp(connectionId, intent.appId, connectionsUi)
            is PcDetailIntent.CloseApp -> playSheets?.onCloseApp(connectionId, intent.appId)
            PcDetailIntent.OpenShowOnPicker -> playSheets?.openShowOnPicker(connectionId)
            PcDetailIntent.CloseShowOnPicker -> playSheets?.closeShowOnPicker()
            PcDetailIntent.SelectShowOnOff -> {
                playSheets?.closeShowOnPicker()
                playSheets?.onStopPicture(connectionId)
            }
            PcDetailIntent.SelectShowOnThisPhone -> {
                playSheets?.closeShowOnPicker()
                playSheets?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
            }
            is PcDetailIntent.SelectShowOnCast ->
                playSheets?.onShowOnCast(connectionId, intent.targetId, buildPlayAutoBindContext(connectionId, connectionsUi))
            PcDetailIntent.SelectSoundWithScreen -> playSheets?.onSoundWithScreen(connectionId)
            PcDetailIntent.SelectSoundThisPhone -> playSheets?.onSoundHereToggle(connectionId, currentlyOn = false)
            PcDetailIntent.SelectSoundOff -> playSheets?.onSoundOff(connectionId)
            PcDetailIntent.OpenAppLibrary -> router.openAppLibrary(connectionId)
            PcDetailIntent.OpenStreamQuality -> router.openPcStreamQuality(connectionId)
            PcDetailIntent.OpenStreamRoster -> playSheets?.openStreamRoster(connectionId)
            PcDetailIntent.OpenCastCompanion -> playSheets?.openCastCompanion(connectionId)
            PcDetailIntent.WakePc -> handleWakePc(connectionId, connectionsUi)
            PcDetailIntent.SleepPc -> playSheets?.sleepPc(connectionId)
            else -> Unit
        }
    }

    fun handlePlayTile(
        connectionId: String,
        appId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        if (appId == ALL_APPS_TILE_ID) {
            router.openAppLibrary(connectionId)
            return
        }
        if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
            launchMoonlightHomeApp(connectionId, appId)
            return
        }
        val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
        playSheets?.onTileOrAppPlay(
            connectionId = connectionId,
            appId = appId,
            linkState = playCardLinkStateFor(row),
            origin = PendingPlayOrigin.Home,
            bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
        )
    }

    fun handlePlaySoundToggle(
        connectionId: String,
        currentlyOn: Boolean,
    ) {
        playSheets?.onSoundHereToggle(connectionId, currentlyOn)
    }

    fun handleOpenPlayDestination(connectionId: String) {
        if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) return
        val video =
            screenController
                ?.screens
                ?.screenOf(connectionId)
                ?.state
                ?.video
        if (video is ScreenPlace.Cast) {
            playSheets?.openCastCompanion(connectionId)
        } else {
            playSheets?.openShowOnPicker(connectionId)
        }
    }

    fun handlePlayStop(connectionId: String) {
        if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
            hostServices.moonlight.disconnect(connectionId)
            return
        }
        playSheets?.onStopPicture(connectionId)
    }

    fun handlePlayLiveAction(
        connectionId: String,
        actionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val action = PcLiveActionKind.entries.firstOrNull { it.name == actionId } ?: return
        when (action) {
            PcLiveActionKind.JOIN_STREAM ->
                playSheets?.onJoinActiveStream(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
            PcLiveActionKind.START_NEW_SCREEN -> startNewScreen(connectionId, connectionsUi)
            PcLiveActionKind.RETURN_TO_STREAM -> playSheets?.onReturnToStream(connectionId)
            PcLiveActionKind.LEAVE_STREAM -> playSheets?.onLeaveStream(connectionId)
            PcLiveActionKind.OPEN_REMOTE -> playSheets?.openCastCompanion(connectionId)
            PcLiveActionKind.PULL_TO_THIS_DEVICE ->
                playSheets?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
            PcLiveActionKind.STOP_CASTING -> playSheets?.onStopPicture(connectionId)
            PcLiveActionKind.PLAY -> router.openAppLibrary(connectionId)
        }
    }

    fun handlePlayFix(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
            connectionPrimary(connectionId, connectionsUi)
            return
        }
        val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
        val features = viewModels.main.currentHostFeatures()[connectionId]
        val needsSatelliteForScreen =
            features != null && features.protocolVersion > 0 && features.protocolVersion < DISH_PROTOCOL_SCREEN
        when (playCardLinkStateFor(row)) {
            PlayCardLinkState.NOT_CONNECTED,
            PlayCardLinkState.PC_IS_BUSY,
            PlayCardLinkState.CONNECTION_LOST,
            -> hostServices.hub.reconnectForThePerson(connectionId)
            PlayCardLinkState.NEEDS_PAIRING,
            PlayCardLinkState.SECURITY_IDENTITY_CHANGED,
            -> pairAgain(connectionId)
            PlayCardLinkState.SATELLITE_UPDATE_NEEDED -> openUpdateGuide(R.string.dish_how_to_update)
            PlayCardLinkState.DISH_UPDATE_NEEDED -> openUpdateGuide(R.string.dish_update_dish)
            PlayCardLinkState.ONLINE ->
                if (needsSatelliteForScreen) {
                    openUpdateGuide(R.string.dish_how_to_update)
                } else {
                    connectionPrimary(connectionId, connectionsUi)
                }
            else -> connectionPrimary(connectionId, connectionsUi)
        }
    }

    fun handlePlayContextMenu(
        connectionId: String,
        actionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        when (actionId) {
            MENU_PLAY_OPEN -> router.selectConnection(connectionId)
            MENU_PLAY_FIX -> handlePlayFix(connectionId, connectionsUi)
            MENU_PLAY_SHOW_HERE -> playSheets?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
            MENU_PLAY_SOUND_HERE -> togglePlaySoundHereFromMenu(connectionId)
            MENU_PLAY_SOUND_WITH_SCREEN -> playSheets?.onSoundWithScreen(connectionId)
            MENU_PLAY_STOP -> playSheets?.onStopPicture(connectionId)
        }
    }

    fun buildPlayAutoBindContext(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ): PlayAutoBindContext {
        val row = knownSatelliteRowForPlay(connectionId, connectionsUi)
        val pcName = row?.summary?.label ?: hostServices.hub.summary(connectionId)?.label ?: connectionId
        val usedSlots =
            if (row != null) {
                maxOf(row.summary.boundSlotIds.size, row.registeredPadNames.size) + row.otherSlots
            } else {
                0
            }
        val maxSlots = row?.maxSlots ?: 0
        val candidates =
            viewModels.main.uiState.value.slots.map { slot ->
                AutoBindCandidate(
                    slotId = slot.id,
                    name = slot.name,
                    isPhysical = slot.inputType == SlotInputType.PHYSICAL,
                    isDisconnecting = slot.isDisconnecting,
                    boundConnectionId = slot.boundConnectionId,
                )
            }
        return PlayAutoBindContext(pcName = pcName, candidates = candidates, usedSlots = usedSlots, maxSlots = maxSlots)
    }

    private fun startNewScreen(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val panel = screenServices?.viewerDeviceSource?.panel()
        val resolved = panel?.let { screenServices.streamSettings?.resolve(hostId = connectionId, appId = null, panel = it) }
        val targetWidth = resolved?.targetWidth ?: panel?.width ?: 1920
        val targetHeight = resolved?.targetHeight ?: panel?.height ?: 1080
        val targetRefresh = resolved?.targetRefreshHz ?: panel?.refreshHz ?: 60
        val targetHdr =
            when (resolved?.effective?.hdr) {
                StreamHdrPreference.OFF -> false
                StreamHdrPreference.ON -> true
                else -> panel?.hdr10 == true
            }
        playSheets?.onStartNewScreen(
            connectionId = connectionId,
            bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
            width = targetWidth,
            height = targetHeight,
            refreshHz = targetRefresh,
            hdr10 = targetHdr,
        )
    }

    private fun handleWakePc(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val mac = viewModels.connections.rememberedMacFor(connectionId) ?: return
        val ip = knownSatelliteRowForPlay(connectionId, connectionsUi)?.summary?.detail?.substringBefore(':')
        playSheets?.wakePc(connectionId, mac, ip)
    }

    private fun launchMoonlightHomeApp(
        connectionId: String,
        appId: String,
    ) {
        val settingsRepo = screenServices?.streamSettings
        val viewerDevice = screenServices?.viewerDeviceSource
        if (settingsRepo == null || viewerDevice == null) {
            router.openAppLibrary(connectionId)
            return
        }
        val rememberedName =
            screenController
                ?.rememberedApps
                ?.value
                ?.get(connectionId)
                ?.apps
                ?.firstOrNull { it.id == appId }
                ?.name
                .orEmpty()
        val resolved = settingsRepo.resolve(hostId = connectionId, appId = appId, panel = settingsRepo.panelState.value)
        sessionVms.nav.viewModelScope.launch {
            val ok =
                hostServices.moonlight.playAppStream(
                    hostId = connectionId,
                    appId = appId,
                    appName = rememberedName,
                    resolved = resolved,
                    device = viewerDevice,
                )
            if (ok) {
                val layer =
                    if (hostServices.isTelevision) {
                        PlayLayer.NONE
                    } else {
                        initialPlayLayerFor(connectionId, hostServices.hub.bindings.value)
                    }
                hostServices.nav.toPlaySurface(connectionId = connectionId, initialLayer = layer)
            }
        }
    }

    private fun togglePlaySoundHereFromMenu(connectionId: String) {
        val screen = screenController?.screens?.screenOf(connectionId)
        val state = screen?.state
        val currentlyOn =
            screen?.viewing != null &&
                state?.audio?.route == SoundRoute.ONE_DEVICE &&
                state.audio.on == ScreenPlace.Here
        playSheets?.onSoundHereToggle(connectionId, currentlyOn = currentlyOn)
    }

    private fun handlePcDetailPlayApp(
        connectionId: String,
        appId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
        playSheets?.onTileOrAppPlay(
            connectionId = connectionId,
            appId = appId,
            linkState = playCardLinkStateFor(row),
            origin = PendingPlayOrigin.PcDetail(connectionId),
            bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
        )
    }

    private fun openUpdateGuide(titleRes: Int) {
        hooks.performSessionAction(
            ShellSessionAction.OpenExternalUrl(platform.string(R.string.url_github), platform.string(titleRes)),
        )
    }
}

internal fun knownSatelliteRowForPlay(
    connectionId: String?,
    connectionsUi: ConnectionsUiState,
): SatelliteRow.Known? =
    connectionId?.let { id ->
        connectionsUi.satelliteRows
            .filterIsInstance<SatelliteRow.Known>()
            .firstOrNull { it.summary.id == id }
    }
