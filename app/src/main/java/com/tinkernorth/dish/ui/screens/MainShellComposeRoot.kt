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
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.bluetoothHostSheetActions
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay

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
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val settingsUi by vms.settings.ui.collectAsStateWithLifecycle()
    val themeMode = settingsUi.themeMode
    val deviceName = settingsUi.deviceName
    val navState by sources.controller.state.collectAsStateWithLifecycle()
    val btSheetUi by vms.btPairing.ui.collectAsStateWithLifecycle()
    val btSheetActions = remember(vms.btPairing) { bluetoothHostSheetActions(vms.btPairing) }
    val updateStatus by sources.updateNotices.status.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { onFirstStateRendered() }
    if (navState.activePairing != null) {
        ActivePairingWatcher(
            connections = vms.connections,
            awaitingApproval = navState.activePairing?.awaitingApproval == true,
            controller = sources.controller,
        )
    }

    val updateChip =
        remember(context, sources.updateNotices.supported, updateStatus, navState.updateChipDismissed) {
            if (navState.updateChipDismissed) {
                null
            } else {
                mapUpdateChipUi(context, sources.updateNotices.supported, updateStatus)
            }
        }
    val pairingSheet = remember(navState.activePairing, deviceName) { pairingUiFor(navState.activePairing, deviceName) }
    val onIntent = sources.controller::handle

    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            DishMainShell(
                place = navState.place,
                updateChip = updateChip,
                pairingSheet = pairingSheet,
                btSheetUi = btSheetUi,
                btSheetActions = btSheetActions,
                showAddAddressSheet = navState.showAddAddressSheet,
                showDiscardNavDialog = navState.pendingNavigation != null,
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
                    navState = navState,
                    sources = sources,
                    onIntent = onIntent,
                )
            }
        }
    }
}

internal fun isReduceMotionEnabled(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

@Composable
private fun ActivePairingWatcher(
    connections: ConnectionsViewModel,
    awaitingApproval: Boolean,
    controller: MainShellController,
) {
    val connUi by connections.ui.collectAsStateWithLifecycle()
    LaunchedEffect(connUi) { controller.dismissPairingIfConnected(connUi) }
    LaunchedEffect(awaitingApproval) {
        while (awaitingApproval) {
            delay(PAIRING_TICK_MS)
            controller.tickPairingCountdown()
        }
    }
}

@Composable
internal fun resolveDarkTheme(mode: ThemeMode): Boolean =
    when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

private fun pairingUiFor(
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

private const val PAIRING_TICK_MS = 1_000L
