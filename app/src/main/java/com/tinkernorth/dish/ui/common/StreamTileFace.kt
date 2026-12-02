// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.store.LeaveBehavior

internal enum class TileStatus { PLAYING, WAITING_FOR_THE_LINK, NOTHING_TO_PLAY }

// What the picture-in-picture tile says: a status light, not a shrunk screen. Android delivers no
// touch into a tile, so nothing here is a control.
internal data class TileFace(
    val status: TileStatus,
    val playing: Int,
    val host: String?,
    val paused: Int,
)

internal fun tileFaceFor(
    play: PlayState,
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
): TileFace {
    val status = tileStatusFor(play)
    return TileFace(
        status = status,
        playing = play.playing.size,
        host = hostLabelOf(slotsNamedBy(status, play), bindings, summaries),
        paused = play.waitingForTheWindow.size,
    )
}

private fun tileStatusFor(play: PlayState): TileStatus =
    when {
        play.playing.isNotEmpty() -> TileStatus.PLAYING
        play.waitingForTheLink.isNotEmpty() -> TileStatus.WAITING_FOR_THE_LINK
        else -> TileStatus.NOTHING_TO_PLAY
    }

private fun slotsNamedBy(
    status: TileStatus,
    play: PlayState,
): Set<String> =
    when (status) {
        TileStatus.PLAYING -> play.playing
        TileStatus.WAITING_FOR_THE_LINK -> play.waitingForTheLink
        TileStatus.NOTHING_TO_PLAY -> emptySet()
    }

// One host is named: the lowest slot's, so the name does not jump between two hosts.
private fun hostLabelOf(
    slots: Set<String>,
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
): String? {
    val slot = slots.minOrNull() ?: return null
    val connectionId = bindings[slot] ?: return null
    return summaries.firstOrNull { it.id == connectionId }?.label
}

internal data class TileStatusPaint(
    @param:StringRes val labelRes: Int,
    @param:ColorRes val dotColorRes: Int,
)

internal fun tileStatusPaintFor(status: TileStatus): TileStatusPaint =
    when (status) {
        TileStatus.PLAYING -> TileStatusPaint(R.string.tile_streaming, R.color.colorSuccess)
        TileStatus.WAITING_FOR_THE_LINK -> TileStatusPaint(R.string.tile_waiting_for_the_link, R.color.colorWarning)
        TileStatus.NOTHING_TO_PLAY -> TileStatusPaint(R.string.tile_nothing_to_stream, R.color.colorMuted)
    }

internal enum class TileAction { MUTE_MIC, UNMUTE_MIC, STOP }

// What Android is told about the tile: whether leaving Dish floats it, and the buttons its menu
// carries besides Android's own full-screen and close.
internal data class TilePlan(
    val floatsOnLeave: Boolean,
    val actions: List<TileAction>,
)

internal fun tilePlanFor(
    play: PlayState,
    mic: MicIndicatorState,
): TilePlan {
    val isTheChoice = play.leaveBehavior == LeaveBehavior.TILE
    val hasAPadToKeepPlaying = play.playingWithoutTheWindow.isNotEmpty()
    return TilePlan(
        floatsOnLeave = isTheChoice && hasAPadToKeepPlaying,
        actions = micActionsFor(mic) + TileAction.STOP,
    )
}

private fun micActionsFor(mic: MicIndicatorState): List<TileAction> =
    when (mic) {
        MicIndicatorState.HIDDEN -> emptyList()
        MicIndicatorState.LIVE -> listOf(TileAction.MUTE_MIC)
        MicIndicatorState.MUTED -> listOf(TileAction.UNMUTE_MIC)
    }

// The tile's proof of life: a slot whose sent count rose between two looks.
internal fun hasSentInputSince(
    before: Map<String, Long>,
    now: Map<String, Long>,
): Boolean = now.any { (slot, count) -> before[slot]?.let { count > it } == true }
