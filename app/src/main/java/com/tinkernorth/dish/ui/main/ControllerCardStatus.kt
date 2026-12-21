// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.usb.DirectClaimFailure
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

internal fun isPathUnreadable(path: PathCard?): Boolean {
    if (path == null) return false
    val fatalFailure = path.failure != null && path.failure != DirectClaimFailure.PermissionDenied
    return fatalFailure || path.needsReplug || path.restoreStuck
}

/**
 * Hardware-only status for [DishControllerCard] (D-88, `contracts/controller-card.json`):
 * strictly reports hardware readiness & path health (ZERO streaming/waiting/checking status).
 */
internal fun controllerStatusDisplay(row: ControllerRow): ControllerStatusDisplay {
    val slot = row.slot
    val path = row.pathCard
    return when {
        isPathUnreadable(path) ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.CROSS,
                tone = StatusTone.ERROR,
                text = CardTextSpec.Text(R.string.dish_not_responding),
                banded = true,
            )

        else ->
            directPathHardwareStatus(path)
                ?: if (slot.isDisconnecting) {
                    ControllerStatusDisplay(
                        mark = StatusMarkKind.RING,
                        tone = StatusTone.MUTED,
                        text = CardTextSpec.Text(R.string.dish_not_connected),
                        banded = false,
                    )
                } else {
                    ControllerStatusDisplay(
                        mark = StatusMarkKind.RING,
                        tone = StatusTone.PRIMARY,
                        text = CardTextSpec.Text(R.string.dish_connected),
                        banded = false,
                    )
                }
    }
}

private fun directPathHardwareStatus(path: PathCard?): ControllerStatusDisplay? {
    path ?: return null
    val directNeeded = directNeededFeatures(path)
    val directOptional =
        path.directAvailable &&
            path.recognized &&
            path.currentMode != InputPathMode.Direct &&
            directNeeded.isEmpty()
    return when {
        path.failure == DirectClaimFailure.PermissionDenied ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = CardTextSpec.Text(R.string.dish_needs_direct),
                banded = true,
                fix = ControllerFixDisplay(R.string.dish_allow, ControllerFixTarget.USE_DIRECT),
            )

        directNeeded.isNotEmpty() ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = CardTextSpec.Text(R.string.dish_needs_direct),
                banded = true,
                fix = ControllerFixDisplay(R.string.dish_switch, ControllerFixTarget.USE_DIRECT),
            )

        path.currentMode == InputPathMode.Direct && path.risk == PathRisk.GuessedLayout ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.TRIANGLE,
                tone = StatusTone.WARNING,
                text = CardTextSpec.Text(R.string.dish_layout_guessed),
                banded = true,
            )

        directOptional ->
            ControllerStatusDisplay(
                mark = StatusMarkKind.RING,
                tone = StatusTone.PRIMARY,
                text = CardTextSpec.Text(R.string.dish_direct_available),
                banded = false,
                fix = ControllerFixDisplay(R.string.dish_switch, ControllerFixTarget.USE_DIRECT),
            )

        else -> null
    }
}

internal fun directNeededFeatureEnums(path: PathCard?): Set<Feature> {
    if (path == null) return emptySet()
    val canSwitchToDirect = path.directAvailable && path.recognized
    val alreadyDirect = path.currentMode == InputPathMode.Direct
    if (!canSwitchToDirect || alreadyDirect) return emptySet()
    return buildSet {
        if (path.suggestDirectForTouch) add(Feature.TOUCHPAD)
        if (!path.standard.motion && path.direct.motion) add(Feature.MOTION)
        if (!path.standard.rumble && path.direct.rumble) add(Feature.RUMBLE)
    }
}

/**
 * Features unlocked by switching to USB Direct that are actually supported by BOTH the selected
 * emulated controller type (`typeOk`) and the destination host (`hostOk`).
 */
internal fun directUnlockedFeaturesForTarget(
    path: PathCard?,
    caps: SlotCapabilities,
): Set<Feature> {
    val fromPath = directNeededFeatureEnums(path)
    val blockedByTransport =
        caps.controller.features.filterTo(mutableSetOf()) { feature ->
            feature !in caps.transport
        }
    return (fromPath + blockedByTransport).filterTo(mutableSetOf()) { feature ->
        caps.typeOk(feature) && feature in caps.host
    }
}

