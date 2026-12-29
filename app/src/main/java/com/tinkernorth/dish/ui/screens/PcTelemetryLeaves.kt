// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.PcLiveDetailTelemetry
import com.tinkernorth.dish.ui.connections.PcSessionTelemetry
import com.tinkernorth.dish.ui.connections.PcStatusTelemetry
import com.tinkernorth.dish.ui.connections.remainingRetrySeconds
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishSlotMeter
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.delay
import java.util.Locale

private const val PC_RETRY_TICK_MS = 1_000L
private const val PC_LIVE_PICTURE_TICK_MS = 1_000L
private const val PC_LEAF_SUMMARY_TRAVERSAL = 0f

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
            modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = PC_LEAF_SUMMARY_TRAVERSAL },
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
            delay(PC_RETRY_TICK_MS)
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
        modifier = Modifier.padding(top = DishSpace.s4).semantics { traversalIndex = PC_LEAF_SUMMARY_TRAVERSAL },
    )
}

/**
 * `O(visible)` compact live connection telemetry card for [PcDetailScreen] showing RTT, protocol
 * version, backend status, and active slot counters without invalidating parent detail state.
 */
@Composable
internal fun PcLiveTelemetryCardLeaf(
    connectionId: String,
    connections: ConnectionsViewModel,
) {
    val flow = remember(connectionId, connections) { connections.pcDetailTelemetryFor(connectionId) }
    val telemetry by flow.collectAsStateWithLifecycle(initialValue = PcLiveDetailTelemetry())
    if (!telemetry.isLive) return
    val rttLabel = stringResource(id = R.string.pc_detail_telemetry_rtt)
    val protoLabel = stringResource(id = R.string.pc_detail_telemetry_protocol)
    val backendLabel = stringResource(id = R.string.pc_detail_telemetry_backend)
    val slotsLabel = stringResource(id = R.string.pc_detail_telemetry_slots)
    val backendText =
        telemetry.backendAvailable?.let { ok ->
            stringResource(id = if (ok) R.string.pc_detail_telemetry_backend_ok else R.string.pc_detail_telemetry_backend_unavailable)
        }
    val totalSlots = telemetry.ownSlots + telemetry.otherSlots
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.pc_detail_telemetry_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Column(verticalArrangement = Arrangement.spacedBy(DishSpace.rowGap)) {
            telemetry.rttMs?.let { rtt ->
                DishCardFactRow(
                    fact = DishFactRowUi(label = rttLabel, value = String.format(Locale.ROOT, "%d ms", rtt)),
                )
            }
            telemetry.protocolVersion?.let { ver ->
                DishCardFactRow(
                    fact =
                        DishFactRowUi(
                            label = protoLabel,
                            value = stringResource(id = R.string.pc_detail_telemetry_protocol_v, ver),
                        ),
                )
            }
            if (backendText != null) {
                DishCardFactRow(
                    fact =
                        DishFactRowUi(
                            label = backendLabel,
                            value = backendText,
                            tone = if (telemetry.backendAvailable == true) DishTone.ON_SURFACE else DishTone.WARNING,
                        ),
                )
            }
            if (telemetry.maxSlots > 0) {
                DishCardFactRow(
                    fact =
                        DishFactRowUi(
                            label = slotsLabel,
                            value = stringResource(id = R.string.dish_n_of_n, totalSlots, telemetry.maxSlots),
                        ),
                )
            }
        }
    }
}

/**
 * Isolated 1 Hz leaf composable rendering the live picture figures (`1920 × 1080 · 60 fps · 14 ms`)
 * inside [PcDetailScreen] without recomposing the parent screen or app rows while streaming.
 */
@Composable
internal fun PcDetailLivePictureLeaf(
    connectionId: String,
    activeHere: Boolean,
    streamVideo: StreamVideo?,
    viewerStatusProvider: () -> ViewerStatus?,
) {
    if (!activeHere || streamVideo == null) return
    var status by remember(connectionId, activeHere) { mutableStateOf(viewerStatusProvider()) }
    LaunchedEffect(connectionId, activeHere) {
        while (true) {
            status = viewerStatusProvider()
            delay(PC_LIVE_PICTURE_TICK_MS)
        }
    }
    val figures = resolvePictureFigures(streamVideo, status) ?: return
    Spacer(modifier = Modifier.height(DishSpace.s6))
    PictureSubsection(figures = figures)
}
