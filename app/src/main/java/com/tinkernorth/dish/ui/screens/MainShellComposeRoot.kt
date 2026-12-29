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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.core.model.inputOwnershipPolicyFor
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.common.DishModalGamepadGuardEffect
import com.tinkernorth.dish.ui.common.LocalAppArtLoader
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.bluetoothHostSheetActions
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.LocalDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishTileArtProvider
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.LocalShellModalRegistry
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

@Stable
internal class MainShellViewModels(
    val main: MainViewModel,
    val connections: ConnectionsViewModel,
    val detail: ControllerDetailViewModel,
    val settings: DishSettingsViewModel,
    val binding: ConfigureBindingsViewModel,
    val btPairing: BluetoothHostPairingViewModel,
)

@Stable
internal class MainShellChromeDeps(
    val snackbarHostState: SnackbarHostState,
    val gamepadHost: GamepadActivityHost? = null,
    val modalRegistry: ShellModalRegistry = ShellModalRegistry(),
)

@Stable
internal class MainShellFeedDeps(
    val play: PlayComposer,
    val micIndicator: MicIndicatorCoordinator,
    val foregroundDiscovery: ForegroundDiscoveryCoordinator,
    val blockerFeed: ConnectionsBlockerFeed,
    val hostFeatures: SatelliteHostFeaturesStore,
    val updateNotices: UpdateNotices,
)

@Stable
internal class MainShellComposeSources(
    val viewModels: MainShellViewModels,
    val sessionVms: MainShellSessionViewModels,
    val dispatcher: ShellCommandDispatcher,
    val hostServices: ShellHostServices,
    val screenServices: ShellScreenServices? = null,
    val feeds: MainShellFeedDeps,
    val chrome: MainShellChromeDeps,
) {
    val snackbarHostState: SnackbarHostState get() = chrome.snackbarHostState
    val gamepadHost: GamepadActivityHost? get() = chrome.gamepadHost
    val modalRegistry: ShellModalRegistry get() = chrome.modalRegistry
    val play: PlayComposer get() = feeds.play
    val micIndicator: MicIndicatorCoordinator get() = feeds.micIndicator
    val foregroundDiscovery: ForegroundDiscoveryCoordinator get() = feeds.foregroundDiscovery
    val blockerFeed: ConnectionsBlockerFeed get() = feeds.blockerFeed
    val hostFeatures: SatelliteHostFeaturesStore get() = feeds.hostFeatures
    val updateNotices: UpdateNotices get() = feeds.updateNotices
}

@Composable
internal fun MainShellComposeRoot(
    sources: MainShellComposeSources,
    onFirstStateRendered: () -> Unit,
    posture: StateFlow<Posture> = remember { MutableStateFlow(Posture.Flat) },
    streamDeps: MainShellStreamDeps? = null,
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val themeMode by vms.settings.themeMode.collectAsStateWithLifecycle()
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }
    val isTelevision = sources.hostServices.isTelevision
    val guardGamepad = remember(isTelevision) { inputOwnershipPolicyFor(isTelevision).guardModalWindowsFromGamepad }
    val gamepadHost = sources.gamepadHost
    val modalRegistry = sources.modalRegistry
    val modalGuard: @Composable () -> Unit =
        remember(gamepadHost, modalRegistry, guardGamepad) {
            {
                DishModalGamepadGuardEffect(
                    gamepadHost = gamepadHost,
                    modalRegistry = modalRegistry,
                    guardGamepad = guardGamepad,
                )
            }
        }

    LaunchedEffect(Unit) { onFirstStateRendered() }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(
            LocalDishReduceMotion provides reduceMotion,
            LocalIsTelevision provides isTelevision,
            LocalShellModalRegistry provides modalRegistry,
            LocalDishModalGuard provides modalGuard,
            LocalMainShellStreamDeps provides streamDeps,
            LocalAppArtLoader provides streamDeps?.appArtLoader,
            LocalDishTileArtProvider provides if (streamDeps != null) ::rememberHomeTileArtBitmap else null,
        ) {
            ShellChromeAndContentLeaf(sources = sources, postureFlow = posture, modalRegistry = modalRegistry)
            ShellOverlaysLeaf(sources = sources)
            DeepLinkHydrationLeaf(sources = sources)
            ShellEntityPrunerLeaf(sources = sources)
            PlayPendingReconcilerLeaf(sources = sources)
            if (streamDeps != null) {
                ArtReadinessWatcherLeaf(sources = sources, streamDeps = streamDeps)
            }
            PairingSheetLeaf(
                pairing = sources.sessionVms.pairing,
                connections = vms.connections,
                deviceNameFlow = vms.settings.deviceName,
                onIntent = sources.dispatcher::handle,
            )
            MoonlightPairingOverlayLeaf(connections = vms.connections)
            BluetoothSheetLeaf(btPairing = vms.btPairing)
        }
    }
}

