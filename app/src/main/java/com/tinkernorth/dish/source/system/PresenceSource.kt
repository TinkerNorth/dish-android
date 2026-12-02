// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

// Where Dish is: a screen of its own in front, shrunk to a picture-in-picture tile, or nowhere a
// person can see it. A tile is visible but never holds input focus.
enum class DishPresence { ON_SCREEN, TILE, OFF_SCREEN }

internal fun presenceOf(
    visible: Boolean,
    tile: Boolean,
): DishPresence =
    when {
        !visible -> DishPresence.OFF_SCREEN
        tile -> DishPresence.TILE
        else -> DishPresence.ON_SCREEN
    }

// Follows the process lifecycle for "a screen is visible" and is told by the screen in front
// whether it is a tile. The tile answer outlives a stop: a tile whose screen went dark is still the
// tile when the screen comes back.
@Singleton
class PresenceSource
    @Inject
    constructor() : AbstractStateSource<DishPresence>(DishPresence.OFF_SCREEN) {
        private data class Seen(
            val visible: Boolean = false,
            val tile: Boolean = false,
        )

        private val seen = AtomicReference(Seen())

        override fun onStart(owner: LifecycleOwner) = see { it.copy(visible = true) }

        override fun onStop(owner: LifecycleOwner) = see { it.copy(visible = false) }

        fun setTile(tile: Boolean) = see { it.copy(tile = tile) }

        private fun see(change: (Seen) -> Seen) {
            val now = seen.updateAndGet(change)
            setState(presenceOf(now.visible, now.tile))
        }
    }
