// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.system.reportPcShortcutUsed
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.SlotInputType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal fun isMainUiHydrated(mainUi: MainUiState): Boolean =
    mainUi.slots.any { it.name.isNotBlank() || it.inputType == SlotInputType.PHYSICAL || it.boundConnectionId != null } ||
        mainUi.connections.isNotEmpty() ||
        mainUi.pointerBySlot.isNotEmpty()

internal fun isConnectionsUiHydrated(connectionsUi: ConnectionsUiState): Boolean =
    connectionsUi.padNames.isNotEmpty() ||
        connectionsUi.satelliteRows.isNotEmpty() ||
        connectionsUi.moonlightRows.isNotEmpty() ||
        connectionsUi.bluetoothSummaries.isNotEmpty()

internal fun deepLinkNeedsHydration(link: DishDeepLink): Boolean =
    when (link) {
        is DishDeepLink.BindingDetail,
        is DishDeepLink.ControllerDetail,
        is DishDeepLink.PcDetail,
        is DishDeepLink.PlayGamepad,
        is DishDeepLink.PlayTouchpad,
        is DishDeepLink.PlayMouse,
        -> true
        else -> false
    }

internal fun isDeepLinkStateHydrated(
    link: DishDeepLink,
    mainUi: MainUiState,
    connectionsUi: ConnectionsUiState,
): Boolean =
    when (link) {
        is DishDeepLink.BindingDetail,
        is DishDeepLink.ControllerDetail,
        is DishDeepLink.PlayGamepad,
        -> isMainUiHydrated(mainUi)
        is DishDeepLink.PlayTouchpad -> mainUi.pointerBySlot.isNotEmpty()
        is DishDeepLink.PcDetail,
        is DishDeepLink.PlayMouse,
        -> isConnectionsUiHydrated(connectionsUi)
        else -> true
    }

internal suspend fun awaitAndReplayPendingDeepLink(
    pending: PendingDeepLink,
    mainUiFlow: StateFlow<MainUiState>,
    connectionsUiFlow: StateFlow<ConnectionsUiState>,
    controller: MainShellController,
    timeoutMs: Long = DEEP_LINK_HYDRATION_TIMEOUT_MS,
) {
    val link = pending.link
    val hydrated =
        if (!deepLinkNeedsHydration(link)) {
            mainUiFlow.value to connectionsUiFlow.value
        } else {
            withTimeoutOrNull(timeoutMs) {
                combine(mainUiFlow, connectionsUiFlow, ::Pair)
                    .first { pair -> isDeepLinkStateHydrated(link, pair.first, pair.second) }
            } ?: (mainUiFlow.value to connectionsUiFlow.value)
        }
    controller.replayPendingDeepLink(
        pending = pending,
        mainUi = hydrated.first,
        connectionsUi = hydrated.second,
    )
}

/** Whether a `dish://` deep link opens a place or surface that exists on a TV (D-92). */
internal fun isDeepLinkAllowedOnTv(deepLink: DishDeepLink): Boolean =
    when (deepLink) {
        DishDeepLink.Home,
        DishDeepLink.Connections,
        is DishDeepLink.PcDetail,
        DishDeepLink.Settings,
        DishDeepLink.Diagnostics,
        DishDeepLink.Scan,
        is DishDeepLink.CustomConnection,
        -> true
        DishDeepLink.Controllers,
        is DishDeepLink.ControllerDetail,
        is DishDeepLink.BindingDetail,
        DishDeepLink.Setup,
        is DishDeepLink.PlayGamepad,
        is DishDeepLink.PlayTouchpad,
        is DishDeepLink.PlayMouse,
        DishDeepLink.Dim,
        -> false
    }

