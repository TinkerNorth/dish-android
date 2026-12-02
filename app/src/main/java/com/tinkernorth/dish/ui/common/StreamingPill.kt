// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.os.Build
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.store.LeaveBehavior

// What this phone can do with a tile: float one at all (picture-in-picture, API 26, where the
// device has the feature), and float one by itself when Dish is left (API 31).
internal data class TileSupport(
    val canFloat: Boolean,
    val floatsOnLeave: Boolean,
)

internal fun tileSupportFor(
    sdkInt: Int,
    hasPictureInPicture: Boolean,
): TileSupport {
    val canFloat = hasPictureInPicture && sdkInt >= Build.VERSION_CODES.O
    return TileSupport(canFloat = canFloat, floatsOnLeave = canFloat && sdkInt >= Build.VERSION_CODES.S)
}

internal enum class StreamingHint { KEEP_APP_OPEN, TAP_TO_FLOAT, GO_HOME_TO_FLOAT, KEEPS_PLAYING, DIRECT_KEEPS_PLAYING }

// The docked streaming pill: what leaving Dish will do to the pads that play, in words that are
// true for this phone and this choice, and whether a tap on it floats the tile.
internal data class StreamingPill(
    val hint: StreamingHint,
    val offersTheTile: Boolean,
)

internal fun streamingPillFor(
    play: PlayState,
    tile: TileSupport,
): StreamingPill {
    val hasADirectPad = play.playingWithoutTheWindow.isNotEmpty()
    val offersTheTile = tile.canFloat && hasADirectPad
    val hint =
        when (play.leaveBehavior) {
            LeaveBehavior.PAUSE -> hintWhenLeavingPauses(offersTheTile)
            LeaveBehavior.TILE -> hintWhenLeavingFloats(offersTheTile, tile.floatsOnLeave)
            LeaveBehavior.BACKGROUND -> hintWhenLeavingKeepsPlaying(play, hasADirectPad)
        }
    return StreamingPill(hint, offersTheTile)
}

private fun hintWhenLeavingPauses(offersTheTile: Boolean): StreamingHint =
    if (offersTheTile) StreamingHint.TAP_TO_FLOAT else StreamingHint.KEEP_APP_OPEN

private fun hintWhenLeavingFloats(
    offersTheTile: Boolean,
    floatsOnLeave: Boolean,
): StreamingHint =
    when {
        !offersTheTile -> StreamingHint.KEEP_APP_OPEN
        floatsOnLeave -> StreamingHint.GO_HOME_TO_FLOAT
        else -> StreamingHint.TAP_TO_FLOAT
    }

private fun hintWhenLeavingKeepsPlaying(
    play: PlayState,
    hasADirectPad: Boolean,
): StreamingHint {
    val isEveryPadDirect = play.playingWithoutTheWindow.size == play.playing.size
    return when {
        !hasADirectPad -> StreamingHint.KEEP_APP_OPEN
        isEveryPadDirect -> StreamingHint.KEEPS_PLAYING
        else -> StreamingHint.DIRECT_KEEPS_PLAYING
    }
}

@StringRes
internal fun streamingHintTextFor(hint: StreamingHint): Int =
    when (hint) {
        StreamingHint.KEEP_APP_OPEN -> R.string.low_power_streaming_hint
        StreamingHint.TAP_TO_FLOAT -> R.string.low_power_hint_tap_to_float
        StreamingHint.GO_HOME_TO_FLOAT -> R.string.low_power_hint_go_home_to_float
        StreamingHint.KEEPS_PLAYING -> R.string.low_power_hint_keeps_playing
        StreamingHint.DIRECT_KEEPS_PLAYING -> R.string.low_power_hint_direct_keeps_playing
    }
