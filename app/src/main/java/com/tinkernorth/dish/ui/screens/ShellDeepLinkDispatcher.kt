// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MainUiState
import com.tinkernorth.dish.ui.main.SlotInputType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Stable
internal class ShellDeepLinkDispatcher(
    private val viewModels: MainShellViewModels,
    private val nav: MainShellNavigationViewModel,
    private val hostServices: ShellHostServices,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
    private val router: ShellNavBridge,
    private val controllerHandler: ShellControllerCommandHandler,
    private val connectionHandler: ShellConnectionCommandHandler,
) {
    fun dispatch(
        deepLink: DishDeepLink,
        mainUi: MainUiState,
        connectionsUi: ConnectionsUiState,
        skipDirtyGuard: Boolean = false,
    ) {
        if (hostServices.isTelevision && !isDeepLinkAllowedOnTv(deepLink)) return
        if (!skipDirtyGuard && router.isEditBindingDirty()) {
            nav.update { it.copy(pendingNavigation = ShellIntent.OpenDeepLink(deepLink)) }
            return
        }
        when (deepLink) {
            DishDeepLink.Home -> router.navigatePlace(DishPlace.HOME)
            is DishDeepLink.BindingDetail ->
                openSlotFromDeepLink(
                    slotId = deepLink.slotId,
                    mainUi = mainUi,
                    onFound = controllerHandler::openEditBindingImmediate,
                    fallbackPlace = DishPlace.HOME,
                    missingNoticeRes = R.string.deep_link_binding_missing,
                )
            DishDeepLink.Controllers -> router.navigatePlace(DishPlace.CONTROLLERS)
            is DishDeepLink.ControllerDetail ->
                openSlotFromDeepLink(
                    slotId = deepLink.slotId,
                    mainUi = mainUi,
                    onFound = controllerHandler::selectControllerImmediate,
                    fallbackPlace = DishPlace.CONTROLLERS,
                    missingNoticeRes = R.string.deep_link_controller_missing,
                )
            DishDeepLink.Connections -> router.navigatePlace(DishPlace.CONNECTIONS)
            is DishDeepLink.PcDetail -> openPcFromDeepLink(deepLink.connectionId, connectionsUi)
            DishDeepLink.Settings -> router.navigatePlace(DishPlace.SETTINGS)
            DishDeepLink.Diagnostics -> hostServices.nav.toDiagnostics()
            DishDeepLink.Setup -> router.dispatch(ShellIntent.AddController)
            DishDeepLink.Scan -> {
                router.navigatePlace(DishPlace.CONNECTIONS)
                if (!hostServices.localNetworkNeedsPermission.value) {
                    router.dispatch(ShellIntent.ScanConnections)
                }
            }
            is DishDeepLink.CustomConnection -> {
                viewModels.binding.clear()
                nav.openAddAddressPrefilled(deepLink)
                router.notifyPlayNavigationChanged()
            }
            is DishDeepLink.PairRelay -> nav.update { it.copy(pendingPairRelay = deepLink) }
            is DishDeepLink.PlayGamepad ->
                findGamepadSlotForDeepLink(deepLink.connectionId, mainUi)?.let { controllerHandler.openGamepadFor(it, mainUi) }
            is DishDeepLink.PlayTouchpad ->
                findTouchpadSlotForDeepLink(deepLink.slotId, mainUi)?.let { controllerHandler.openTouchpadFor(it, mainUi) }
            is DishDeepLink.PlayMouse -> connectionHandler.openMouseForConnection(deepLink.connectionId, connectionsUi)
            DishDeepLink.Dim -> router.dispatch(ShellIntent.DimNow)
        }
    }

    private fun openSlotFromDeepLink(
        slotId: String,
        mainUi: MainUiState,
        onFound: (String) -> Unit,
        fallbackPlace: DishPlace,
        missingNoticeRes: Int,
    ) {
        if (mainUi.slots.any { it.id == slotId }) {
            onFound(slotId)
        } else {
            router.navigatePlace(fallbackPlace)
            hooks.performSessionAction(ShellSessionAction.ShowNotice(missingNoticeRes))
        }
    }

    private fun openPcFromDeepLink(
        connectionId: String,
        connectionsUi: ConnectionsUiState,
    ) {
        if (hasConnectionId(connectionId, connectionsUi)) {
            if (!hostServices.isTelevision) {
                platform.reportShortcutUsed(connectionId)
            }
            router.dispatch(ShellIntent.SelectConnection(connectionId))
        } else {
            router.navigatePlace(DishPlace.CONNECTIONS)
            hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.deep_link_pc_missing))
        }
    }
}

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
    dispatcher: ShellCommandDispatcher,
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
    dispatcher.replayPendingDeepLink(
        pending = pending,
        mainUi = hydrated.first,
        connectionsUi = hydrated.second,
    )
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
