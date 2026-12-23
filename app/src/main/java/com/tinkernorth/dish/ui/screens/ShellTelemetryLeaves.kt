// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishMap
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.kit.toDishMap
import com.tinkernorth.dish.ui.main.BindingRatesDisplay
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerBatteryTelemetry
import com.tinkernorth.dish.ui.main.ControllerRateTelemetry
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.RatesDisplay
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.bindingRatesDisplayFor
import com.tinkernorth.dish.ui.main.controllerRatesDisplayFor
import com.tinkernorth.dish.ui.main.isBindingStreaming
import com.tinkernorth.dish.ui.main.isPathUnreadable
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishType
import java.util.Locale

private const val LEAF_SUMMARY_TRAVERSAL = 0f

@Immutable
internal data class SlotDetailStoreSnapshot(
    val deadzones: StickDeadzones,
    val globals: GlobalFeatureSettings,
    val motion: Boolean,
    val rumble: Boolean,
    val lightBar: Boolean,
    val mic: Boolean,
    val speaker: Boolean,
    val trackpad: TrackpadPick?,
    val padSkinOverride: GamepadSkin?,
    val padTitleBarShown: Boolean,
    val micPermissionGranted: Boolean,
    val remaps: DishMap<RemapButton, RemapButton>,
)

/**
 * `O(visible)` battery leaf for a physical controller card. Subscribes only while the card is
 * composed and never invalidates the parent list on battery ticks.
 */
@Composable
internal fun ControllerBatteryLeaf(
    slotId: String,
    row: ControllerRow?,
    main: MainViewModel,
) {
    val slot = row?.slot ?: return
    if (slot.inputType == SlotInputType.VIRTUAL || slot.isDisconnecting) return
    val flow = remember(slotId, main) { main.batteryTelemetryFor(slotId) }
    val telemetry by flow.collectAsStateWithLifecycle(initialValue = ControllerBatteryTelemetry())
    val battery = telemetry.battery ?: return
    val context = LocalContext.current
    val label = remember(context, battery) { formatBatteryUiBadge(context, battery) }
    val tone = if (battery.isLow) DishTone.WARNING else DishTone.MUTED
    DishText(
        text = label,
        style = DishType.monoDetail,
        color = tone.foreground(),
    )
}

/**
 * `O(visible)` live rate + host RTT leaf for a [DishBindingCard] (`500 Hz · 4 ms`, `Direct link`,
 * or `Paused`). Never subscribes to rate or RTT streams when paused or Bluetooth.
 */
@Composable
internal fun BindingRateLeaf(
    slotId: String,
    row: ControllerRow?,
    main: MainViewModel,
) {
    val currentRow = row ?: return
    val bound = currentRow.slot.boundStatus
    val context = LocalContext.current
    val rates =
        when {
            bound == null ||
                isPathUnreadable(currentRow.pathCard) ||
                currentRow.slot.isDisconnecting ||
                !isBindingStreaming(currentRow.slot, bound, currentRow.slotAssignment) ->
                BindingRatesDisplay.Paused
            bound.kind == ConnectionKind.BLUETOOTH -> BindingRatesDisplay.DirectLink
            else -> collectLiveBindingRates(slotId = slotId, row = currentRow, bound = bound, main = main)
        }
    val fact = remember(context, rates) { formatBindingRatesFact(context, rates) }
    DishCardFactRow(
        fact = fact,
        modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = LEAF_SUMMARY_TRAVERSAL },
    )
}

@Composable
private fun collectLiveBindingRates(
    slotId: String,
    row: ControllerRow,
    bound: ConnectionSummary,
    main: MainViewModel,
): BindingRatesDisplay {
    val rateFlow = remember(slotId, main) { main.rateTelemetryFor(slotId) }
    val rate by rateFlow.collectAsStateWithLifecycle(initialValue = ControllerRateTelemetry())
    val rttFlow = remember(bound.id, main) { main.hostRttFor(bound.id) }
    val rttMs by rttFlow.collectAsStateWithLifecycle(initialValue = null)
    val directHz =
        if (row.pathCard?.currentMode == InputPathMode.Direct) {
            val pollFlow = remember(slotId, main) { main.directPollRateFor(slotId) }
            pollFlow.collectAsStateWithLifecycle(initialValue = row.pathCard.directPollHz.takeIf { it > 0 }).value
        } else {
            row.pathCard?.directPollHz
        }
    return bindingRatesDisplayFor(
        row = row,
        bound = bound,
        inputRates = rate.inputRates,
        screenPeakHz = rate.screenPeakHz,
        directPollHz = directHz,
        rttMs = rttMs,
    )
}

