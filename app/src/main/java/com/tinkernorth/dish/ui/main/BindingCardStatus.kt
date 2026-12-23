// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone

internal fun bindingStatusDisplay(
    row: ControllerRow,
    bound: ConnectionSummary,
    hostFeatures: HostFeatureSet? = null,
): BindingStatusDisplay {
    val slot = row.slot
    val path = row.pathCard
    val assignment = row.slotAssignment
    val error = assignment?.applyError?.takeIf { it != APPLY_ERROR_OK }
    val cantRead = isPathUnreadable(path)
    val guessedDirectLayout = path?.currentMode == InputPathMode.Direct && path.risk == PathRisk.GuessedLayout

    return when {
        cantRead ->
            BindingStatusDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                text = CardTextSpec.Text(R.string.dish_not_responding),
                banded = true,
            )

        error != null && error != APPLY_ERROR_SLOTS_FULL ->
            BindingStatusDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                text = CardTextSpec.Text(R.string.dish_couldn_t_apply),
                banded = true,
            )

        bound.live == LinkState.Stale ->
            bindingWarningStatus(R.string.dish_needs_pairing, BindingFixDisplay(R.string.dish_pair, BindingFixTarget.PAIR_HOST))

        bound.live == LinkState.Unstable ->
            bindingWarningStatus(
                R.string.dish_stopped_responding,
                BindingFixDisplay(R.string.dish_reconnect, BindingFixTarget.RECONNECT_HOST),
            )

        error == APPLY_ERROR_SLOTS_FULL -> bindingWarningStatus(R.string.dish_no_free_slot)

        guessedDirectLayout -> bindingWarningStatus(R.string.dish_layout_guessed)

        else ->
            bindingFeatureProblemStatus(row, bound, hostFeatures)
                ?: bindingHealthyStatusDisplay(slot, path, bound, assignment)
    }
}

private fun bindingFeatureProblemStatus(
    row: ControllerRow,
    bound: ConnectionSummary,
    hostFeatures: HostFeatureSet?,
): BindingStatusDisplay? {
    val problems = mutableListOf<BindingStatusDisplay>()
    val allowDirectFix = bound.kind == ConnectionKind.SATELLITE
    val directNeeded =
        if (allowDirectFix) {
            directUnlockedFeaturesForTarget(row.pathCard, row.motionCap)
        } else {
            emptySet()
        }
    val directPermissionNeeded =
        allowDirectFix &&
            row.pathCard?.failure == DirectClaimFailure.PermissionDenied &&
            directNeeded.isNotEmpty()
    if (directPermissionNeeded) {
        problems += bindingWarningStatus(R.string.dish_needs_direct, BindingFixDisplay(R.string.dish_allow, BindingFixTarget.USE_DIRECT))
    } else if (directNeeded.isNotEmpty()) {
        val text =
            if (directNeeded.size == 1) {
                CardTextSpec.Text(R.string.dish_needs_direct)
            } else {
                CardTextSpec.Plural(R.plurals.dish_n_features_need_direct, quantity = directNeeded.size)
            }
        problems +=
            BindingStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = text,
                banded = true,
                fix = BindingFixDisplay(R.string.dish_switch, BindingFixTarget.USE_DIRECT),
            )
    }
    if (row.hostCompat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED) {
        problems += bindingWarningStatus(R.string.dish_update_needed)
    }
    if (bound.live == LinkState.Connected) {
        collectLiveBindingRuntimeProblems(row, bound, hostFeatures, problems)
    }
    return when {
        problems.isEmpty() -> null
        problems.size == 1 -> problems.first()
        else -> {
            val directCount = directNeeded.size
            val nonDirectCount = problems.size - if (directCount > 0) 1 else 0
            BindingStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = CardTextSpec.Plural(R.plurals.dish_n_problems, quantity = directCount + nonDirectCount),
                banded = true,
                fix = BindingFixDisplay(R.string.dish_see_all, BindingFixTarget.EDIT_BINDING),
            )
        }
    }
}