@Composable
private fun ShellEntityPrunerLeaf(sources: MainShellComposeSources) {
    val dispatcher = sources.dispatcher
    val slotIds by remember(sources) {
        sources.viewModels.main.structuralUiState
            .map { ui -> ui.slots.mapTo(hashSetOf()) { it.id } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = emptySet())
    val connIds by remember(sources) {
        sources.viewModels.connections.ui
            .map { ui ->
                buildSet {
                    ui.satelliteRows.filterIsInstance<com.tinkernorth.dish.ui.connections.SatelliteRow.Known>().forEach {
                        add(it.summary.id)
                    }
                    ui.moonlightRows.filterIsInstance<com.tinkernorth.dish.ui.connections.MoonlightRow.Known>().forEach {
                        add(it.summary.id)
                    }
                    ui.bluetoothSummaries.forEach { add(it.id) }
                }
            }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = emptySet())
    LaunchedEffect(slotIds, connIds, dispatcher) {
        if (slotIds.isNotEmpty() || connIds.isNotEmpty()) {
            dispatcher.pruneStaleNavigationEntities(knownSlotIds = slotIds, knownConnectionIds = connIds)
        }
    }
}

@Composable
private fun DeepLinkHydrationLeaf(sources: MainShellComposeSources) {
    val navVm = sources.sessionVms.nav
    val dispatcher = sources.dispatcher
    val initialPending = remember(navVm) { navVm.state.value.pendingDeepLink }
    val pending by remember(navVm) { navVm.pendingDeepLink }
        .collectAsStateWithLifecycle(initialValue = initialPending)
    LaunchedEffect(pending, dispatcher) {
        val next = pending ?: return@LaunchedEffect
        awaitAndReplayPendingDeepLink(
            pending = next,
            mainUiFlow = sources.viewModels.main.uiState,
            connectionsUiFlow = sources.viewModels.connections.ui,
            dispatcher = dispatcher,
        )
    }
}

@Composable
private fun ShellChromeAndContentLeaf(
    sources: MainShellComposeSources,
    postureFlow: StateFlow<Posture>,
    modalRegistry: ShellModalRegistry,
) {
    val navVm = sources.sessionVms.nav
    val pairingVm = sources.sessionVms.pairing
    val initialChrome = remember(navVm) { stripOverlaysForChrome(navVm.state.value) }
    val chromeState by remember(navVm) { navVm.chromeState }.collectAsStateWithLifecycle(initialValue = initialChrome)
    val posture by postureFlow.collectAsStateWithLifecycle()
    val bookHingeBounds = remember(posture) { bookHingeBoundsFor(posture) }
    val updateChip = rememberUpdateChipUi(sources = sources, dismissed = chromeState.updateChipDismissed)
    val onIntent = sources.dispatcher::handle
    val btUi = sources.viewModels.btPairing.ui
    val moonlightPin = sources.viewModels.connections.moonlightPin
    val hasOpenModal =
        remember(navVm, pairingVm, btUi, moonlightPin, modalRegistry) {
            {
                navVm.state.value.hasOpenModal ||
                    pairingVm.activePairing.value != null ||
                    btUi.value.open ||
                    moonlightPin.value != null ||
                    modalRegistry.hasActiveModal()
            }
        }
    val modalOpenFlow =
        remember(navVm, pairingVm, btUi, moonlightPin, modalRegistry) {
            combine(
                navVm.state,
                pairingVm.activePairing,
                btUi,
                moonlightPin,
                modalRegistry.activeCount,
            ) { nav, pairing, bt, pin, count ->
                nav.hasOpenModal || pairing != null || bt.open || pin != null || count > 0
            }.distinctUntilChanged()
        }
    val tvDetailOpen = isTvShellDetailOpen(chromeState)

    CompositionLocalProvider(
        LocalDishHingeBounds provides bookHingeBounds,
        LocalTvShellDetailOpen provides tvDetailOpen,
        LocalTvShellModalOpenFlow provides modalOpenFlow,
    ) {
        DishMainShell(
            place = chromeState.place,
            updateChip = updateChip,
            hasOpenModal = hasOpenModal,
            scrollToTopEvents = navVm.scrollToTopEvents,
            snackbarHostState = sources.snackbarHostState,
            onIntent = onIntent,
            sessionBarContent = { compact -> SessionBarLeaf(sources = sources, compact = compact, onIntent = onIntent) },
        ) { place, listStateFor, compactUpdateSlot ->
            ShellPlaceRouter(place, listStateFor, compactUpdateSlot, chromeState, sources, onIntent)
        }
    }
}

@Composable
private fun rememberUpdateChipUi(
    sources: MainShellComposeSources,
    dismissed: Boolean,
): DishUpdateChipUi? {
    if (dismissed || !sources.updateNotices.supported) return null
    val context = LocalContext.current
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
    pairing: SatellitePairingViewModel,
    connections: ConnectionsViewModel,
    deviceNameFlow: StateFlow<String>,
    onIntent: (ShellIntent) -> Unit,
) {
    val activePairing by pairing.activePairing.collectAsStateWithLifecycle()
    val activeServerId = activePairing?.server?.let(::satelliteConnectionIdFor)
    LaunchedEffect(activeServerId, connections, pairing) {
        val targetId = activeServerId ?: return@LaunchedEffect
        connections.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { pairing.dismissOnConnect() }
    }
    if (activePairing == null) return
    val deviceName by deviceNameFlow.collectAsStateWithLifecycle()
    val pairingSheet = remember(activePairing, deviceName) { pairingUiFor(activePairing, deviceName) }
    if (pairingSheet != null) {
        PairingModalSheet(
            ui = pairingSheet,
            onSubmitPin = { onIntent(ShellIntent.SubmitPairingPin(it)) },
            onRetryApproval = { onIntent(ShellIntent.RetryPairingApproval) },
            onSaveDeviceName = { onIntent(ShellIntent.SaveDeviceName(it)) },
            onDismiss = { onIntent(ShellIntent.DismissPairingSheet) },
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
            pathBExpiresAtElapsedMs = it.expiresAtElapsedMs,
            awaitingApproval = it.awaitingApproval,
            submittingPin = it.submittingPin,
            wrongPinCount = it.wrongPinCount,
            errorMessage = it.errorMessage,
            hostAddress = "${it.server.ip}:${it.server.httpPort}",
        )
    }