/**
 * `O(visible)` input-rate and motion-rate leaf for live hardware telemetry. Idle and Bluetooth
 * states render their static fact without subscribing to [MainViewModel.rateTelemetryFor].
 */
@Composable
internal fun ControllerRateLeaf(
    slotId: String,
    row: ControllerRow?,
    main: MainViewModel,
) {
    val currentRow = row ?: return
    val context = LocalContext.current
    val bound = currentRow.slot.boundStatus
    val rates =
        when {
            bound?.kind == ConnectionKind.BLUETOOTH -> RatesDisplay.Empty(R.string.dish_direct_link)
            currentRow.slot.isDisconnecting || !isSlotStreaming(bound, currentRow.slotAssignment) ->
                RatesDisplay.Empty(R.string.dish_paused)
            else -> collectLiveControllerRates(slotId = slotId, row = currentRow, main = main)
        }
    val fact = remember(context, rates) { formatRatesFact(context, rates) }
    DishCardFactRow(
        fact = fact,
        modifier = Modifier.padding(top = DishSpace.rowGap).semantics { traversalIndex = LEAF_SUMMARY_TRAVERSAL },
    )
}

@Composable
private fun collectLiveControllerRates(
    slotId: String,
    row: ControllerRow,
    main: MainViewModel,
): RatesDisplay {
    val rateFlow = remember(slotId, main) { main.rateTelemetryFor(slotId) }
    val rate by rateFlow.collectAsStateWithLifecycle(initialValue = ControllerRateTelemetry())
    val directHz =
        if (row.pathCard?.currentMode == InputPathMode.Direct) {
            val pollFlow = remember(slotId, main) { main.directPollRateFor(slotId) }
            pollFlow.collectAsStateWithLifecycle(initialValue = row.pathCard.directPollHz.takeIf { it > 0 }).value
        } else {
            row.pathCard?.directPollHz
        }
    return controllerRatesDisplayFor(
        row = row,
        inputRates = rate.inputRates,
        screenPeakHz = rate.screenPeakHz,
        directPollHz = directHz,
    )
}

/** `O(visible)` live Direct-USB poll-rate chip leaf for controller detail's Input path card. */
@Composable
internal fun DirectPollRateLeaf(
    slotId: String,
    usbDirectEnabled: Boolean,
    directVerified: Boolean,
    fallbackPollHz: Int,
    binding: ConfigureBindingsViewModel,
) {
    val liveHz =
        if (usbDirectEnabled) {
            val flow = remember(slotId, binding) { binding.directPollRateFor(slotId) }
            flow.collectAsStateWithLifecycle(initialValue = fallbackPollHz.takeIf { it > 0 }).value ?: 0
        } else {
            0
        }
    val badge =
        when {
            usbDirectEnabled && liveHz > 0 -> String.format(Locale.ROOT, "~%d Hz", liveHz)
            directVerified -> stringResource(id = R.string.ml_type_auto_badge)
            else -> null
        }
    if (badge != null) {
        DishCapabilityChip(label = badge, tone = DishTone.PRIMARY)
    }
}

@Immutable
private data class SlotPerPadToggleSnapshot(
    val motion: Boolean,
    val rumble: Boolean,
    val lightBar: Boolean,
    val mic: Boolean,
    val speaker: Boolean,
    val trackpad: TrackpadPick?,
)