internal fun MainShellController.dispatchDeepLink(
    deepLink: DishDeepLink,
    mainUi: MainUiState,
    connectionsUi: ConnectionsUiState,
    skipDirtyGuard: Boolean = false,
) {
    if (deps.isTelevision && !isDeepLinkAllowedOnTv(deepLink)) return
    if (!skipDirtyGuard && isEditBindingDirty()) {
        navViewModel.update { it.copy(pendingNavigation = ShellIntent.OpenDeepLink(deepLink)) }
        return
    }
    when (deepLink) {
        DishDeepLink.Home -> navigatePlaceFromDeepLink(DishPlace.HOME)
        is DishDeepLink.BindingDetail ->
            openSlotFromDeepLink(
                slotId = deepLink.slotId,
                mainUi = mainUi,
                onFound = ::openEditBindingImmediate,
                fallbackPlace = DishPlace.HOME,
                missingNoticeRes = R.string.deep_link_binding_missing,
            )
        DishDeepLink.Controllers -> navigatePlaceFromDeepLink(DishPlace.CONTROLLERS)
        is DishDeepLink.ControllerDetail ->
            openSlotFromDeepLink(
                slotId = deepLink.slotId,
                mainUi = mainUi,
                onFound = ::selectControllerImmediate,
                fallbackPlace = DishPlace.CONTROLLERS,
                missingNoticeRes = R.string.deep_link_controller_missing,
            )
        DishDeepLink.Connections -> navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
        is DishDeepLink.PcDetail -> openPcFromDeepLink(deepLink.connectionId, connectionsUi)
        DishDeepLink.Settings -> navigatePlaceFromDeepLink(DishPlace.SETTINGS)
        DishDeepLink.Diagnostics -> openDiagnosticsFromDeepLink()
        DishDeepLink.Setup -> handle(ShellIntent.AddController)
        DishDeepLink.Scan -> {
            navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
            if (!deps.localNetworkNeedsPermission.value) {
                handle(ShellIntent.ScanConnections)
            }
        }
        is DishDeepLink.CustomConnection -> openAddAddressPrefilled(deepLink)
        is DishDeepLink.PlayGamepad -> openGamepadFromDeepLink(deepLink.connectionId, mainUi)
        is DishDeepLink.PlayTouchpad -> openTouchpadFromDeepLink(deepLink.slotId, mainUi)
        is DishDeepLink.PlayMouse -> openMouseFromDeepLink(deepLink.connectionId, connectionsUi)
        DishDeepLink.Dim -> handle(ShellIntent.DimNow)
    }
}

private fun MainShellController.openSlotFromDeepLink(
    slotId: String,
    mainUi: MainUiState,
    onFound: (String) -> Unit,
    fallbackPlace: DishPlace,
    missingNoticeRes: Int,
) {
    if (mainUi.slots.any { it.id == slotId }) {
        onFound(slotId)
    } else {
        navigatePlaceFromDeepLink(fallbackPlace)
        hooks.performSessionAction(ShellSessionAction.ShowNotice(missingNoticeRes))
    }
}

private fun MainShellController.openPcFromDeepLink(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    if (hasConnectionId(connectionId, connectionsUi)) {
        if (!deps.isTelevision) {
            reportPcShortcutUsed(deps.context, connectionId)
        }
        handle(ShellIntent.SelectConnection(connectionId))
    } else {
        navigatePlaceFromDeepLink(DishPlace.CONNECTIONS)
        hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.deep_link_pc_missing))
    }
}

internal fun findGamepadSlotForDeepLink(
    connectionId: String?,
    mainUi: MainUiState,
): String? =
    if (connectionId != null) {
        mainUi.slots.firstOrNull { it.boundConnectionId == connectionId }?.id
    } else {
        mainUi.slots.firstOrNull { it.boundConnectionId != null }?.id
    }

internal fun findTouchpadSlotForDeepLink(
    slotId: String?,
    mainUi: MainUiState,
): String? =
    if (slotId != null) {
        slotId.takeIf { mainUi.pointerBySlot[it]?.touchpadOpenable == true }
    } else {
        mainUi.pointerBySlot.entries
            .firstOrNull { it.value.touchpadOpenable }
            ?.key
    }

private const val DEEP_LINK_HYDRATION_TIMEOUT_MS = 500L
