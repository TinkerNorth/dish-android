// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_DS4
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.common.bundledControllerTypeLabelRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes

internal enum class BindingFixTarget {
    PAIR_HOST,
    RECONNECT_HOST,
    USE_DIRECT,
    ALLOW_MIC,
    EDIT_BINDING,
}

internal enum class BindingPrimaryTarget {
    OPEN_GAMEPAD,
    OPEN_TOUCHPAD,
    EDIT_BINDING,
    RETRY_BIND,
}

internal data class BindingFixDisplay(
    @param:StringRes val labelRes: Int,
    val target: BindingFixTarget,
)

internal data class BindingStatusDisplay(
    val mark: StatusMarkKind,
    val tone: StatusTone,
    val text: CardTextSpec,
    val banded: Boolean,
    val fix: BindingFixDisplay? = null,
)

internal data class BindingSlotFactDisplay(
    val text: CardTextSpec,
    val tone: StatusTone,
    val muted: Boolean,
)

internal sealed interface BindingRatesDisplay {
    data object DirectLink : BindingRatesDisplay

    data object Paused : BindingRatesDisplay

    data class Live(
        val input: RateValueDisplay,
        val motion: RateValueDisplay?,
        val touch: Boolean,
        val rttMs: Long? = null,
    ) : BindingRatesDisplay
}

internal data class BindingPrimaryActionDisplay(
    @param:StringRes val labelRes: Int,
    val emphasis: CardButtonEmphasis,
    @param:DrawableRes val iconRes: Int?,
    val target: BindingPrimaryTarget,
)

internal data class BindingCardDisplay(
    val slotId: String,
    val connectionId: String,
    @param:DrawableRes val tileIconRes: Int,
    val name: String,
    val destinationName: String?,
    val battery: ControllerBatteryDisplay?,
    val status: BindingStatusDisplay,
    val emulateAs: EmulateAsDisplay,
    val slotFact: BindingSlotFactDisplay,
    val rates: BindingRatesDisplay,
    val destinationKind: ConnectionKind?,
    val liveFeatures: CapabilitySet,
    val hasMicLamp: Boolean,
    val primaryAction: BindingPrimaryActionDisplay?,
)

/**
 * Pure D-89 mapper for an active Binding card on Place 1 Home. Returns `null` when [row] is not
 * bound to any destination.
 */
internal fun mapBindingCard(
    row: ControllerRow,
    rttMs: Long? = null,
    hostFeatures: HostFeatureSet? = null,
    micPermissionGranted: Boolean = false,
): BindingCardDisplay? {
    val slot = row.slot
    val bound = slot.boundStatus
    val destinationId = bound?.id ?: slot.boundConnectionId ?: return null
    val rates =
        bound?.let { bindingRatesDisplayFor(row, it, row.inputRates, row.screenPeakHz, row.pathCard?.directPollHz, rttMs) }
            ?: BindingRatesDisplay.Paused
    return BindingCardDisplay(
        slotId = slot.id,
        connectionId = destinationId,
        tileIconRes = if (slot.inputType == SlotInputType.VIRTUAL) R.drawable.ic_phone else R.drawable.ic_gamepad,
        name = slot.name,
        destinationName = bound?.label,
        battery = controllerBatteryDisplay(slot),
        status =
            bound?.let { bindingStatusDisplay(row, it, hostFeatures) }
                ?: BindingStatusDisplay(StatusMarkKind.SPINNER, StatusTone.PRIMARY, CardTextSpec.Text(R.string.dish_checking), false),
        emulateAs = bound?.let { bindingEmulateAsDisplay(slot, it) } ?: EmulateAsDisplay.ResourceLabel(R.string.dish_waiting),
        slotFact = bindingSlotFactDisplay(slot, bound, row.slotAssignment),
        rates = rates,
        destinationKind = bound?.kind,
        liveFeatures = if (rates == BindingRatesDisplay.Paused) CapabilitySet.EMPTY else liveBindingFeatures(row, micPermissionGranted),
        hasMicLamp =
            slot.inputType == SlotInputType.VIRTUAL ||
                (row.pathCard?.currentMode == InputPathMode.Direct && row.pathCard.direct.micMuteLed),
        primaryAction = bound?.let { bindingPrimaryActionDisplay(row, it) },
    )
}

private fun liveBindingFeatures(
    row: ControllerRow,
    micPermissionGranted: Boolean,
): CapabilitySet {
    val caps = row.motionCap
    val features = caps.live.features.toMutableSet()
    // The descriptor advertises extended buttons without a user switch.
    if (caps.isAvailable(Feature.EXTENDED_BUTTONS) && Feature.EXTENDED_BUTTONS !in caps.runtimeDown) {
        features += Feature.EXTENDED_BUTTONS
    }
    if (row.pointer?.mode != TOUCHPAD_MODE_DS4) features -= Feature.TOUCHPAD
    if (!micPermissionGranted) features -= Feature.MIC
    return CapabilitySet(features)
}

internal fun isBindingStreaming(
    slot: ControllerSlot,
    bound: ConnectionSummary?,
    assignment: SlotAssignment?,
): Boolean =
    bound != null &&
        isSlotStreaming(bound, assignment) &&
        (bound.kind != ConnectionKind.MOONLIGHT || assignment?.registered == true) &&
        (slot.id !in bound.boundSlotIds || slot.id in bound.registeredSlotIds)

