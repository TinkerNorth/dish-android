// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.widget

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.hostLabelOf
import com.tinkernorth.dish.composer.linkStreams
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER

enum class DishWidgetMode {
    STREAMING,
    READY,
    IDLE,
}

enum class DishWidgetSizeClass {
    COMPACT,
    WIDE,
}

data class DishWidgetState(
    val mode: DishWidgetMode = DishWidgetMode.IDLE,
    val hostName: String? = null,
    val padCount: Int = 0,
    val canOpenMouse: Boolean = false,
    val primaryConnectionId: String? = null,
    val mouseConnectionId: String? = null,
)

/**
 * Classifies widget width in dp into 2×1 compact vs 4×1 wide responsive layouts.
 */
fun widgetSizeClassFor(minWidthDp: Int): DishWidgetSizeClass =
    if (minWidthDp >= WIDGET_WIDE_MIN_WIDTH_DP) DishWidgetSizeClass.WIDE else DishWidgetSizeClass.COMPACT

/**
 * Pure mapper computing the Home Screen widget's status, primary host, active pad count, and
 * whether `Open mouse` is actionable right now.
 */
fun dishWidgetStateFor(
    playState: PlayState,
    bindings: Map<String, String>,
    connections: List<ConnectionSummary>,
    features: Map<String, HostFeatureSet>,
): DishWidgetState {
    val mouseHost =
        connections.firstOrNull { conn ->
            conn.kind == ConnectionKind.SATELLITE &&
                conn.live == LinkState.Connected &&
                widgetHostAllowsMouse(conn, features[conn.id])
        }
    if (playState.playing.isNotEmpty()) {
        val host = hostLabelOf(playState.playing, bindings, connections)
        val primaryId =
            playState.playing
                .minOrNull()
                ?.let(bindings::get)
                ?: mouseHost?.id
        return DishWidgetState(
            mode = DishWidgetMode.STREAMING,
            hostName = host,
            padCount = playState.playing.size,
            canOpenMouse = mouseHost != null,
            primaryConnectionId = primaryId,
            mouseConnectionId = mouseHost?.id,
        )
    }
    val readyHost = connections.firstOrNull { linkStreams(it.live) }
    if (readyHost != null) {
        return DishWidgetState(
            mode = DishWidgetMode.READY,
            hostName = readyHost.label,
            padCount = 0,
            canOpenMouse = mouseHost != null,
            primaryConnectionId = readyHost.id,
            mouseConnectionId = mouseHost?.id,
        )
    }
    return DishWidgetState(mode = DishWidgetMode.IDLE)
}

private fun widgetHostAllowsMouse(
    conn: ConnectionSummary,
    feat: HostFeatureSet?,
): Boolean {
    val enabled = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
    if (!enabled) return false
    val version = feat?.protocolVersion ?: 0
    return version >= DISH_PROTOCOL_SESSION_POINTER || conn.boundSlotIds.isNotEmpty()
}

const val WIDGET_WIDE_MIN_WIDTH_DP = 220
