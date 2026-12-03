// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.TileSupport

internal enum class StreamingHint { KEEP_APP_OPEN, LEAVING_PAUSES, GO_HOME_TO_FLOAT, KEEPS_PLAYING, DIRECT_KEEPS_PLAYING }

// The docked streaming pill: what going home will do to the pads that play, in words that are true
// for this phone and this choice, and the two ways it offers to leave a Direct pad playing: the
// tile, where this phone has one, and the background.
internal data class StreamingPill(
    val hint: StreamingHint,
    val offersTheTile: Boolean,
    val offersBackground: Boolean,
)

internal fun streamingPillFor(
    play: PlayState,
    tile: TileSupport,
): StreamingPill {
    val hasADirectPad = play.playingWithoutTheWindow.isNotEmpty()
    val offersTheTile = tile.canFloat && hasADirectPad
    val hint = if (hasADirectPad) hintWithADirectPad(play, tile) else StreamingHint.KEEP_APP_OPEN
    return StreamingPill(hint, offersTheTile, offersBackground = hasADirectPad)
}

private fun hintWithADirectPad(
    play: PlayState,
    tile: TileSupport,
): StreamingHint =
    when (play.leaveBehavior) {
        LeaveBehavior.PAUSE -> StreamingHint.LEAVING_PAUSES
        LeaveBehavior.TILE -> if (tile.floatsOnLeave) StreamingHint.GO_HOME_TO_FLOAT else StreamingHint.LEAVING_PAUSES
        LeaveBehavior.BACKGROUND -> hintWhenLeavingKeepsPlaying(play)
    }

private fun hintWhenLeavingKeepsPlaying(play: PlayState): StreamingHint {
    val isEveryPadDirect = play.playingWithoutTheWindow.size == play.playing.size
    return if (isEveryPadDirect) StreamingHint.KEEPS_PLAYING else StreamingHint.DIRECT_KEEPS_PLAYING
}

@StringRes
internal fun streamingHintTextFor(hint: StreamingHint): Int =
    when (hint) {
        StreamingHint.KEEP_APP_OPEN -> R.string.low_power_streaming_hint
        StreamingHint.LEAVING_PAUSES -> R.string.low_power_hint_leaving_pauses
        StreamingHint.GO_HOME_TO_FLOAT -> R.string.low_power_hint_go_home_to_float
        StreamingHint.KEEPS_PLAYING -> R.string.low_power_hint_keeps_playing
        StreamingHint.DIRECT_KEEPS_PLAYING -> R.string.low_power_hint_direct_keeps_playing
    }
