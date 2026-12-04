// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

// What the dim shows under its clock: the tile's words, and for its first moments how to wake it
// and, while a pad streams, that Dish has to stay open.
internal data class LowPowerFace(
    val tile: TilePaint,
    val showsTapToWake: Boolean,
    val saysDishMustStayOpen: Boolean,
)

internal fun lowPowerFaceFor(
    tile: TilePaint,
    hintsShown: Boolean,
): LowPowerFace {
    val isStreaming = tile.face.status == TileStatus.PLAYING
    return LowPowerFace(
        tile = tile,
        showsTapToWake = hintsShown,
        saysDishMustStayOpen = hintsShown && isStreaming,
    )
}

internal fun hintsShownFor(durationMs: Long): Flow<Boolean> =
    flow {
        emit(true)
        delay(durationMs)
        emit(false)
    }
