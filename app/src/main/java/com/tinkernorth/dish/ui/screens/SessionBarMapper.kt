// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.update.UpdateNoticeStatus
import com.tinkernorth.dish.ui.kit.DishSessionBarUi
import com.tinkernorth.dish.ui.kit.DishSessionEntryUi
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.update.PillLine
import com.tinkernorth.dish.ui.update.updatePillCopy

/**
 * Pure mapper for the docked live session bar (S0-S9, D-62, D-75).
 *
 * Shown whenever at least one controller is streaming OR a protocol v5+ Satellite session is live
 * with mouse control enabled (supporting slot-less Open mouse).
 */
fun mapSessionBar(
    connections: List<ConnectionSummary>,
    features: Map<String, HostFeatureSet>,
    micState: MicIndicatorState,
    playState: PlayState,
    strings: SessionBarStrings,
    canFloatTile: Boolean = false,
): DishSessionBarUi {
    val entries = buildSessionEntries(connections, features, strings)
    if (entries.isEmpty()) return DishSessionBarUi(visible = false)

    val totalPads = entries.sumOf(DishSessionEntryUi::padCount)
    val hasDirectPad = playState.playingWithoutTheWindow.isNotEmpty()
    val single = entries.singleOrNull()
    val summary =
        when {
            single != null && totalPads > 0 -> strings.streamingToSingle(single.pcName, single.padCount)
            single != null -> strings.connectedMouseReady(single.pcName)
            else -> strings.streamingToMultiple(entries.size, totalPads)
        }
    val detail = single?.detail ?: entries.joinToString(separator = " · ", transform = DishSessionEntryUi::pcName)
    return DishSessionBarUi(
        visible = true,
        summaryText = summary,
        detailText = detail,
        micLive = micState != MicIndicatorState.HIDDEN,
        micMuted = micState == MicIndicatorState.MUTED,
        canOpenMouse = entries.any(DishSessionEntryUi::canOpenMouse),
        canDim = playState.playing.isNotEmpty() || totalPads > 0,
        canFloatTile = canFloatTile && hasDirectPad,
        canKeepInBackground = hasDirectPad,
        entries = entries.toDishList(),
    )
}

private fun buildSessionEntries(
    connections: List<ConnectionSummary>,
    features: Map<String, HostFeatureSet>,
    strings: SessionBarStrings,
): List<DishSessionEntryUi> =
    connections.mapNotNull { conn ->
        val connected = conn.live == LinkState.Connected || conn.live == LinkState.Unstable
        if (!connected) return@mapNotNull null
        val feat = features[conn.id]
        val padCount = conn.registeredSlotIds.size
        val canMouse = canOpenSessionMouse(conn, feat, padCount)
        if (padCount == 0 && !canMouse) return@mapNotNull null
        val detail = if (padCount > 0) strings.padsCount(padCount) else strings.mouseReadyDetail
        DishSessionEntryUi(
            connectionId = conn.id,
            pcName = conn.label,
            padCount = padCount,
            detail = detail,
            canOpenMouse = canMouse,
        )
    }

private fun canOpenSessionMouse(
    conn: ConnectionSummary,
    feat: HostFeatureSet?,
    padCount: Int,
): Boolean {
    if (conn.kind != ConnectionKind.SATELLITE) return false
    if (conn.live != LinkState.Connected) return false
    val mouseEnabled = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
    if (!mouseEnabled) return false
    val version = feat?.protocolVersion ?: 0
    return version >= DISH_PROTOCOL_SESSION_POINTER || padCount > 0
}

internal fun sessionBarStringsFrom(context: Context): SessionBarStrings =
    SessionBarStrings(
        streamingToSingle = { pc, pads ->
            context.resources.getQuantityString(R.plurals.session_bar_streaming_single, pads, pc, pads)
        },
        streamingToMultiple = { pcs, pads ->
            context.resources.getQuantityString(R.plurals.session_bar_streaming_multi, pcs, pcs, pads)
        },
        connectedMouseReady = { pc -> context.getString(R.string.session_bar_mouse_ready_pc, pc) },
        padsCount = { count -> context.resources.getQuantityString(R.plurals.dish_n_pads, count, count) },
        mouseReadyDetail = context.getString(R.string.dish_open_mouse),
    )

internal fun mapUpdateChipUi(
    context: Context,
    supported: Boolean,
    status: UpdateNoticeStatus,
): DishUpdateChipUi? {
    if (!supported) return null
    val copy = updatePillCopy(status) ?: return null
    return DishUpdateChipUi(
        visible = true,
        headline = pillLineText(context, copy.headline),
        detail = pillLineText(context, copy.ask),
        dismissible = copy.dismissible,
        downloadUrl = copy.downloadUrl,
    )
}

private fun pillLineText(
    context: Context,
    line: PillLine,
): String =
    when (line) {
        is PillLine.Bare -> context.getString(line.res)
        is PillLine.WithVersion -> context.getString(line.res, line.version)
    }
