// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.os.Build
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
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.system.GamepadGlyphBrand
import com.tinkernorth.dish.source.system.isKnownAndroidHandheldHardware
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.bluetoothHostSheetActions
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.LocalDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.toDishList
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
    val isKnownHandheld =
        remember {
            !sources.controller.deps.isTelevision &&
                isKnownAndroidHandheldHardware(Build.MANUFACTURER, Build.MODEL, Build.DEVICE)
        }

    LaunchedEffect(Unit) { onFirstStateRendered() }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(
            LocalDishReduceMotion provides reduceMotion,
            LocalIsTelevision provides sources.controller.deps.isTelevision,
            LocalIsHandheld provides isKnownHandheld,
            LocalHandheldGlyphBrand provides GamepadGlyphBrand.XBOX,
        ) {
            ShellChromeAndContentLeaf(sources = sources, postureFlow = posture)
            ShellOverlaysLeaf(sources = sources)
            DeepLinkHydrationLeaf(sources = sources)
            PlayPendingReconcilerLeaf(sources = sources)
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
    val controller = sources.controller
    val initialChrome = remember(controller) { stripPairingForChrome(controller.state.value) }
    val chromeState by remember(controller) { controller.chromeState }
        .collectAsStateWithLifecycle(initialValue = initialChrome)
    val posture by postureFlow.collectAsStateWithLifecycle()
    val bookHingeBounds = remember(posture) { bookHingeBoundsFor(posture) }
    val updateChip = rememberUpdateChipUi(sources = sources, dismissed = chromeState.updateChipDismissed)
    val onIntent = sources.controller::handle
    val hasOpenModal =
        remember(controller, sources.viewModels.btPairing) {
            {
                controller.state.value.hasOpenModal || sources.viewModels.btPairing.ui.value.open
            }
        }
    val modalOpenFlow =
        remember(controller, sources.viewModels.btPairing) {
            combine(controller.state, sources.viewModels.btPairing.ui) { nav, bt ->
                nav.hasOpenModal || bt.open
            }.distinctUntilChanged()
        }

    CompositionLocalProvider(
        LocalDishHingeBounds provides bookHingeBounds,
        LocalTvShellDetailOpen provides isTvShellDetailOpen(chromeState.place, chromeState.selectedConnectionId),
        LocalTvShellModalOpenFlow provides modalOpenFlow,
    ) {
        DishMainShell(
            place = chromeState.place,
            updateChip = updateChip,
            hasOpenModal = hasOpenModal,
            scrollToTopEvents = controller.scrollToTopEvents,
            snackbarHostState = sources.snackbarHostState,
            onIntent = onIntent,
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
private fun ShellOverlaysLeaf(sources: MainShellComposeSources) {
    val controller = sources.controller
    val initialOverlay = remember(controller) { overlayStateOf(controller.state.value) }
    val overlay by remember(controller) { controller.overlayState }
        .collectAsStateWithLifecycle(initialValue = initialOverlay)
    val onIntent = controller::handle
    val onSubmitSatellite = remember(controller) { DishSuspendCallback(controller::submitManualSatellite) }
    val onSubmitMoonlight = remember(controller) { DishSuspendCallback(controller::submitManualMoonlight) }

    if (overlay.showAddAddressSheet) {
        val prefill = overlay.addAddressPrefill
        val editing = prefill?.editingConnectionId != null
        AddByAddressModalSheet(
            initialKind = prefill?.kind ?: AddHostTargetKind.SATELLITE,
            initialHostPort = prefill?.host.orEmpty(),
            initialUdpPort = prefill?.udpPort.orEmpty(),
            titleRes = if (editing) R.string.edit_address_title else R.string.dish_custom_connection,
            submitLabelRes = if (editing) R.string.edit_address_save else R.string.dish_connect,
            lockKind = editing,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = { onIntent(ShellIntent.DismissAddAddressSheet) },
        )
    }
    val bindPicker = overlay.pendingBindControllerPicker
    if (bindPicker != null) {
        BindControllerPickerDialog(
            prompt = bindPicker,
            onSelect = { slotId -> onIntent(ShellIntent.SelectBindControllerFromPicker(slotId, bindPicker.connectionId)) },
            onDismiss = { onIntent(ShellIntent.DismissBindControllerPicker) },
        )
    }
    if (overlay.showDiscardNavDialog) {
        UnifiedDiscardDraftDialog(
            onStay = { onIntent(ShellIntent.DismissDiscardNavigation) },
            onDiscard = { onIntent(ShellIntent.ConfirmDiscardNavigation) },
        )
    }
    val unbindPrompt = overlay.pendingContextUnbind
    if (unbindPrompt != null) {
        ConfirmStreamingUnbindDialog(
            controllerName = unbindPrompt.controllerName,
            hostName = unbindPrompt.hostName,
            onDismiss = { onIntent(ShellIntent.DismissContextUnbind) },
            onConfirm = { onIntent(ShellIntent.ConfirmContextUnbind(unbindPrompt.slotId)) },
        )
    }
    val forgetPrompt = overlay.pendingContextForget
    if (forgetPrompt != null) {
        val boundNames = remember(forgetPrompt.boundControllerNames) { forgetPrompt.boundControllerNames.toDishList() }
        ConfirmForgetPcDialog(
            pcName = forgetPrompt.pcName,
            boundControllerNames = boundNames,
            alsoStopsTvNote = forgetPrompt.alsoStopsTvNote,
            onDismiss = { onIntent(ShellIntent.DismissContextForget) },
            onConfirm = { onIntent(ShellIntent.ConfirmContextForget(forgetPrompt.connectionId)) },
        )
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
    controller: MainShellController,
    connections: ConnectionsViewModel,
    deviceNameFlow: StateFlow<String>,
) {
    val initialPairing = remember(controller) { controller.state.value.activePairing }
    val activePairing by remember(controller) { controller.activePairing }
        .collectAsStateWithLifecycle(initialValue = initialPairing)
    val activeServerId = activePairing?.server?.let(::satelliteConnectionIdFor)
    LaunchedEffect(activeServerId, connections) {
        val targetId = activeServerId ?: return@LaunchedEffect
        connections.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { controller.dismissPairingOnConnect() }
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
            pathBExpiresAtElapsedMs = it.expiresAtElapsedMs,
            awaitingApproval = it.awaitingApproval,
            submittingPin = it.submittingPin,
            wrongPinCount = it.wrongPinCount,
            errorMessage = it.errorMessage,
        )
    }
