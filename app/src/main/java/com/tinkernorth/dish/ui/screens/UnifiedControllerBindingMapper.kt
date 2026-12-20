// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.ApplyState
import com.tinkernorth.dish.ui.main.BindingBlocker
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.HostDestinationMeta

internal fun hostDestinationMetaMap(connUi: ConnectionsUiState): Map<String, HostDestinationMeta> =
    buildMap {
        connUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().forEach { row ->
            put(
                row.summary.id,
                HostDestinationMeta(
                    rttMs = row.rttMs,
                    usedSlots = row.summary.boundSlotIds.size + row.otherSlots,
                    maxSlots = row.maxSlots,
                ),
            )
        }
        connUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().forEach { row ->
            put(
                row.summary.id,
                HostDestinationMeta(
                    rttMs = row.rttMs,
                    usedSlots = maxOf(row.controllerCount, row.summary.boundSlotIds.size),
                    maxSlots = row.maxSlots,
                ),
            )
        }
        connUi.bluetoothSummaries.forEach { summary ->
            put(
                summary.id,
                HostDestinationMeta(
                    rttMs = null,
                    usedSlots = if (summary.boundSlotIds.isNotEmpty()) 1 else 0,
                    maxSlots = 1,
                ),
            )
        }
    }

internal fun buildUnifiedControllerDetailUi(
    context: Context,
    row: ControllerRow?,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    configState: ConfigUiState,
    applyState: ApplyState,
    hostMetaById: Map<String, HostDestinationMeta>,
): ControllerDetailUi? {
    val base = row?.let(detailViewModel::detailFor) ?: goneControllerBaseUi(context, configState, bindingViewModel) ?: return null
    if (!configState.loaded || configState.snapshot?.slotId != base.slotId) {
        return base
    }
    return applyDraftOverlay(
        context = context,
        base = base,
        rowCaps = row?.motionCap,
        bindingViewModel = bindingViewModel,
        configState = configState,
        applyState = applyState,
        hostMetaById = hostMetaById,
    )
}

private fun applyDraftOverlay(
    context: Context,
    base: ControllerDetailUi,
    rowCaps: SlotCapabilities?,
    bindingViewModel: ConfigureBindingsViewModel,
    configState: ConfigUiState,
    applyState: ApplyState,
    hostMetaById: Map<String, HostDestinationMeta>,
): ControllerDetailUi {
    val snap = configState.snapshot ?: return base
    val draft = configState.draft
    val hostId = draft?.hostId
    val selectedHost = configState.selectedHost
    val lastUsed = hostId?.let(bindingViewModel::lastUsedTypeFor)
    val directCapable = base.usbDirectCapable || (snap.link == BindingLink.USB && snap.directCapable)
    val directActive = if (directCapable && draft != null) draft.directOn else base.usbDirectEnabled
    val features = previewFeatureChips(context, configState, rowCaps)
    return base.copy(
        controllerPresent = configState.controllerPresent,
        isBound = snap.bound,
        usbDirectCapable = directCapable,
        usbDirectEnabled = directActive,
        directVerified = snap.directVerified,
        directPollHz = snap.directPollHz,
        directNeedsReplug = snap.directNeedsReplug,
        hosts = mapDestinationHosts(context, configState, hostMetaById),
        selectedHostId = hostId,
        selectedHostLabel = selectedHost?.label,
        isBluetoothHost = configState.isBluetoothHost,
        isMoonlightHost = configState.isMoonlightHost,
        typeLoad = configState.typeLoad,
        types = mapTypeOptions(configState, lastUsed),
        selectedTypeId = draft?.type,
        lastUsedHint = buildLastUsedHint(context, bindingViewModel, lastUsed, selectedHost?.label, configState.isBluetoothHost),
        moonlightSession = configState.moonlightSession,
        blocker = mapBindingBlocker(context, configState.blocker),
        isDirty = configState.isDirty,
        canApply = configState.canApply,
        applyingMessage = resolveApplyingMessage(context, applyState),
        applyErrorMessage = (applyState as? ApplyState.Finished)?.errorMessage,
        micNeedsPermission = base.micNeedsPermission || configState.micNeedsPermission,
        micMuteHintVisible = base.micAvailable && base.micEnabled && configState.micPermissionGranted,
        features = features,
    )
}

private fun buildLastUsedHint(
    context: Context,
    bindingViewModel: ConfigureBindingsViewModel,
    lastUsed: Int?,
    hostLabel: String?,
    isBluetoothHost: Boolean,
): String? =
    if (lastUsed != null && hostLabel != null && !isBluetoothHost) {
        context.getString(R.string.binding_last_used_on_pc, bindingViewModel.typeLabel(lastUsed), hostLabel)
    } else {
        null
    }

