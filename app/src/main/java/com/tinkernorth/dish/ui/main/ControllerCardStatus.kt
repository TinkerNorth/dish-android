// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone

internal const val APPLY_ERROR_OK = "ok"
internal const val APPLY_ERROR_SLOTS_FULL = "slots_full"

internal fun isSlotStreaming(
    bound: ConnectionSummary?,
    assignment: SlotAssignment?,
): Boolean {
    if (bound == null || bound.live != LinkState.Connected) return false
    if (assignment == null) return true
    if (assignment.applyError != null && assignment.applyError != APPLY_ERROR_OK) return false
    return assignment.registered
}

internal fun controllerStatusDisplay(row: ControllerRow): ControllerStatusDisplay {
    val slot = row.slot
    val path = row.pathCard
    val bound = slot.boundStatus
    val notResponding = path != null && (path.failure != null || path.needsReplug || path.restoreStuck)
    val guessedDirectLayout = path?.currentMode == InputPathMode.Direct && path.risk == PathRisk.GuessedLayout

    return when {
        slot.isDisconnecting ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                text = CardTextSpec.Text(R.string.card_status_not_connected),
                banded = false,
            )

        notResponding ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                text = CardTextSpec.Text(R.string.card_status_not_responding),
                banded = true,
            )

        guessedDirectLayout ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = CardTextSpec.Text(R.string.card_status_layout_guessed),
                banded = true,
                fix = ControllerFixDisplay(R.string.card_fix_check_buttons, ControllerFixTarget.CHECK_BUTTONS),
            )

        else ->
            featureProblemStatus(row)
                ?: healthyStatusDisplay(path, bound, row.slotAssignment)
    }
}

private fun featureProblemStatus(row: ControllerRow): ControllerStatusDisplay? {
    val directNeeded = directNeededFeatures(row.pathCard)
    val runtimeProblems = runtimeDownProblems(row)
    val totalDistinct = (if (directNeeded.isNotEmpty()) 1 else 0) + runtimeProblems.size

    if (totalDistinct == 0) return null
    if (totalDistinct > 1) {
        val count = directNeeded.size + runtimeProblems.size
        return ControllerStatusDisplay(
            mark = StatusMarkKind.TRIANGLE,
            tone = StatusTone.WARNING,
            text = CardTextSpec.Plural(R.plurals.card_status_n_problems, quantity = count),
            banded = true,
            fix = ControllerFixDisplay(R.string.card_fix_see_all, ControllerFixTarget.OPEN_CONFIG),
        )
    }
    if (directNeeded.isNotEmpty()) {
        val text =
            if (directNeeded.size == 1) {
                CardTextSpec.Text(directNeeded.first())
            } else {
                CardTextSpec.Plural(R.plurals.card_status_n_features_need_direct, quantity = directNeeded.size)
            }
        return ControllerStatusDisplay(
            mark = StatusMarkKind.TRIANGLE,
            tone = StatusTone.WARNING,
            text = text,
            banded = true,
            fix = ControllerFixDisplay(R.string.card_fix_use_direct, ControllerFixTarget.USE_DIRECT),
        )
    }
    return runtimeProblems.first()
}

private fun directNeededFeatures(path: PathCard?): List<Int> {
    if (path == null) return emptyList()
    val canSwitchToDirect = path.directAvailable && path.recognized
    val alreadyDirect = path.currentMode == InputPathMode.Direct
    if (!canSwitchToDirect || alreadyDirect) return emptyList()
    return buildList {
        if (path.suggestDirectForTouch) add(R.string.card_status_touchpad_needs_direct)
        if (!path.standard.motion && path.direct.motion) add(R.string.card_status_motion_needs_direct)
        if (!path.standard.rumble && path.direct.rumble) add(R.string.card_status_rumble_needs_direct)
    }
}

private fun runtimeDownProblems(row: ControllerRow): List<ControllerStatusDisplay> {
    val bound = row.slot.boundStatus ?: return emptyList()
    if (bound.live != LinkState.Connected) return emptyList()
    val down = row.motionCap.runtimeDown
    return buildList {
        if (Feature.MIC in down && row.motionCap.isEnabled(Feature.MIC)) {
            add(warningStatus(R.string.card_status_mic_needs_access, R.string.card_fix_allow))
        }
        if (Feature.MOTION in down && row.motionCap.isEnabled(Feature.MOTION)) {
            add(warningStatus(R.string.card_status_motion_stopped, R.string.card_fix_see_why))
        }
        if (Feature.SPEAKER in down && row.motionCap.isEnabled(Feature.SPEAKER)) {
            add(warningStatus(R.string.card_status_speaker_not_playing, R.string.card_fix_see_why))
        }
        if (Feature.HAPTIC_AUDIO in down && row.motionCap.isEnabled(Feature.HAPTIC_AUDIO)) {
            add(warningStatus(R.string.card_status_haptics_not_playing, R.string.card_fix_see_why))
        }
    }
}

