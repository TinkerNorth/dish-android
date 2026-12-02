// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import com.tinkernorth.dish.architecture.testing.TestLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceSourceTest {
    private val owner = TestLifecycleOwner()

    private fun attached(): PresenceSource = PresenceSource().also(owner.lifecycle::addObserver)

    @Test
    fun `with no screen started Dish is off screen`() {
        assertEquals(DishPresence.OFF_SCREEN, attached().state.value)
    }

    @Test
    fun `a started screen puts Dish on screen`() {
        val presence = attached()

        owner.start()

        assertEquals(DishPresence.ON_SCREEN, presence.state.value)
    }

    @Test
    fun `a started screen that is a tile reads as the tile`() {
        val presence = attached()
        owner.start()

        presence.setTile(true)

        assertEquals(DishPresence.TILE, presence.state.value)
    }

    @Test
    fun `a tile that grows back puts Dish on screen`() {
        val presence = attached()
        owner.start()
        presence.setTile(true)

        presence.setTile(false)

        assertEquals(DishPresence.ON_SCREEN, presence.state.value)
    }

    @Test
    fun `a tile whose screen stops is off screen`() {
        val presence = attached()
        owner.start()
        presence.setTile(true)

        owner.stop()

        assertEquals(DishPresence.OFF_SCREEN, presence.state.value)
    }

    @Test
    fun `a screen that starts again as the tile it was is still the tile`() {
        val presence = attached()
        owner.start()
        presence.setTile(true)
        owner.stop()

        owner.start()

        assertEquals(DishPresence.TILE, presence.state.value)
    }
}
