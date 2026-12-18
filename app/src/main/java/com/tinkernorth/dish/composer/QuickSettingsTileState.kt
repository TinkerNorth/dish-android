// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.audio.MicIndicatorState

enum class StreamTilePhase {
    STREAMING,
    READY,
    IDLE,
}

data class StreamTileModel(
    val phase: StreamTilePhase,
    val hostName: String? = null,
    val padCount: Int = 0,
)

enum class MicTilePhase {
    LIVE,
    MUTED,
    UNAVAILABLE,
}

data class MicTileModel(
    val phase: MicTilePhase,
)

/**
 * Pure mapper for the Dish streaming Quick Settings tile.
 */
fun streamTileModelFor(
    playState: PlayState,
    bindings: Map<String, String>,
    connections: List<ConnectionSummary>,
): StreamTileModel {
    if (playState.playing.isNotEmpty()) {
        val host = hostLabelOf(playState.playing, bindings, connections)
        return StreamTileModel(
            phase = StreamTilePhase.STREAMING,
            hostName = host,
            padCount = playState.playing.size,
        )
    }
    val connectedHost =
        connections
            .firstOrNull { linkStreams(it.live) }
            ?.label
    if (connectedHost != null) {
        return StreamTileModel(
            phase = StreamTilePhase.READY,
            hostName = connectedHost,
            padCount = 0,
        )
    }
    return StreamTileModel(phase = StreamTilePhase.IDLE)
}

/**
 * Pure mapper for the Dish microphone mute Quick Settings tile.
 */
fun micTileModelFor(micState: MicIndicatorState): MicTileModel =
    when (micState) {
        MicIndicatorState.LIVE -> MicTileModel(MicTilePhase.LIVE)
        MicIndicatorState.MUTED -> MicTileModel(MicTilePhase.MUTED)
        MicIndicatorState.HIDDEN -> MicTileModel(MicTilePhase.UNAVAILABLE)
    }