private fun collectLiveBindingRuntimeProblems(
    row: ControllerRow,
    bound: ConnectionSummary,
    hostFeatures: HostFeatureSet?,
    out: MutableList<BindingStatusDisplay>,
) {
    val caps = row.motionCap
    micRuntimeProblem(caps, bound, hostFeatures)?.let(out::add)
    featureStoppedProblem(caps, Feature.MOTION, R.string.dish_motion_stopped)?.let(out::add)
    featureStoppedProblem(caps, Feature.SPEAKER, R.string.dish_speaker_isn_t_playing)?.let(out::add)
    featureStoppedProblem(caps, Feature.HAPTIC_AUDIO, R.string.card_status_haptics_not_playing)?.let(out::add)
    if (bound.kind == ConnectionKind.SATELLITE && hostFeatures?.mouseControlDenyReason != null) {
        out += bindingWarningStatus(R.string.dish_mouse_control_is_off)
    }
}

private fun micRuntimeProblem(
    caps: SlotCapabilities,
    bound: ConnectionSummary,
    hostFeatures: HostFeatureSet?,
): BindingStatusDisplay? {
    if (!caps.isEnabled(Feature.MIC)) return null
    if (Feature.MIC in caps.runtimeDown) {
        return bindingWarningStatus(
            textRes = R.string.dish_microphone_needs_access,
            fix = BindingFixDisplay(R.string.dish_allow, BindingFixTarget.ALLOW_MIC),
        )
    }
    val hostBlocksMic = bound.kind == ConnectionKind.SATELLITE && hostFeatures != null && !hostFeatures.controllerMic
    val padSupportsMic = caps.inputOk(Feature.MIC) && caps.typeOk(Feature.MIC)
    return if (hostBlocksMic && padSupportsMic) bindingWarningStatus(R.string.dish_microphone_off_on_the_pc) else null
}

private fun featureStoppedProblem(
    caps: SlotCapabilities,
    feature: Feature,
    @StringRes textRes: Int,
): BindingStatusDisplay? =
    if (feature in caps.runtimeDown && caps.isEnabled(feature)) {
        bindingWarningStatus(textRes, BindingFixDisplay(R.string.dish_see_why, BindingFixTarget.EDIT_BINDING))
    } else {
        null
    }

private fun bindingWarningStatus(
    @StringRes textRes: Int,
    fix: BindingFixDisplay? = null,
): BindingStatusDisplay =
    BindingStatusDisplay(
        mark = StatusMarkKind.TRIANGLE,
        tone = StatusTone.WARNING,
        text = CardTextSpec.Text(textRes),
        banded = true,
        fix = fix,
    )

private fun bindingHealthyStatusDisplay(
    slot: ControllerSlot,
    path: PathCard?,
    bound: ConnectionSummary,
    assignment: SlotAssignment?,
): BindingStatusDisplay {
    val awaitingReg = bound.live == LinkState.Connected && !isBindingStreaming(slot, bound, assignment)
    return when {
        path?.restoring == true || bound.live == LinkState.Connecting || awaitingReg ->
            BindingStatusDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                text = CardTextSpec.Text(R.string.dish_checking),
                banded = false,
            )

        slot.isDisconnecting ->
            BindingStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                text = CardTextSpec.Text(R.string.dish_waiting_for_controller),
                banded = false,
            )

        isBindingStreaming(slot, bound, assignment) ->
            BindingStatusDisplay(
                mark = StatusMarkKind.DOT,
                tone = StatusTone.SUCCESS,
                text = CardTextSpec.Text(R.string.dish_streaming),
                banded = false,
            )

        bound.kind == ConnectionKind.BLUETOOTH ->
            BindingStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                text = CardTextSpec.Text(R.string.dish_waiting_to_connect),
                banded = false,
            )

        else ->
            BindingStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                text = CardTextSpec.Text(R.string.dish_waiting_for_pc),
                banded = false,
            )
    }
}