private fun previewFeatureChips(
    context: Context,
    configState: ConfigUiState,
    rowCaps: SlotCapabilities?,
): List<FeaturePreviewChipUi> {
    if (!configState.hostChosen) return emptyList()
    val caps =
        configState.capabilities.takeIf { it != SlotCapabilities.NONE }
            ?: rowCaps
            ?: SlotCapabilities.NONE
    return featureMatrixChips(context, caps)
}

private fun goneControllerBaseUi(
    context: Context,
    configState: ConfigUiState,
    bindingViewModel: ConfigureBindingsViewModel,
): ControllerDetailUi? {
    val snap = configState.snapshot.takeIf { configState.loaded } ?: return null
    val hostLabel = configState.draft?.hostId?.let { id -> configState.knownHostLabels[id] }
    val emulateLabel = configState.draft?.type?.let(bindingViewModel::typeLabel)
    return ControllerDetailUi(
        slotId = snap.slotId,
        name = snap.name.ifBlank { context.getString(R.string.dish_controller) },
        transportLabel = transportLabelForLink(context, snap.link),
        status = DishStatusUi(DishMarkKind.DASH, DishTone.MUTED, context.getString(R.string.dish_not_connected)),
        controllerPresent = false,
        isBound = snap.bound,
        isStreaming = false,
        boundHostLabel = hostLabel,
        emulateLabel = emulateLabel,
        motionAvailable = false,
        motionEnabled = false,
        motionOffInSettings = false,
        rumbleAvailable = false,
        rumbleEnabled = false,
        rumbleOffInSettings = false,
        trackpadChoices = emptyList(),
        trackpadPick = configState.trackpadPickInForce,
        touchpadOffInSettings = false,
        micAvailable = false,
        micEnabled = false,
        micNeedsPermission = false,
        speakerAvailable = false,
        speakerEnabled = false,
        usbDirectCapable = false,
        usbDirectEnabled = false,
        showDeadzonesAndRemap = false,
        leftDeadzone = 0f,
        rightDeadzone = 0f,
        remapOverrideCount = 0,
        features = emptyList(),
    )
}

private fun mapDestinationHosts(
    context: Context,
    state: ConfigUiState,
    hostMetaById: Map<String, HostDestinationMeta>,
): List<BindingHostOptionUi> =
    state.hosts.map { host ->
        val summary = state.connections.firstOrNull { it.id == host.id }
        val meta = hostMetaById[host.id]
        BindingHostOptionUi(
            id = host.id,
            label = host.label,
            kindLabel = context.getString(kindLabelRes(host.kind)),
            statusTone = destinationStatusTone(summary),
            statusLabel = destinationStatusLabel(context, host.kind, summary, meta?.rttMs),
            slotSummary = destinationSlotSummary(context, host.kind, summary, meta),
        )
    }

private fun mapTypeOptions(
    state: ConfigUiState,
    lastUsed: Int?,
): List<BindingTypeOptionUi> =
    state.typeOptions.map { option ->
        BindingTypeOptionUi(
            id = option.id,
            label = option.label,
            lastUsedHere = option.id == lastUsed,
        )
    }

private fun mapBindingBlocker(
    context: Context,
    blocker: BindingBlocker?,
): UnifiedBlockerUi? =
    when (blocker) {
        null -> null
        BindingBlocker.InputLost ->
            UnifiedBlockerUi(
                title = context.getString(R.string.binding_edge_input_lost_title),
                detail = context.getString(R.string.binding_gone_message),
            )
        is BindingBlocker.HostLost ->
            UnifiedBlockerUi(
                title = context.getString(R.string.binding_edge_host_lost_title),
                detail = context.getString(R.string.binding_edge_host_lost_detail, blocker.hostLabel),
                actionLabel = if (blocker.reconnecting) null else context.getString(R.string.binding_edge_action_reconnect),
            )
        BindingBlocker.HostUnsteady ->
            UnifiedBlockerUi(
                title = context.getString(R.string.pc_status_stopped_responding),
                detail = context.getString(R.string.dish_stopped_responding),
                actionLabel = context.getString(R.string.action_close),
                isUnsteady = true,
            )
    }

private fun resolveApplyingMessage(
    context: Context,
    applyState: ApplyState,
): String? =
    when (applyState) {
        is ApplyState.Running ->
            applyState.steps.getOrNull(applyState.doneCount)?.label ?: context.getString(R.string.dish_applying)
        else -> null
    }
