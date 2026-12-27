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
    private val closing = mutableSetOf<ScreenViewer>()

    @Volatile
    var held: HeldViewer? = null
        private set

    // Hands the surface to the held viewer. When attaching (on != null), posting to the mailbox is
    // non-blocking so it runs under the lock. When detaching (on == null), setSurface(null) waits
    // for PictureThread to let go of the Surface and therefore runs outside the lock so other
    // threads are never stalled behind MediaCodec teardown.
    fun show(on: Surface?) {
        val detachTargets: List<ScreenViewer> =
            synchronized(lock) {
                surface = on
                val current = held?.viewer
                if (on != null) {
                    current?.setSurface(on)
                    emptyList()
                } else {
                    val list = ArrayList<ScreenViewer>(closing.size + 1)
                    if (current != null) list.add(current)
                    list.addAll(closing)
                    list
                }
            }
        for (viewer in detachTargets) {
            viewer.setSurface(null)
        }
    }

    fun hold(fresh: ScreenViewer): HeldViewer =
        synchronized(lock) {
            fresh.setSurface(surface)
            HeldViewer(fresh).also { held = it }
        }

    fun note(change: (HeldViewer) -> HeldViewer) = synchronized(lock) { held = held?.let(change) }

    fun detachForClose(): ScreenViewer? =
        synchronized(lock) {
            val gone = held?.viewer
            held = null
            if (gone != null) closing += gone
            gone
        }

    fun finishClose(viewer: ScreenViewer) {
        try {
            viewer.close()
        } finally {
            synchronized(lock) { closing -= viewer }
        }
    }

    fun letGo() {
        val gone = detachForClose() ?: return
        finishClose(gone)
    }
}