internal fun directNeededFeatures(path: PathCard?): List<Int> {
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

internal data class ControllerCapabilityGlyphSpec(
    val feature: Feature,
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val labelRes: Int,
)

/**
 * Canonical 7-feature hardware capability glyph list (D-66 / D-88): filtered to real
 * OS-reachable hardware capabilities on this controller's transport (never Microphone or Speaker
 * over Bluetooth).
 */
internal fun controllerSupportedGlyphs(row: ControllerRow): List<ControllerCapabilityGlyphSpec> {
    val controllerCaps = row.motionCap.controller
    val isBluetoothPhysical =
        row.slot.inputType == SlotInputType.PHYSICAL &&
            row.pathCard?.transport != Transport.Usb
    return CANONICAL_SUPPORTS_GLYPHS.filter { spec ->
        val disallowedAudio = isBluetoothPhysical && (spec.feature == Feature.MIC || spec.feature == Feature.SPEAKER)
        !disallowedAudio && spec.feature in controllerCaps
    }
}

/**
 * V-14 finite-first Binding summary fact for [DishControllerCard]:
 * `Not bound` (muted), `Streaming · <Destination>` (success dot), `Checking… · <Destination>`, or
 * `Waiting · <Destination>`.
 */
internal fun controllerBindingFactDisplay(row: ControllerRow): ControllerBindingFactDisplay {
    val slot = row.slot
    val bound =
        slot.boundStatus ?: return ControllerBindingFactDisplay(
            mark = null,
            markTone = StatusTone.MUTED,
            textTone = StatusTone.MUTED,
            prefixRes = R.string.dish_not_bound,
            hostName = null,
            muted = true,
        )
    val assignment = row.slotAssignment
    val awaitingReg = bound.live == LinkState.Connected && assignment != null && !assignment.registered
    return when {
        !slot.isDisconnecting && isSlotStreaming(bound, assignment) ->
            ControllerBindingFactDisplay(
                mark = StatusMarkKind.DOT,
                markTone = StatusTone.SUCCESS,
                textTone = StatusTone.MUTED,
                prefixRes = R.string.dish_streaming,
                hostName = bound.label,
                muted = false,
            )

        bound.live == LinkState.Connecting || awaitingReg ->
            ControllerBindingFactDisplay(
                mark = StatusMarkKind.SPINNER,
                markTone = StatusTone.PRIMARY,
                textTone = StatusTone.MUTED,
                prefixRes = R.string.dish_checking,
                hostName = bound.label,
                muted = true,
            )

        else ->
            ControllerBindingFactDisplay(
                mark = StatusMarkKind.RING,
                markTone = StatusTone.MUTED,
                textTone = StatusTone.MUTED,
                prefixRes = R.string.dish_waiting,
                hostName = bound.label,
                muted = true,
            )
    }
}

private val CANONICAL_SUPPORTS_GLYPHS =
    listOf(
        ControllerCapabilityGlyphSpec(Feature.MOTION, R.drawable.ic_motion, R.string.dish_motion),
        ControllerCapabilityGlyphSpec(Feature.TOUCHPAD, R.drawable.ic_touchpad, R.string.dish_touchpad),
        ControllerCapabilityGlyphSpec(Feature.RUMBLE, R.drawable.ic_rumble, R.string.dish_rumble),
        ControllerCapabilityGlyphSpec(Feature.TRIGGER_EFFECTS, R.drawable.ic_trigger_effects, R.string.dish_adaptive_triggers),
        ControllerCapabilityGlyphSpec(Feature.LIGHTBAR, R.drawable.ic_lightbar, R.string.dish_light_bar),
        ControllerCapabilityGlyphSpec(Feature.MIC, R.drawable.ic_mic, R.string.dish_microphone),
        ControllerCapabilityGlyphSpec(Feature.SPEAKER, R.drawable.ic_speaker, R.string.dish_speaker),
    )
