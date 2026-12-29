// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.SystemClock
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.nextDistinctPairingPin
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.MainUiState

internal fun MainShellController.openButtonRemapFor(slotId: String) {
    dispatchBackStack(
        com.tinkernorth.dish.composer.ShellNavEvent
            .PushDetail(
                com.tinkernorth.dish.composer.ShellEntry
                    .ButtonRemap(slotId),
            ),
        skipDirtyGuard = true,
    )
}

internal fun MainShellController.performUnbind(
    slotId: String,
    mainUi: MainUiState,
) {
    val row = findRow(slotId, mainUi)
    val streaming = row != null && deps.detailViewModel.detailFor(row).isStreaming
    val token = deps.detailViewModel.unbindWithUndo(slotId) ?: return
    if (!streaming) hooks.showUnbindUndoToast(token)
}

internal suspend fun MainShellController.submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult {
    val editingId = state.value.addAddressPrefill?.editingConnectionId
    return if (editingId != null) {
        deps.connectionsViewModel.updateRememberedSatelliteAddress(
            connectionId = editingId,
            address = address,
            onHostIdChanged = ::repointSelectedConnectionId,
            onPairingRequired = ::openPairing,
        )
    } else {
        deps.connectionsViewModel.submitManualSatellite(
            address = address,
            onPairingRequired = ::openPairing,
            onPairMoonlight = hooks::pairMoonlight,
        )
    }
}

internal suspend fun MainShellController.submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult {
    val editingId = state.value.addAddressPrefill?.editingConnectionId
    return if (editingId != null) {
        deps.connectionsViewModel.updateRememberedMoonlightAddress(
            connectionId = editingId,
            hostPort = hostPort,
            onHostIdChanged = ::repointSelectedConnectionId,
            onPairMoonlight = hooks::pairMoonlight,
        )
    } else {
        deps.connectionsViewModel.submitManualMoonlight(hostPort, onPairMoonlight = hooks::pairMoonlight)
    }
}

internal fun MainShellController.repointSelectedConnectionId(
    expectedOldId: String,
    newConnectionId: String,
) {
    navViewModel.update { current ->
        if (current.selectedConnectionId == expectedOldId) {
            current.copy(selectedConnectionId = newConnectionId)
        } else {
            current
        }
    }
}

internal fun MainShellController.submitPairingPin(pin: String) {
    val active = state.value.activePairing ?: return
    navViewModel.update { it.copy(activePairing = active.copy(submittingPin = true, errorMessage = null)) }
    deps.satellite.pairWithPin(active.server, pin)
}

internal fun MainShellController.retryPairingApproval() {
    val active = state.value.activePairing ?: return
    val nextPin = nextDistinctPairingPin(active.clientPin)
    val deadline = SystemClock.elapsedRealtime() + PAIRING_RETRY_COUNTDOWN_MS
    navViewModel.update {
        it.copy(
            activePairing =
                active.copy(
                    clientPin = nextPin,
                    awaitingApproval = true,
                    expiresAtElapsedMs = deadline,
                    errorMessage = null,
                ),
        )
    }
    deps.satellite.requestApproval(active.server, nextPin)
}

internal fun MainShellController.openGamepadFor(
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
    openGamepadOrPlaySurface(cid, slotId)
}

internal fun MainShellController.openTouchpadFor(
    slotId: String,
    mainUi: MainUiState,
) {
    val cid = mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: return
    if (mainUi.pointerBySlot[slotId]?.touchpadOpenable != true) return
    openTouchpadOrPlaySurface(cid, slotId)
}

internal fun MainShellController.findRow(
    slotId: String,
    mainUi: MainUiState,
): ControllerRow? = deps.mainViewModel.rowFor(slotId) ?: controllerRowsFrom(mainUi).firstOrNull { it.slot.id == slotId }

private const val PAIRING_RETRY_COUNTDOWN_MS = 120_000L
