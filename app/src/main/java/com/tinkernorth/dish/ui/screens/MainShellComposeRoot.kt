// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.bluetoothHostSheetActions
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.LocalDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.dishBookHingeBounds
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

internal class MainShellViewModels(
    val main: MainViewModel,
    val connections: ConnectionsViewModel,
    val detail: ControllerDetailViewModel,
    val settings: DishSettingsViewModel,
    val binding: ConfigureBindingsViewModel,
    val btPairing: BluetoothHostPairingViewModel,
)

internal class MainShellComposeSources(
    val viewModels: MainShellViewModels,
    val controller: MainShellController,
    val play: PlayComposer,
    val micIndicator: MicIndicatorCoordinator,
    val foregroundDiscovery: ForegroundDiscoveryCoordinator,
    val blockerFeed: ConnectionsBlockerFeed,
    val hostFeatures: SatelliteHostFeaturesStore,
    val updateNotices: UpdateNotices,
    val snackbarHostState: SnackbarHostState,
)

@Composable
internal fun MainShellComposeRoot(
    sources: MainShellComposeSources,
    onFirstStateRendered: () -> Unit,
    posture: StateFlow<Posture> = remember { MutableStateFlow(Posture.Flat) },
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val themeMode by vms.settings.themeMode.collectAsStateWithLifecycle()
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    LaunchedEffect(Unit) { onFirstStateRendered() }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            ShellChromeAndContentLeaf(sources = sources, postureFlow = posture)
            DeepLinkHydrationLeaf(sources = sources)
            PairingSheetLeaf(
                controller = sources.controller,
                connections = vms.connections,
                deviceNameFlow = vms.settings.deviceName,
            )
            BluetoothSheetLeaf(btPairing = vms.btPairing)
        }
    }
}

@Composable
private fun DeepLinkHydrationLeaf(sources: MainShellComposeSources) {
    val controller = sources.controller
    val initialPending = remember(controller) { controller.state.value.pendingDeepLink }
    val pending by remember(controller) { controller.pendingDeepLink }
        .collectAsStateWithLifecycle(initialValue = initialPending)
    LaunchedEffect(pending, controller) {
        val next = pending ?: return@LaunchedEffect
        awaitAndReplayPendingDeepLink(
            pending = next,
            mainUiFlow = sources.viewModels.main.uiState,
            connectionsUiFlow = sources.viewModels.connections.ui,
            controller = controller,
        )
    }
}

