// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.system

import android.service.quicksettings.Tile
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.MicTileModel
import com.tinkernorth.dish.composer.MicTilePhase
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.StreamTileModel
import com.tinkernorth.dish.composer.StreamTilePhase
import com.tinkernorth.dish.composer.streamTileModelFor

internal sealed interface QsTileSubtitle {
    data class Resource(
        @param:StringRes val resId: Int,
    ) : QsTileSubtitle

    data class Literal(
        val text: String,
    ) : QsTileSubtitle

    data class StreamingPlurals(
        val hostName: String,
        val padCount: Int,
    ) : QsTileSubtitle
}

internal data class QsTileVisualSpec(
    val tileState: Int,
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val labelRes: Int,
    val subtitle: QsTileSubtitle,
)

internal sealed interface QsStreamTileClickAction {
    data class StopStreaming(
        val optimistic: StreamTileModel,
    ) : QsStreamTileClickAction

    data class OpenDeepLink(
        val uri: String,
    ) : QsStreamTileClickAction
}

internal sealed interface QsMicTileClickAction {
    data class ToggleMic(
        val optimistic: MicTileModel,
        val requiresUnlock: Boolean,
    ) : QsMicTileClickAction

    data class OpenDeepLink(
        val uri: String,
    ) : QsMicTileClickAction
}

internal fun mapStreamTileVisual(model: StreamTileModel): QsTileVisualSpec {
    val state =
        when (model.phase) {
            StreamTilePhase.STREAMING -> Tile.STATE_ACTIVE
            StreamTilePhase.READY, StreamTilePhase.IDLE -> Tile.STATE_INACTIVE
        }
    val subtitle =
        when (model.phase) {
            StreamTilePhase.STREAMING ->
                model.hostName?.let { host -> QsTileSubtitle.StreamingPlurals(host, model.padCount) }
                    ?: QsTileSubtitle.Resource(R.string.dish_streaming)
            StreamTilePhase.READY ->
                model.hostName?.let(QsTileSubtitle::Literal) ?: QsTileSubtitle.Resource(R.string.dish_ready)
            StreamTilePhase.IDLE -> QsTileSubtitle.Resource(R.string.qs_tile_idle_subtitle)
        }
    return QsTileVisualSpec(
        tileState = state,
        iconRes = R.drawable.ic_dish_connected,
        labelRes = R.string.qs_tile_stream_label,
        subtitle = subtitle,
    )
}

internal fun mapMicTileVisual(model: MicTileModel): QsTileVisualSpec {
    val iconRes = if (model.phase == MicTilePhase.LIVE) R.drawable.ic_mic else R.drawable.ic_mic_off
    val state =
        when (model.phase) {
            MicTilePhase.LIVE -> Tile.STATE_ACTIVE
            MicTilePhase.MUTED -> Tile.STATE_INACTIVE
            MicTilePhase.UNAVAILABLE -> Tile.STATE_UNAVAILABLE
        }
    val subtitle =
        when (model.phase) {
            MicTilePhase.LIVE -> QsTileSubtitle.Resource(R.string.session_bar_mic_live)
            MicTilePhase.MUTED -> QsTileSubtitle.Resource(R.string.qs_tile_mic_muted)
            MicTilePhase.UNAVAILABLE -> QsTileSubtitle.Resource(R.string.qs_tile_mic_unavailable)
        }
    return QsTileVisualSpec(
        tileState = state,
        iconRes = iconRes,
        labelRes = R.string.qs_tile_mic_label,
        subtitle = subtitle,
    )
}

internal fun resolveStreamTileClick(
    model: StreamTileModel,
    bindings: Map<String, String>,
    connections: List<ConnectionSummary>,
): QsStreamTileClickAction =
    if (model.phase == StreamTilePhase.STREAMING) {
        QsStreamTileClickAction.StopStreaming(
            optimistic = streamTileModelFor(playState = PlayState(), bindings = bindings, connections = connections),
        )
    } else {
        QsStreamTileClickAction.OpenDeepLink("dish://home")
    }

internal fun resolveMicTileClick(
    model: MicTileModel,
    isLocked: Boolean,
): QsMicTileClickAction =
    when (model.phase) {
        MicTilePhase.LIVE -> QsMicTileClickAction.ToggleMic(optimistic = optimisticMicModelAfterToggle(model), requiresUnlock = false)
        MicTilePhase.MUTED -> QsMicTileClickAction.ToggleMic(optimistic = optimisticMicModelAfterToggle(model), requiresUnlock = isLocked)
        MicTilePhase.UNAVAILABLE -> QsMicTileClickAction.OpenDeepLink("dish://controllers")
    }
