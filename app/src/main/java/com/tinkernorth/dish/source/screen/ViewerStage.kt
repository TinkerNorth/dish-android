// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.VideoCodec

/** The viewer this device holds for a PC, and what it has been through. */
internal data class HeldViewer(
    val viewer: ScreenViewer,
    val open: ScreenStream? = null,
    // Every stream it was ever told to open. Another viewer starts afresh.
    val opened: Set<Long> = emptySet(),
    // The codecs whose decoder showed nothing, whichever way it was started.
    val spent: Set<VideoCodec> = emptySet(),
)

/**
 * The one owner of a PC's surface and of the viewer that draws on it. Every change to either passes
 * through here in order, so a viewer never holds a surface that was taken away, and one that comes
 * before there is a viewer, or a session, waits for it. The lock is on this control path alone: no
 * datagram, frame or sound passes it.
 */
internal class ViewerStage {
    private val lock = Any()
    private var surface: Surface? = null

    @Volatile
    var held: HeldViewer? = null
        private set

    // Hands the surface to the held viewer without blocking behind a viewer that is already closing.
    fun show(on: Surface?) =
        synchronized(lock) {
            surface = on
            held?.viewer?.setSurface(on) ?: Unit
        }

    fun hold(fresh: ScreenViewer): HeldViewer =
        synchronized(lock) {
            fresh.setSurface(surface)
            HeldViewer(fresh).also { held = it }
        }

    fun note(change: (HeldViewer) -> HeldViewer) = synchronized(lock) { held = held?.let(change) }

    fun letGo() {
        val gone =
            synchronized(lock) {
                held.also { held = null }
            }
        gone?.viewer?.close()
    }
}
