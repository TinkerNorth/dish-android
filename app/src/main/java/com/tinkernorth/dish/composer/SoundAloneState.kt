// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute

/**
 * State of a PC's sound taken alone on this device (without a picture here), driving the separate
 * sound notification and platform MediaSession (D-91).
 */
sealed interface SoundAloneState {
    data object Hidden : SoundAloneState

    data class Playing(
        val connectionId: String,
        val pcName: String,
    ) : SoundAloneState

    data class Paused(
        val connectionId: String,
        val pcName: String,
    ) : SoundAloneState
}

internal fun soundAloneStateAfter(
    current: SoundAloneState,
    screens: Map<String, PcScreen>,
    connections: List<ConnectionSummary>,
    ignoringStreamId: Long? = null,
): SoundAloneState {
    val labelById = connections.associate { it.id to it.label }
    val playingEntry =
        screens.entries.firstOrNull { (_, screen) ->
            val v = screen.viewing
            v != null && v.picture == null && v.sound && v.streamId != ignoringStreamId
        }
    if (playingEntry != null) {
        val id = playingEntry.key
        return SoundAloneState.Playing(id, labelById[id] ?: id)
    }
    val paused = current as? SoundAloneState.Paused ?: return SoundAloneState.Hidden
    val screen = screens[paused.connectionId]
    return if (canKeepPausedSound(screen)) {
        paused.copy(pcName = labelById[paused.connectionId] ?: paused.pcName)
    } else {
        SoundAloneState.Hidden
    }
}

// A paused control stays until the person dismisses it, another device takes the sound, this
// device starts showing the picture, or the PC can no longer give sound (grant refused, session
// lost, or the app closed). Sound taken alone with no Dish-launched app stays paused too.
internal fun canKeepPausedSound(screen: PcScreen?): Boolean {
    val state = screen?.takeIf { it.grant.granted && it.viewing?.picture == null }?.state ?: return false
    val reason = screen.ended?.reason
    val sessionOver =
        reason == EndReason.APP_EXITED ||
            reason == EndReason.CLOSED ||
            reason == EndReason.DISABLED_BY_HOST ||
            reason == EndReason.SHUTDOWN ||
            reason == EndReason.ADMIN_STOPPED
    val audio = state.audio
    val soundTakenElsewhere = audio.route != SoundRoute.OFF && audio.on != ScreenPlace.Nowhere && audio.on != ScreenPlace.Here
    return !sessionOver && !soundTakenElsewhere
}