@Composable
private fun collectSlotPerPadToggles(
    slotId: String,
    detailViewModel: ControllerDetailViewModel,
): SlotPerPadToggleSnapshot {
    val motionFlow = remember(slotId, detailViewModel) { detailViewModel.motionFor(slotId) }
    val motionInit = remember(slotId, detailViewModel) { detailViewModel.motionState.value[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED }
    val motion by motionFlow.collectAsStateWithLifecycle(initialValue = motionInit)
    val rumbleFlow = remember(slotId, detailViewModel) { detailViewModel.rumbleFor(slotId) }
    val rumbleInit = remember(slotId, detailViewModel) { detailViewModel.rumbleState.value[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED }
    val rumble by rumbleFlow.collectAsStateWithLifecycle(initialValue = rumbleInit)
    val lightBarFlow = remember(slotId, detailViewModel) { detailViewModel.lightBarFor(slotId) }
    val lightBarInit =
        remember(slotId, detailViewModel) {
            detailViewModel.lightBarState.value[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED
        }
    val lightBar by lightBarFlow.collectAsStateWithLifecycle(initialValue = lightBarInit)
    val micFlow = remember(slotId, detailViewModel) { detailViewModel.micFor(slotId) }
    val micInit = remember(slotId, detailViewModel) { detailViewModel.micState.value[slotId] ?: MicEnabledStore.DEFAULT_ENABLED }
    val mic by micFlow.collectAsStateWithLifecycle(initialValue = micInit)
    val speakerFlow = remember(slotId, detailViewModel) { detailViewModel.speakerFor(slotId) }
    val speakerInit =
        remember(slotId, detailViewModel) {
            detailViewModel.speakerState.value[slotId] ?: SpeakerEnabledStore.DEFAULT_ENABLED
        }
    val speaker by speakerFlow.collectAsStateWithLifecycle(initialValue = speakerInit)
    val trackpadFlow = remember(slotId, detailViewModel) { detailViewModel.trackpadFor(slotId) }
    val trackpadInit = remember(slotId, detailViewModel) { detailViewModel.trackpadState.value[slotId] }
    val trackpad by trackpadFlow.collectAsStateWithLifecycle(initialValue = trackpadInit)
    return remember(motion, rumble, lightBar, mic, speaker, trackpad) {
        SlotPerPadToggleSnapshot(motion, rumble, lightBar, mic, speaker, trackpad)
    }
}

/**
 * Collects the slot-scoped store projections plus [ControllerDetailViewModel.globalFeatures]
 * so editing another controller's deadzone, remap, or toggle never recomposes this detail pane.
 */
@Composable
internal fun collectSlotDetailStoreSnapshot(
    slotId: String,
    detailViewModel: ControllerDetailViewModel,
): SlotDetailStoreSnapshot {
    val dzFlow = remember(slotId, detailViewModel) { detailViewModel.deadzoneFor(slotId) }
    val dzInit = remember(slotId, detailViewModel) { detailViewModel.deadzoneMap.value[slotId] ?: StickDeadzones() }
    val deadzones by dzFlow.collectAsStateWithLifecycle(initialValue = dzInit)
    val globals by detailViewModel.globalFeatures.collectAsStateWithLifecycle()
    val toggles = collectSlotPerPadToggles(slotId, detailViewModel)
    val padSkinOverride by detailViewModel.padSkinOverride.collectAsStateWithLifecycle()
    val padTitleBarShown by detailViewModel.padTitleBarShown.collectAsStateWithLifecycle()
    val micPermissionGranted by detailViewModel.micPermissionGranted.collectAsStateWithLifecycle()
    val remapsFlow = remember(slotId, detailViewModel) { detailViewModel.remapsFor(slotId) }
    val remapsInit = remember(slotId, detailViewModel) { detailViewModel.remapMap.value[slotId].orEmpty() }
    val remaps by remapsFlow.collectAsStateWithLifecycle(initialValue = remapsInit)
    return remember(deadzones, globals, toggles, padSkinOverride, padTitleBarShown, micPermissionGranted, remaps) {
        SlotDetailStoreSnapshot(
            deadzones = deadzones,
            globals = globals,
            motion = toggles.motion,
            rumble = toggles.rumble,
            lightBar = toggles.lightBar,
            mic = toggles.mic,
            speaker = toggles.speaker,
            trackpad = toggles.trackpad,
            padSkinOverride = padSkinOverride,
            padTitleBarShown = padTitleBarShown,
            micPermissionGranted = micPermissionGranted,
            remaps = remaps.toDishMap(),
        )
    }
}
