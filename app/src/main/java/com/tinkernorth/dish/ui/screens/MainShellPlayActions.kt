// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ALL_APPS_TILE_ID
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.PcLiveActionKind
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SCREEN
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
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
        PcDetailIntent.OpenStreamRoster -> playSession?.openStreamRoster(connectionId)
        PcDetailIntent.OpenCastCompanion -> playSession?.openCastCompanion(connectionId)
        PcDetailIntent.WakePc -> handleWakePc(connectionId, connectionsUi)
        PcDetailIntent.SleepPc -> playSession?.sleepPc(connectionId)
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
    if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
        launchMoonlightHomeApp(connectionId, appId)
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

internal fun MainShellController.handleOpenPlayDestination(connectionId: String) {
    if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) return
    val video =
        screenController
            ?.screens
            ?.screenOf(connectionId)
            ?.state
            ?.video
    if (video is ScreenPlace.Cast) {
        playSession?.openCastCompanion(connectionId)
    } else {
        playSession?.openShowOnPicker(connectionId)
    }
}

internal fun MainShellController.handlePlayStop(connectionId: String) {
    if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
        deps.moonlight.disconnect(connectionId)
        return
    }
    playSession?.onStopPicture(connectionId)
}

internal fun MainShellController.handlePlayLiveAction(
    connectionId: String,
    actionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val action = PcLiveActionKind.entries.firstOrNull { it.name == actionId } ?: return
    when (action) {
        PcLiveActionKind.JOIN_STREAM ->
            playSession?.onJoinActiveStream(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
        PcLiveActionKind.START_NEW_SCREEN -> {
            val panel = viewerDeviceSource?.panel()
            val resolved =
                if (panel != null) {
                    streamSettings?.resolve(hostId = connectionId, appId = null, panel = panel)
                } else {
                    null
                }
            val targetWidth = resolved?.targetWidth ?: panel?.width ?: 1920
            val targetHeight = resolved?.targetHeight ?: panel?.height ?: 1080
            val targetRefresh = resolved?.targetRefreshHz ?: panel?.refreshHz ?: 60
            val targetHdr =
                when (resolved?.effective?.hdr) {
                    com.tinkernorth.dish.core.model.StreamHdrPreference.OFF -> false
                    com.tinkernorth.dish.core.model.StreamHdrPreference.ON -> true
                    else -> panel?.hdr10 == true
                }
            playSession?.onStartNewScreen(
                connectionId = connectionId,
                bindContext = buildPlayAutoBindContext(connectionId, connectionsUi),
                width = targetWidth,
                height = targetHeight,
                refreshHz = targetRefresh,
                hdr10 = targetHdr,
            )
        }
        PcLiveActionKind.RETURN_TO_STREAM -> playSession?.onReturnToStream(connectionId)
        PcLiveActionKind.LEAVE_STREAM -> playSession?.onLeaveStream(connectionId)
        PcLiveActionKind.OPEN_REMOTE -> playSession?.openCastCompanion(connectionId)
        PcLiveActionKind.PULL_TO_THIS_DEVICE ->
            playSession?.onShowHere(connectionId, buildPlayAutoBindContext(connectionId, connectionsUi))
        PcLiveActionKind.STOP_CASTING -> playSession?.onStopPicture(connectionId)
        PcLiveActionKind.PLAY -> openAppLibrary(connectionId)
    }
}

internal fun MainShellController.handlePlayFix(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    if (connectionId.startsWith(MoonlightHost.ID_PREFIX)) {
        handleConnectionPrimary(connectionId, connectionsUi)
        return
    }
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
