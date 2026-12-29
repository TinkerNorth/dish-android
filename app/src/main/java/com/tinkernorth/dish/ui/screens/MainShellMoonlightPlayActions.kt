// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.SatelliteRow
import kotlinx.coroutines.launch

internal fun MainShellController.handleWakePc(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val mac = deps.connectionsViewModel.rememberedMacFor(connectionId) ?: return
    val ip = knownSatelliteRowForPlay(connectionId, connectionsUi)?.summary?.detail?.substringBefore(':')
    playSession?.wakePc(connectionId, mac, ip)
}

internal fun MainShellController.launchMoonlightHomeApp(
    connectionId: String,
    appId: String,
) {
    val settingsRepo = streamSettings
    val viewerDevice = viewerDeviceSource
    if (settingsRepo == null || viewerDevice == null) {
        openAppLibrary(connectionId)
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
    val panel = settingsRepo.panelState.value
    val resolved = settingsRepo.resolve(hostId = connectionId, appId = appId, panel = panel)
    navViewModel.viewModelScope.launch {
        val ok =
            deps.moonlight.playAppStream(
                hostId = connectionId,
                appId = appId,
                appName = rememberedName,
                resolved = resolved,
                device = viewerDevice,
            )
        if (ok) {
            val layer =
                if (deps.isTelevision) {
                    PlayLayer.NONE
                } else {
                    initialPlayLayerFor(connectionId, deps.hub.bindings.value)
                }
            deps.nav.toPlaySurface(connectionId = connectionId, initialLayer = layer)
        }
    }
}

internal fun MainShellController.togglePlaySoundHereFromMenu(connectionId: String) {
    val screen = screenController?.screens?.screenOf(connectionId)
    val state = screen?.state
    val currentlyOn =
        screen?.viewing != null &&
            state?.audio?.route == SoundRoute.ONE_DEVICE &&
            state.audio.on == ScreenPlace.Here
    playSession?.onSoundHereToggle(connectionId, currentlyOn = currentlyOn)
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
