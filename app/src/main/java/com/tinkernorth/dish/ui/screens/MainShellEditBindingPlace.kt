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
import com.tinkernorth.dish.ui.main.resolveCurrentSlotId

@Composable
internal fun EditBindingPlaceHost(
    sources: MainShellComposeSources,
    navState: ShellNavigationState,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val vms = sources.viewModels
    val mainUi by vms.main.structuralUiState.collectAsStateWithLifecycle()
    val connUi by vms.connections.ui.collectAsStateWithLifecycle()
    val configState by vms.binding.ui.collectAsStateWithLifecycle()
    val applyState by vms.binding.applyState.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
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
            preselectedHostId = navState.editingBindingPreselectedHostId,
            controller = sources.controller,
            bindingViewModel = vms.binding,
        )
    }
    val detailRow = remember(rowsById, effectiveSlotId) { effectiveSlotId?.let(rowsById::get) }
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
        EmptyDetailPane()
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

private fun syncEditBindingTwinSlot(
    effectiveSlotId: String?,
    navEditingSlotId: String?,
    preselectedHostId: String?,
    controller: MainShellController,
    bindingViewModel: ConfigureBindingsViewModel,
) {
    if (effectiveSlotId == null) return
    if (preselectedHostId != null &&
        bindingViewModel.ui.value.snapshot
            ?.slotId != effectiveSlotId
    ) {
        bindingViewModel.load(effectiveSlotId, preselectedHostId = preselectedHostId)
    } else {
        bindingViewModel.loadOrFollow(effectiveSlotId)
    }
    if (effectiveSlotId != navEditingSlotId || controller.state.value.editingBindingSlotId == effectiveSlotId) {
        controller.reconcileEditBindingTwinSlot(effectiveSlotId)
    }
}
