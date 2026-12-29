// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.resolveCurrentSlotId

@Composable
internal fun EditBindingPlaceHost(
    sources: MainShellComposeSources,
    navState: ShellNavigationState,
    onIntent: (ShellIntent) -> Unit,
) {
    val vms = sources.viewModels
    val mainUi by vms.main.structuralUiState.collectAsStateWithLifecycle()
    val devices by vms.detail.devices.collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val rowsById = remember(rows) { rows.associateBy { it.slot.id } }
    val slotIds = remember(rows) { rows.mapTo(hashSetOf()) { it.slot.id } }
    val effectiveSlotId =
        remember(navState.editingBindingSlotId, navState.editingBindingIdentity, devices, slotIds) {
            navState.editingBindingSlotId?.let { id ->
                navState.editingBindingIdentity?.let { resolveCurrentSlotId(it, devices, slotIds) } ?: id
            }
        }
    LaunchedEffect(effectiveSlotId, navState.editingBindingSlotId) {
        syncEditBindingTwinSlot(
            effectiveSlotId = effectiveSlotId,
            navEditingSlotId = navState.editingBindingSlotId,
            dispatcher = sources.dispatcher,
            bindingViewModel = vms.binding,
        )
    }
    val detailRow = remember(rowsById, effectiveSlotId) { effectiveSlotId?.let(rowsById::get) }
    if (navState.showingControllerSettingsFromBinding && effectiveSlotId != null) {
        StackedBindingControllerSettingsHost(
            sources = sources,
            effectiveSlotId = effectiveSlotId,
            detailRow = detailRow,
            showingRemapForSlotId = navState.showingRemapForSlotId,
            onIntent = onIntent,
        )
    } else {
        EditBindingContentHost(sources = sources, detailRow = detailRow, onIntent = onIntent)
    }
}

@Composable
private fun EditBindingContentHost(
    sources: MainShellComposeSources,
    detailRow: ControllerRow?,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val connUi by vms.connections.ui.collectAsStateWithLifecycle()
    val configState by vms.binding.ui.collectAsStateWithLifecycle()
    val applyState by vms.binding.applyState.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    val rowFeatures = detailRow?.slot?.boundConnectionId?.let { hostFeatures[it] }
    val editUi =
        remember(context, detailRow, vms.binding, configState, applyState, hostMeta, rowFeatures) {
            buildEditBindingUi(
                context = context,
                row = detailRow,
                bindingViewModel = vms.binding,
                configState = configState,
                applyState = applyState,
                hostMetaById = hostMeta,
                hostFeatures = rowFeatures,
            )
        }
    if (editUi == null) {
        EmptyDetailPane(backEnabled = true, onBack = { onIntent(ShellIntent.CloseEditBinding) })
        return
    }
    EditBindingScreen(
        ui = editUi,
        showBackButton = true,
        onBack = { onIntent(ShellIntent.CloseEditBinding) },
        onIntent = { onIntent(ShellIntent.EditBinding(editUi.slotId, it)) },
        batteryBadge = { ControllerBatteryLeaf(slotId = editUi.slotId, row = detailRow, main = vms.main) },
        telemetryFooter = { BindingRateLeaf(slotId = editUi.slotId, row = detailRow, main = vms.main) },
    )
}

@Composable
private fun StackedBindingControllerSettingsHost(
    sources: MainShellComposeSources,
    effectiveSlotId: String,
    detailRow: ControllerRow?,
    showingRemapForSlotId: String?,
    onIntent: (ShellIntent) -> Unit,
) {
    val vms = sources.viewModels
    val detailStores = collectSlotDetailStoreSnapshot(effectiveSlotId, vms.detail)
    val detailUi = remember(detailRow, detailStores, vms.detail) { detailRow?.let(vms.detail::detailFor) }
    when {
        showingRemapForSlotId != null && detailUi != null ->
            ButtonRemapScreen(
                controllerName = detailUi.name,
                overrides = detailStores.remaps,
                onSetMapping = { src, dst -> onIntent(ShellIntent.SetRemap(showingRemapForSlotId, src, dst)) },
                onResetAll = { onIntent(ShellIntent.ResetRemaps(showingRemapForSlotId)) },
                onBack = { onIntent(ShellIntent.CloseRemap) },
            )
        detailUi != null ->
            ControllerDetailScreen(
                ui = detailUi,
                showBackButton = true,
                onBack = { onIntent(ShellIntent.CloseControllerSettingsFromBinding) },
                onIntent = { onIntent(ShellIntent.Detail(detailUi.slotId, it)) },
                directPollBadge = {
                    DirectPollRateLeaf(
                        slotId = detailUi.slotId,
                        usbDirectEnabled = detailUi.usbDirectEnabled,
                        directVerified = detailUi.directVerified,
                        fallbackPollHz = detailUi.directPollHz,
                        binding = vms.binding,
                    )
                },
                hardwareTelemetry = {
                    ControllerRateLeaf(
                        slotId = detailUi.slotId,
                        row = detailRow,
                        main = vms.main,
                    )
                },
            )
        else -> EmptyDetailPane(backEnabled = true, onBack = { onIntent(ShellIntent.CloseControllerSettingsFromBinding) })
    }
}

private fun syncEditBindingTwinSlot(
    effectiveSlotId: String?,
    navEditingSlotId: String?,
    dispatcher: ShellCommandDispatcher,
    bindingViewModel: ConfigureBindingsViewModel,
) {
    if (effectiveSlotId == null) return
    bindingViewModel.loadOrFollow(effectiveSlotId)
    if (effectiveSlotId != navEditingSlotId || dispatcher.state.value.editingBindingSlotId == effectiveSlotId) {
        dispatcher.reconcileEditBindingTwinSlot(effectiveSlotId)
    }
}
