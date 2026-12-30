// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.lowpower.LowPowerManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

// What the dim shows under its clock: the tile's words, for its first moments how to wake it, and,
// for as long as it lasts, what leaving Dish would cost the pads that play.
internal data class LowPowerFace(
    val tile: TilePaint,
    val showsTapToWake: Boolean,
    val note: LowPowerNote?,
)

// A pad that needs Dish in front pauses once Dish is left. A Direct pad plays on, though it may
// stream less steadily in the background than with Dish in front.
internal enum class LowPowerNote { KEEP_DISH_OPEN, BEST_LEFT_DIMMED }

internal fun lowPowerFaceFor(
    tile: TilePaint,
    play: PlayState,
    hintsShown: Boolean,
): LowPowerFace = LowPowerFace(tile = tile, showsTapToWake = hintsShown, note = lowPowerNoteFor(play))

internal fun lowPowerNoteFor(play: PlayState): LowPowerNote? {
    val leavingWouldPauseAPad = play.playingThroughTheWindow.isNotEmpty()
    val aPadCouldPlayOnInTheBackground = play.playingWithoutTheWindow.isNotEmpty()
    return when {
        leavingWouldPauseAPad -> LowPowerNote.KEEP_DISH_OPEN
        aPadCouldPlayOnInTheBackground -> LowPowerNote.BEST_LEFT_DIMMED
        else -> null
    }
}

@StringRes
internal fun lowPowerNoteTextFor(note: LowPowerNote): Int =
    when (note) {
        LowPowerNote.KEEP_DISH_OPEN -> R.string.low_power_dim_body
        LowPowerNote.BEST_LEFT_DIMMED -> R.string.low_power_dim_best_dimmed
    }

// What the chip docked on every screen shows: the seconds until the dim, the streaming pill, or nothing.
internal data class ChipFace(
    val secondsUntilDim: Int?,
    val showsPill: Boolean,
)

internal fun chipFaceFor(chrome: LowPowerManager.ChromeState): ChipFace {
    val countsDown = chrome.phase == LowPowerManager.State.COUNTDOWN
    return ChipFace(secondsUntilDim = if (countsDown) chrome.countdownSeconds else null, showsPill = chrome.showStreamingHint)
}

internal fun hintsShownFor(durationMs: Long): Flow<Boolean> =
    flow {
        emit(true)
        delay(durationMs)
        emit(false)
    }