@Composable
private fun ShellChromeAndContentLeaf(
    sources: MainShellComposeSources,
    postureFlow: StateFlow<Posture>,
) {
    val context = LocalContext.current
    val controller = sources.controller
    val initialChrome = remember(controller) { controller.state.value.copy(activePairing = null, pendingDeepLink = null) }
    val chromeState by remember(controller) { controller.chromeState }
        .collectAsStateWithLifecycle(initialValue = initialChrome)
    val pairingOpen by remember(controller) {
        controller.activePairing.map { it != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val btSheetOpen by remember(sources.viewModels.btPairing) {
        sources.viewModels.btPairing.ui
            .map { it.open }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val posture by postureFlow.collectAsStateWithLifecycle()
    val bookHingeBounds = remember(posture) { bookHingeBoundsFor(posture) }
    val updateChip = rememberUpdateChipUi(context = context, sources = sources, dismissed = chromeState.updateChipDismissed)
    val onIntent = sources.controller::handle

    CompositionLocalProvider(LocalDishHingeBounds provides bookHingeBounds) {
        DishMainShell(
            place = chromeState.place,
            updateChip = updateChip,
            showAddAddressSheet = chromeState.showAddAddressSheet,
            addAddressPrefill = chromeState.addAddressPrefill,
            showDiscardNavDialog = chromeState.pendingNavigation != null,
            pendingContextUnbind = chromeState.pendingContextUnbind,
            pendingContextForget = chromeState.pendingContextForget,
            hasExternalModalOpen = pairingOpen || btSheetOpen,
            scrollToTopEvents = controller.scrollToTopEvents,
            snackbarHostState = sources.snackbarHostState,
            onIntent = onIntent,
            onSubmitManualSatellite = sources.controller::submitManualSatellite,
            onSubmitManualMoonlight = sources.controller::submitManualMoonlight,
            sessionBarContent = { compact ->
                SessionBarLeaf(sources = sources, compact = compact, onIntent = onIntent)
            },
        ) { place, listStateFor, compactUpdateSlot ->
            ShellPlaceRouter(
                place = place,
                listStateFor = listStateFor,
                compactUpdateSlot = compactUpdateSlot,
                navState = chromeState,
                sources = sources,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun rememberUpdateChipUi(
    context: Context,
    sources: MainShellComposeSources,
    dismissed: Boolean,
): DishUpdateChipUi? {
    if (dismissed || !sources.updateNotices.supported) return null
    val updateStatus by sources.updateNotices.status.collectAsStateWithLifecycle()
    return remember(context, updateStatus) {
        mapUpdateChipUi(context, supported = true, status = updateStatus)
    }
}

@Composable
internal fun BluetoothSheetLeaf(btPairing: BluetoothHostPairingViewModel) {
    val btSheetUi by btPairing.ui.collectAsStateWithLifecycle()
    val btSheetActions = remember(btPairing) { bluetoothHostSheetActions(btPairing) }
    if (btSheetUi.open) {
        BluetoothHostSheet(
            ui = btSheetUi,
            actions = btSheetActions,
        )
    }
}

@Composable
internal fun PairingSheetLeaf(
    controller: MainShellController,
    connections: ConnectionsViewModel,
    deviceNameFlow: StateFlow<String>,
) {
    val initialPairing = remember(controller) { controller.state.value.activePairing }
    val activePairing by remember(controller) { controller.activePairing }
        .collectAsStateWithLifecycle(initialValue = initialPairing)
    val activeServerId = activePairing?.server?.let(::satelliteConnectionIdFor)
    val awaitingApproval = activePairing?.awaitingApproval == true
    LaunchedEffect(activeServerId, connections) {
        val targetId = activeServerId ?: return@LaunchedEffect
        connections.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { controller.dismissPairingOnConnect() }
    }
    LaunchedEffect(awaitingApproval, controller) {
        while (awaitingApproval) {
            delay(PAIRING_TICK_MS)
            controller.tickPairingCountdown()
        }
    }
    if (activePairing == null) return
    val deviceName by deviceNameFlow.collectAsStateWithLifecycle()
    val pairingSheet = remember(activePairing, deviceName) { pairingUiFor(activePairing, deviceName) }
    if (pairingSheet != null) {
        PairingModalSheet(
            ui = pairingSheet,
            onSubmitPin = { controller.handle(ShellIntent.SubmitPairingPin(it)) },
            onRetryApproval = { controller.handle(ShellIntent.RetryPairingApproval) },
            onSaveDeviceName = { controller.handle(ShellIntent.SaveDeviceName(it)) },
            onDismiss = { controller.handle(ShellIntent.DismissPairingSheet) },
        )
    }
}

internal fun isReduceMotionEnabled(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

@Composable
internal fun resolveDarkTheme(mode: ThemeMode): Boolean =
    when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

internal fun pairingUiFor(
    active: ActivePairingState?,
    deviceName: String,
): PairingSheetUi? =
    active?.let {
        PairingSheetUi(
            pcName = it.server.name,
            clientPin = it.clientPin,
            deviceName = deviceName,
            pathBRemainingSec = it.remainingSec,
            awaitingApproval = it.awaitingApproval,
            submittingPin = it.submittingPin,
            wrongPinCount = it.wrongPinCount,
            errorMessage = it.errorMessage,
        )
    }

internal fun bookHingeBoundsFor(posture: Posture): List<androidx.compose.ui.geometry.Rect> =
    when (posture) {
        is Posture.Book ->
            dishBookHingeBounds(
                isBookPosture = true,
                leftPx = posture.hingeBounds.left.toFloat(),
                topPx = posture.hingeBounds.top.toFloat(),
                rightPx = posture.hingeBounds.right.toFloat(),
                bottomPx = posture.hingeBounds.bottom.toFloat(),
            )
        Posture.Flat, is Posture.Tabletop -> emptyList()
    }

private const val PAIRING_TICK_MS = 1_000L
