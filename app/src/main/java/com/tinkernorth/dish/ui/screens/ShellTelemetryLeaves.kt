// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.StickDeadzones
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.PcSessionTelemetry
import com.tinkernorth.dish.ui.connections.PcStatusTelemetry
import com.tinkernorth.dish.ui.connections.remainingRetrySeconds
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMap
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishSlotMeter
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.kit.toDishMap
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ControllerBatteryTelemetry
import com.tinkernorth.dish.ui.main.ControllerRateTelemetry
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.RatesDisplay
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.controllerRatesDisplayFor
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.delay
import java.util.Locale

private const val RETRY_TICK_MS = 1_000L
private const val LEAF_SUMMARY_TRAVERSAL = 0f

@Immutable
internal data class SlotDetailStoreSnapshot(
    val deadzones: StickDeadzones,
    val globals: GlobalFeatureSettings,
    val motion: Boolean,
    val rumble: Boolean,
    val mic: Boolean,
    val speaker: Boolean,
    val trackpad: TrackpadPick?,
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
 * `O(visible)` input-rate and motion-rate leaf for a controller card. Idle and Bluetooth cards
 * render their static fact without subscribing to [MainViewModel.rateTelemetryFor].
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
            bound?.kind == ConnectionKind.BLUETOOTH -> RatesDisplay.Empty(R.string.card_value_not_available)
            currentRow.slot.isDisconnecting || !isSlotStreaming(bound, currentRow.slotAssignment) ->
                RatesDisplay.Empty(R.string.card_value_not_streaming)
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

/** `O(visible)` live RTT badge leaf for a PC card's status row. */
@Composable
internal fun PcStatusTelemetryLeaf(
    connectionId: String,
    connections: ConnectionsViewModel,
) {
    val flow = remember(connectionId, connections) { connections.pcStatusTelemetryFor(connectionId) }
    val status by flow.collectAsStateWithLifecycle(initialValue = PcStatusTelemetry())
    val latency = status.latencyText ?: return
    DishText(
        text = latency,
        style = DishType.monoDetail,
        color = DishTheme.colors.muted,
    )
}

/**
 * `O(visible)` live session occupancy, slot meter, and retry countdown leaf for a PC card.
 * Seeds initial values from [card] so frame 0 never jumps before the telemetry flow emits.
 */
@Composable
internal fun PcSessionTelemetryLeaf(
    card: DishPcCardUi,
    connections: ConnectionsViewModel,
) {
    val flow = remember(card.id, connections) { connections.pcSessionTelemetryFor(card.id) }
    val initial =
        remember(card.id, card.ownSlots, card.otherSlots, card.maxSlots, card.showSlotMeter) {
            PcSessionTelemetry(
                ownSlots = card.ownSlots,
                otherSlots = card.otherSlots,
                maxSlots = card.maxSlots,
                showSlotMeter = card.showSlotMeter,
            )
        }
    val telemetry by flow.collectAsStateWithLifecycle(initialValue = initial)
    val retryAtMs = telemetry.retryAtMs
    if (retryAtMs != null) {
        RetryCountdownFactRow(
            retryAtMs = retryAtMs,
            fallbackFact = card.sessionFact,
        )
    } else {
        val summary = telemetry.occupancySummary
        val fact = if (summary != null) card.sessionFact.copy(value = summary) else card.sessionFact
        DishCardFactRow(
            fact = fact,
            modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = LEAF_SUMMARY_TRAVERSAL },
        )
    }
    if (telemetry.showSlotMeter && telemetry.maxSlots > 0) {
        DishSlotMeter(
            ownSlots = telemetry.ownSlots,
            otherSlots = telemetry.otherSlots,
            maxSlots = telemetry.maxSlots,
            modifier = Modifier.padding(top = DishSpace.s3),
        )
    }
}

@Composable
private fun RetryCountdownFactRow(
    retryAtMs: Long,
    fallbackFact: DishFactRowUi,
) {
    var remainingSec by remember(retryAtMs) {
        mutableIntStateOf(remainingRetrySeconds(retryAtMs, System.currentTimeMillis()) ?: 0)
    }
    LaunchedEffect(retryAtMs) {
        while (true) {
            val next = remainingRetrySeconds(retryAtMs, System.currentTimeMillis()) ?: 0
            remainingSec = next
            if (next <= 0) break
            delay(RETRY_TICK_MS)
        }
    }
    val fact =
        if (remainingSec > 0) {
            fallbackFact.copy(
                value = pluralStringResource(R.plurals.dish_retrying_in_n_s_slots_held, remainingSec, remainingSec),
                tone = DishTone.WARNING,
            )
        } else {
            fallbackFact
        }
    DishCardFactRow(
        fact = fact,
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = LEAF_SUMMARY_TRAVERSAL },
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

/**
 * Collects the seven slot-scoped store projections plus [ControllerDetailViewModel.globalFeatures]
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
    val motionFlow = remember(slotId, detailViewModel) { detailViewModel.motionFor(slotId) }
    val motionInit = remember(slotId, detailViewModel) { detailViewModel.motionState.value[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED }
    val motion by motionFlow.collectAsStateWithLifecycle(initialValue = motionInit)
    val rumbleFlow = remember(slotId, detailViewModel) { detailViewModel.rumbleFor(slotId) }
    val rumbleInit = remember(slotId, detailViewModel) { detailViewModel.rumbleState.value[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED }
    val rumble by rumbleFlow.collectAsStateWithLifecycle(initialValue = rumbleInit)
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
    val remapsFlow = remember(slotId, detailViewModel) { detailViewModel.remapsFor(slotId) }
    val remapsInit = remember(slotId, detailViewModel) { detailViewModel.remapMap.value[slotId].orEmpty() }
    val remaps by remapsFlow.collectAsStateWithLifecycle(initialValue = remapsInit)
    return remember(deadzones, globals, motion, rumble, mic, speaker, trackpad, remaps) {
        SlotDetailStoreSnapshot(deadzones, globals, motion, rumble, mic, speaker, trackpad, remaps.toDishMap())
    }
}