private fun bindingEmulateAsDisplay(
    slot: ControllerSlot,
    bound: ConnectionSummary,
): EmulateAsDisplay =
    when (bound.kind) {
        ConnectionKind.BLUETOOTH -> {
            val profile = bound.btProfile?.takeIf { it.isNotBlank() }
            if (profile != null) EmulateAsDisplay.RawLabel(profile) else EmulateAsDisplay.ResourceLabel(R.string.picker_type_xbox)
        }
        ConnectionKind.MOONLIGHT -> {
            val type = bound.satelliteControllerTypes[slot.id] ?: AUTO
            EmulateAsDisplay.ResourceLabel(moonlightTypeLabelRes(type))
        }
        ConnectionKind.SATELLITE -> {
            val type = bound.satelliteControllerTypes[slot.id] ?: CONTROLLER_TYPE_XBOX
            EmulateAsDisplay.ResourceLabel(bundledControllerTypeLabelRes(type))
        }
    }

internal fun bindingSlotFactDisplay(
    slot: ControllerSlot,
    bound: ConnectionSummary?,
    assignment: SlotAssignment?,
): BindingSlotFactDisplay {
    if (bound == null) return BindingSlotFactDisplay(CardTextSpec.Text(R.string.dish_waiting), StatusTone.MUTED, true)
    val error = assignment?.applyError?.takeIf { it != APPLY_ERROR_OK }
    val defaultMax =
        if (bound.kind == ConnectionKind.MOONLIGHT) DEFAULT_MOONLIGHT_MAX_SLOTS else DEFAULT_SATELLITE_MAX_SLOTS
    val max = assignment?.maxSlots?.takeIf { it > 0 } ?: defaultMax
    return when {
        error == APPLY_ERROR_SLOTS_FULL ->
            BindingSlotFactDisplay(
                text = CardTextSpec.Text(R.string.dish_pc_full_n_of_n, max, max),
                tone = StatusTone.WARNING,
                muted = false,
            )

        !slot.isDisconnecting && isBindingStreaming(slot, bound, assignment) && bound.kind == ConnectionKind.BLUETOOTH ->
            BindingSlotFactDisplay(
                text = CardTextSpec.Text(R.string.dish_one_pad_bluetooth),
                tone = StatusTone.MUTED,
                muted = false,
            )

        !slot.isDisconnecting && isBindingStreaming(slot, bound, assignment) ->
            BindingSlotFactDisplay(
                text = CardTextSpec.Text(R.string.dish_n_of_n, assignment?.slotNumber ?: 1, max),
                tone = StatusTone.MUTED,
                muted = false,
            )

        else ->
            BindingSlotFactDisplay(
                text = CardTextSpec.Text(R.string.dish_waiting),
                tone = StatusTone.MUTED,
                muted = true,
            )
    }
}

internal fun bindingRatesDisplayFor(
    row: ControllerRow,
    bound: ConnectionSummary,
    inputRates: SlotInputRates?,
    screenPeakHz: Int,
    directPollHz: Int?,
    rttMs: Long? = null,
): BindingRatesDisplay {
    val slot = row.slot
    val cantRead = isPathUnreadable(row.pathCard)
    if (cantRead || slot.isDisconnecting || !isBindingStreaming(slot, bound, row.slotAssignment)) {
        return BindingRatesDisplay.Paused
    }
    if (bound.kind == ConnectionKind.BLUETOOTH) {
        return BindingRatesDisplay.DirectLink
    }
    val inputRate = primaryRateDisplayFor(row, inputRates, screenPeakHz, directPollHz)
    val motion =
        if (Feature.MOTION in row.motionCap.live) {
            val hz = inputRates?.gyroHz ?: 0
            if (hz > 0) RateValueDisplay.Measured(hz) else RateValueDisplay.Pending
        } else {
            null
        }
    return BindingRatesDisplay.Live(
        input = inputRate,
        motion = motion,
        touch = slot.inputType == SlotInputType.VIRTUAL,
        rttMs = rttMs,
    )
}

private fun bindingPrimaryActionDisplay(
    row: ControllerRow,
    bound: ConnectionSummary,
): BindingPrimaryActionDisplay? {
    val slot = row.slot
    val error = row.slotAssignment?.applyError?.takeIf { it != APPLY_ERROR_OK }
    val live = !slot.isDisconnecting && !isPathUnreadable(row.pathCard) && isBindingStreaming(slot, bound, row.slotAssignment)
    return when {
        error == APPLY_ERROR_SLOTS_FULL ->
            BindingPrimaryActionDisplay(
                labelRes = R.string.dish_bind_elsewhere,
                emphasis = CardButtonEmphasis.FILLED,
                iconRes = null,
                target = BindingPrimaryTarget.EDIT_BINDING,
            )

        error != null ->
            BindingPrimaryActionDisplay(
                labelRes = R.string.dish_try_again,
                emphasis = CardButtonEmphasis.FILLED,
                iconRes = null,
                target = BindingPrimaryTarget.RETRY_BIND,
            )

        live && slot.inputType == SlotInputType.VIRTUAL ->
            BindingPrimaryActionDisplay(
                labelRes = R.string.dish_open_gamepad,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_open_gamepad,
                target = BindingPrimaryTarget.OPEN_GAMEPAD,
            )

        live && slot.inputType == SlotInputType.PHYSICAL && row.pointer?.touchpadOpenable == true ->
            BindingPrimaryActionDisplay(
                labelRes = R.string.dish_open_touchpad,
                emphasis = CardButtonEmphasis.TONAL,
                iconRes = R.drawable.ic_open_touchpad,
                target = BindingPrimaryTarget.OPEN_TOUCHPAD,
            )

        else -> null
    }
}