private fun warningStatus(
    @StringRes textRes: Int,
    @StringRes fixRes: Int,
): ControllerStatusDisplay =
    ControllerStatusDisplay(
        mark = StatusMarkKind.TRIANGLE,
        tone = StatusTone.WARNING,
        text = CardTextSpec.Text(textRes),
        banded = true,
        fix = ControllerFixDisplay(fixRes, ControllerFixTarget.OPEN_CONFIG),
    )

private fun healthyStatusDisplay(
    path: PathCard?,
    bound: ConnectionSummary?,
    assignment: SlotAssignment?,
): ControllerStatusDisplay =
    when {
        path?.restoring == true || bound?.live == LinkState.Connecting ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                text = CardTextSpec.Text(R.string.card_status_checking_pc),
                banded = false,
            )

        isSlotStreaming(bound, assignment) ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.DOT,
                tone = StatusTone.SUCCESS,
                text = CardTextSpec.Text(R.string.card_status_streaming),
                banded = false,
            )

        else ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                text = CardTextSpec.Text(R.string.card_status_connected),
                banded = false,
            )
    }

internal fun controllerSendsToDisplay(row: ControllerRow): SendsToDisplay {
    val slot = row.slot
    val bound =
        slot.boundStatus ?: return SendsToDisplay(
            mark = StatusMarkKind.DASH,
            tone = StatusTone.MUTED,
            prefix = CardTextSpec.Text(R.string.binding_card_not_bound),
            hostName = null,
            muted = true,
        )
    if (bound.kind == ConnectionKind.BLUETOOTH) {
        return bluetoothSendsToDisplay(slot, bound)
    }
    return slottedSendsToDisplay(slot, bound, row.slotAssignment)
}

private fun bluetoothSendsToDisplay(
    slot: ControllerSlot,
    bound: ConnectionSummary,
): SendsToDisplay =
    when {
        slot.isDisconnecting || bound.live == LinkState.Unstable || bound.live == LinkState.Connecting ->
            SendsToDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.WARNING,
                prefix = CardTextSpec.Text(R.string.card_sends_held),
                hostName = bound.label,
                muted = false,
            )

        bound.live == LinkState.Connected ->
            SendsToDisplay(
                mark = StatusMarkKind.DOT,
                tone = StatusTone.SUCCESS,
                prefix = null,
                hostName = bound.label,
                muted = false,
            )

        else ->
            SendsToDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                prefix = CardTextSpec.Text(R.string.card_sends_waiting),
                hostName = bound.label,
                muted = false,
            )
    }

private fun slottedSendsToDisplay(
    slot: ControllerSlot,
    bound: ConnectionSummary,
    assignment: SlotAssignment?,
): SendsToDisplay {
    val error = assignment?.applyError?.takeIf { it != APPLY_ERROR_OK }
    val slotHeld = slot.isDisconnecting || bound.live == LinkState.Unstable
    val awaitingRegistration = bound.live == LinkState.Connected && assignment != null && !assignment.registered
    val isApplying = bound.live == LinkState.Connecting || awaitingRegistration
    return when {
        error == APPLY_ERROR_SLOTS_FULL ->
            SendsToDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                prefix = CardTextSpec.Text(R.string.card_sends_no_free_slot),
                hostName = bound.label,
                muted = false,
            )

        error != null ->
            SendsToDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                prefix = CardTextSpec.Text(R.string.card_sends_couldnt_bind),
                hostName = bound.label,
                muted = false,
            )

        slotHeld ->
            SendsToDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.WARNING,
                prefix =
                    if (assignment != null) {
                        CardTextSpec.Text(R.string.card_sends_slot_of_held, assignment.slotNumber, assignment.maxSlots)
                    } else {
                        CardTextSpec.Text(R.string.card_sends_held)
                    },
                hostName = bound.label,
                muted = false,
            )

        isApplying ->
            SendsToDisplay(
                mark = StatusMarkKind.SPINNER,
                tone = StatusTone.PRIMARY,
                prefix = CardTextSpec.Text(R.string.card_sends_applying),
                hostName = bound.label,
                muted = false,
            )

        bound.live == LinkState.Connected -> {
            val number = assignment?.slotNumber ?: 1
            val max = assignment?.maxSlots ?: DEFAULT_MAX_SLOTS
            SendsToDisplay(
                mark = StatusMarkKind.DOT,
                tone = StatusTone.SUCCESS,
                prefix = CardTextSpec.Text(R.string.card_sends_slot_of, number, max),
                hostName = bound.label,
                muted = false,
            )
        }

        else ->
            SendsToDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.MUTED,
                prefix = CardTextSpec.Text(R.string.card_sends_waiting),
                hostName = bound.label,
                muted = false,
            )
    }
}
