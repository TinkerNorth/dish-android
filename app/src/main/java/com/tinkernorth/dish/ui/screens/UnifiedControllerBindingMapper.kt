// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ApplyState
import com.tinkernorth.dish.ui.main.BindingCardDisplay
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.HostDestinationMeta
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.directUnlockedFeaturesForTarget
import com.tinkernorth.dish.ui.main.isBindingStreaming
import com.tinkernorth.dish.ui.main.isPathUnreadable
import com.tinkernorth.dish.ui.main.lastUsedTypeFor
import com.tinkernorth.dish.ui.main.mapBindingCard
import com.tinkernorth.dish.ui.main.resolveCardText
import com.tinkernorth.dish.ui.main.typeLabel

/**
 * Maps live controller & draft state into [EditBindingUi] for the dedicated Draft Edit Binding
 * screen (D-88).
 */
internal fun buildEditBindingUi(
    context: Context,
    row: ControllerRow?,
    bindingViewModel: ConfigureBindingsViewModel,
    configState: ConfigUiState,
    applyState: ApplyState,
    hostMetaById: Map<String, HostDestinationMeta>,
    hostFeatures: HostFeatureSet? = null,
): EditBindingUi? {
    val snap = configState.snapshot.takeIf { configState.loaded }
    val slotId = row?.slot?.id ?: snap?.slotId ?: return null
    val name = row?.slot?.name ?: snap?.name?.ifBlank { context.getString(R.string.dish_controller) } ?: return null
    val bindingDisplay =
        row?.let {
            mapBindingCard(
                it,
                hostFeatures = hostFeatures,
                micPermissionGranted = configState.micPermissionGranted,
            )
        }
    val draft = configState.draft
    val hostId = draft?.hostId
    val selectedHost = configState.selectedHost
    val lastUsed = hostId?.let(bindingViewModel::lastUsedTypeFor)
    val liveRow = row?.takeIf(::isRowLiveForBinding)
    return EditBindingUi(
        slotId = slotId,
        name = name,
        transportLabel = resolveEditTransportLabel(context, row, snap?.link),
        status = resolveEditBindingStatus(context, row, configState, bindingDisplay),
        controllerPresent = if (configState.loaded) configState.controllerPresent else row != null,
        isBound = row?.slot?.boundConnectionId != null || snap?.bound == true,
        isStreaming = liveRow != null,
        boundHostLabel = row?.slot?.boundStatus?.label ?: hostId?.let { configState.knownHostLabels[it] },
        emulateLabel = draft?.type?.let(bindingViewModel::typeLabel),
        hosts = mapDestinationHosts(context, configState, hostMetaById).toDishList(),
        selectedHostId = hostId,
        selectedHostLabel = selectedHost?.label,
        isBluetoothHost = configState.isBluetoothHost,
        isMoonlightHost = configState.isMoonlightHost,
        typeLoad = configState.typeLoad,
        types = mapTypeOptions(configState, lastUsed).toDishList(),
        selectedTypeId = draft?.type,
        lastUsedHint = buildLastUsedHint(context, bindingViewModel, lastUsed, selectedHost?.label, configState.isBluetoothHost),
        moonlightSession = configState.moonlightSession,
        blocker = mapBindingBlocker(context, configState.blocker),
        features = previewFeatureChips(context, configState, row?.motionCap).toDishList(),
        canSwitchToDirect = canSwitchToDirectFor(row, configState),
        micNeedsPermission = configState.micNeedsPermission,
        canOpenGamepad = liveRow?.slot?.inputType == SlotInputType.VIRTUAL,
        canOpenTouchpad = liveRow?.slot?.inputType == SlotInputType.PHYSICAL && liveRow.pointer?.touchpadOpenable == true,
        liveDirections =
            bindingDisplay
                ?.let {
                    bindingDirections(context, it).toList().map { fact ->
                        fact.description
                    }
                }.orEmpty()
                .toDishList(),
        liveSlotFact = liveSlotFactFor(context, bindingDisplay),
        isDirty = configState.isDirty,
        canApply = configState.canApply,
        applyingMessage = resolveApplyingMessage(context, applyState),
        applyErrorMessage = (applyState as? ApplyState.Finished)?.errorMessage,
    )
}

private fun isRowLiveForBinding(row: ControllerRow): Boolean =
    !row.slot.isDisconnecting &&
        !isPathUnreadable(row.pathCard) &&
        isBindingStreaming(row.slot, row.slot.boundStatus, row.slotAssignment)

private fun resolveEditTransportLabel(
    context: Context,
    row: ControllerRow?,
    link: BindingLink?,
): String = row?.let { controllerCardUiFrom(context, it).transportLabel } ?: link?.let { transportLabelForLink(context, it) }.orEmpty()

private fun resolveEditBindingStatus(
    context: Context,
    row: ControllerRow?,
    configState: ConfigUiState,
    bindingDisplay: BindingCardDisplay?,
): DishStatusUi =
    when {
        !configState.controllerPresent && row == null ->
            DishStatusUi(DishMarkKind.DASH, DishTone.MUTED, context.getString(R.string.dish_not_connected))
        bindingDisplay != null ->
            DishStatusUi(
                mark = bindingDisplay.status.mark.toDishMark(),
                tone = bindingDisplay.status.tone.toDishTone(),
                label = resolveCardText(context, bindingDisplay.status.text),
                banded = bindingDisplay.status.banded,
            )
        row != null -> controllerCardUiFrom(context, row).status
        else -> DishStatusUi(DishMarkKind.RING, DishTone.MUTED, context.getString(R.string.dish_not_bound))
    }

private fun canSwitchToDirectFor(
    row: ControllerRow?,
    configState: ConfigUiState,
): Boolean {
    val host = configState.selectedHost
    val draft = configState.draft
    val path = row?.pathCard
    val snap = configState.snapshot.takeIf { configState.loaded }
    val usbCapable =
        (path != null && ((path.directAvailable && path.recognized) || path.wiredSwitchAvailable)) ||
            (snap?.link == BindingLink.USB && snap.directCapable)
    val eligible =
        host?.kind == ConnectionKind.SATELLITE &&
            draft != null &&
            !draft.directOn &&
            path?.currentMode != InputPathMode.Direct &&
            usbCapable
    if (!eligible) return false
    val caps =
        configState.capabilities.takeIf { it != SlotCapabilities.NONE }
            ?: row?.motionCap
            ?: SlotCapabilities.NONE
    return directUnlockedFeaturesForTarget(path, caps).isNotEmpty()
}

private fun liveSlotFactFor(
    context: Context,
    bindingDisplay: BindingCardDisplay?,
): DishFactRowUi? =
    bindingDisplay?.let {
        DishFactRowUi(
            label = context.getString(R.string.dish_slot),
            value = resolveCardText(context, it.slotFact.text),
            tone = if (it.slotFact.muted) DishTone.MUTED else DishTone.ON_SURFACE,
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

private fun resolveApplyingMessage(
    context: Context,
    applyState: ApplyState,
): String? =
    when (applyState) {
        is ApplyState.Running ->
            applyState.steps.getOrNull(applyState.doneCount)?.label ?: context.getString(R.string.dish_applying)
        else -> null
    }
