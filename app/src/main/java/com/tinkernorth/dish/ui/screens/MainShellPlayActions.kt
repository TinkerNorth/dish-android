// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ALL_APPS_TILE_ID
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SCREEN
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.SlotInputType

internal fun MainShellController.handlePcDetailPlayIntent(
    connectionId: String,
    intent: PcDetailIntent,
    connectionsUi: ConnectionsUiState,
) {
    when (intent) {
        is PcDetailIntent.PlayApp -> handlePcDetailPlayApp(connectionId, intent.appId, connectionsUi)
        is PcDetailIntent.CloseApp -> playSession?.onCloseApp(connectionId, intent.appId)
        PcDetailIntent.OpenShowOnPicker -> playSession?.openShowOnPicker(connectionId)
        PcDetailIntent.CloseShowOnPicker -> playSession?.closeShowOnPicker()
        PcDetailIntent.SelectShowOnOff -> {
            playSession?.closeShowOnPicker()
            playSession?.onStopPicture(connectionId)
        }
        PcDetailIntent.SelectShowOnThisPhone -> {
            playSession?.closeShowOnPicker()
            playSession?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
        }
        is PcDetailIntent.SelectShowOnCast ->
            playSession?.onShowOnCast(connectionId, intent.targetId, buildPlayAutoBindContext(connectionId, connectionsUi))
        PcDetailIntent.SelectSoundWithScreen -> playSession?.onSoundWithScreen(connectionId)
        PcDetailIntent.SelectSoundThisPhone -> playSession?.onSoundHereToggle(connectionId, currentlyOn = false)
        PcDetailIntent.SelectSoundOff -> playSession?.onSoundOff(connectionId)
        PcDetailIntent.OpenAppLibrary -> openAppLibrary(connectionId)
        PcDetailIntent.OpenStreamQuality -> openPcStreamQuality(connectionId)
        else -> Unit
    }
}

internal fun MainShellController.handlePlayTile(
    connectionId: String,
    appId: String,
    connectionsUi: ConnectionsUiState,
) {
    if (appId == ALL_APPS_TILE_ID) {
        openAppLibrary(connectionId)
        return
    }
    val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
    playSession?.onTileOrAppPlay(
        connectionId = connectionId,
        appId = appId,
        linkState = playCardLinkStateFor(row),
        origin = PendingPlayOrigin.Home,
        bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
    )
}

internal fun MainShellController.handlePlaySoundToggle(
    connectionId: String,
    currentlyOn: Boolean,
) {
    playSession?.onSoundHereToggle(connectionId, currentlyOn)
}

internal fun MainShellController.handlePlayStop(connectionId: String) {
    playSession?.onStopPicture(connectionId)
}

internal fun MainShellController.handlePlayFix(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
    val features = deps.hostFeatures[connectionId]
    val needsSatelliteForScreen =
        features != null && features.protocolVersion > 0 && features.protocolVersion < DISH_PROTOCOL_SCREEN
    when (playCardLinkStateFor(row)) {
        PlayCardLinkState.NOT_CONNECTED,
        PlayCardLinkState.PC_IS_BUSY,
        PlayCardLinkState.CONNECTION_LOST,
        -> deps.hub.reconnectForThePerson(connectionId)
        PlayCardLinkState.NEEDS_PAIRING,
        PlayCardLinkState.SECURITY_IDENTITY_CHANGED,
        -> pairAgainConnection(connectionId)
        PlayCardLinkState.SATELLITE_UPDATE_NEEDED ->
            hooks.performSessionAction(
                ShellSessionAction.OpenExternalUrl(
                    deps.context.getString(R.string.url_github),
                    deps.context.getString(R.string.dish_how_to_update),
                ),
            )
        PlayCardLinkState.DISH_UPDATE_NEEDED ->
            hooks.performSessionAction(
                ShellSessionAction.OpenExternalUrl(
                    deps.context.getString(R.string.url_github),
                    deps.context.getString(R.string.dish_update_dish),
                ),
            )
        PlayCardLinkState.ONLINE ->
            if (needsSatelliteForScreen) {
                hooks.performSessionAction(
                    ShellSessionAction.OpenExternalUrl(
                        deps.context.getString(R.string.url_github),
                        deps.context.getString(R.string.dish_how_to_update),
                    ),
                )
            } else {
                handleConnectionPrimary(connectionId, connectionsUi)
            }
        else -> handleConnectionPrimary(connectionId, connectionsUi)
    }
}

internal fun MainShellController.handlePlayContextMenu(
    connectionId: String,
    actionId: String,
    connectionsUi: ConnectionsUiState,
) {
    when (actionId) {
        MENU_PLAY_OPEN -> requestSelectConnection(connectionId)
        MENU_PLAY_FIX -> handlePlayFix(connectionId, connectionsUi)
        MENU_PLAY_SHOW_HERE ->
            playSession?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
        MENU_PLAY_SOUND_HERE -> togglePlaySoundHereFromMenu(connectionId)
        MENU_PLAY_SOUND_WITH_SCREEN -> playSession?.onSoundWithScreen(connectionId)
        MENU_PLAY_STOP -> playSession?.onStopPicture(connectionId)
    }
}

internal fun MainShellController.buildPlayAutoBindContext(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
): PlayAutoBindContext {
    val row = knownSatelliteRowForPlay(connectionId, connectionsUi)
    val pcName = row?.summary?.label ?: deps.hub.summary(connectionId)?.label ?: connectionId
    val usedSlots =
        if (row != null) {
            maxOf(row.summary.boundSlotIds.size, row.registeredPadNames.size) + row.otherSlots
        } else {
            0
        }
    val maxSlots = row?.maxSlots ?: 0
    val candidates =
        deps.mainViewModel.uiState.value.slots.map { slot ->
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

private fun MainShellController.togglePlaySoundHereFromMenu(connectionId: String) {
    val screen = screenController?.screens?.screenOf(connectionId)
    val state = screen?.state
    val currentlyOn =
        screen?.viewing != null &&
            state?.audio?.route == SoundRoute.ONE_DEVICE &&
            state.audio.on == ScreenPlace.Here
    playSession?.onSoundHereToggle(connectionId, currentlyOn = currentlyOn)
}

private fun MainShellController.handlePcDetailPlayApp(
    connectionId: String,
    appId: String,
    connectionsUi: ConnectionsUiState,
) {
    val row = knownSatelliteRowForPlay(connectionId, connectionsUi) ?: return
    playSession?.onTileOrAppPlay(
        connectionId = connectionId,
        appId = appId,
        linkState = playCardLinkStateFor(row),
        origin = PendingPlayOrigin.PcDetail(connectionId),
        bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
    )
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
