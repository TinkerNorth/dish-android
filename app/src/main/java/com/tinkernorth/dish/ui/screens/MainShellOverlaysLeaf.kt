// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.system.resolveHandheldMode
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.toDishList

@Composable
internal fun ShellOverlaysLeaf(sources: MainShellComposeSources) {
    val controller = sources.controller
    val isKnownHandheld = LocalIsHandheld.current
    val initialOverlay = remember(controller) { overlayStateOf(controller.state.value) }
    val overlay by remember(controller) { controller.overlayState }
        .collectAsStateWithLifecycle(initialValue = initialOverlay)
    val layoutMode by sources.viewModels.settings.layoutMode
        .collectAsStateWithLifecycle()
    val structuralMain by sources.viewModels.main.structuralUiState
        .collectAsStateWithLifecycle()
    val hasPhysicalPad = structuralMain.physicalSlots.isNotEmpty()
    val isHandheldActive =
        resolveHandheldMode(
            preference = layoutMode,
            isTelevision = controller.deps.isTelevision,
            isKnownHandheld = isKnownHandheld,
            isLandscapePhoneWithController = isLandscapePhoneWithPad(LocalConfiguration.current, hasPhysicalPad),
        )
    val onIntent = controller::handle

    CompositionLocalProvider(LocalIsHandheld provides isHandheldActive) {
        ShellAddAddressSheetLeaf(overlay = overlay, controller = controller, onIntent = onIntent)
        ShellConfirmDialogsLeaf(overlay = overlay, onIntent = onIntent)
        ShellSecondaryOverlaysLeaf(
            overlay = overlay,
            connectedUsbCount = structuralMain.physicalSlots.size,
            sources = sources,
            onIntent = onIntent,
        )
        ShellPlayOverlaysLeaf(sources = sources)
    }
}

@Composable
private fun ShellAddAddressSheetLeaf(
    overlay: ShellOverlayState,
    controller: MainShellController,
    onIntent: (ShellIntent) -> Unit,
) {
    if (!overlay.showAddAddressSheet) return
    val onSubmitSatellite = remember(controller) { DishSuspendCallback(controller::submitManualSatellite) }
    val onSubmitMoonlight = remember(controller) { DishSuspendCallback(controller::submitManualMoonlight) }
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

@Composable
private fun ShellSecondaryOverlaysLeaf(
    overlay: ShellOverlayState,
    connectedUsbCount: Int,
    sources: MainShellComposeSources,
    onIntent: (ShellIntent) -> Unit,
) {
    val streamQualityConnectionId = overlay.streamQualityConnectionId
    if (streamQualityConnectionId != null) {
        PcStreamQualityOverlayLeaf(
            connectionId = streamQualityConnectionId,
            sources = sources,
            onDismiss = { onIntent(ShellIntent.DismissPcStreamQuality) },
        )
    }
    if (overlay.showTvAddControllerDialog) {
        TvAddControllerDialog(
            connectedUsbCount = connectedUsbCount,
            onOpenBluetoothAccessoryPairing = { onIntent(ShellIntent.OpenTvBluetoothAccessoryPairing) },
            onDismiss = { onIntent(ShellIntent.DismissTvAddControllerDialog) },
        )
    }
    val pairRelay = overlay.pendingPairRelay
    if (pairRelay != null) {
        CompanionPairRelaySheet(
            relay = pairRelay,
            onOpenPcPairing = { onIntent(ShellIntent.OpenPcFromPairRelay) },
            onCopyCode = { onIntent(ShellIntent.CopyPairRelayCode) },
            onDismiss = { onIntent(ShellIntent.DismissPairRelay) },
        )
    }
}

@Composable
private fun ShellConfirmDialogsLeaf(
    overlay: ShellOverlayState,
    onIntent: (ShellIntent) -> Unit,
) {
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

internal fun isLandscapePhoneWithPad(
    config: android.content.res.Configuration,
    hasPhysicalPad: Boolean,
): Boolean =
    config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
        config.smallestScreenWidthDp < 600 &&
        hasPhysicalPad
