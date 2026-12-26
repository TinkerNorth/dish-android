// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.ViewingHere
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenPlanTest {
    private fun play(
        presence: DishPresence,
        leaveBehavior: LeaveBehavior = LeaveBehavior.PAUSE,
        playing: Set<String> = setOf(DIRECT_SLOT),
    ) = PlayState(presence, leaveBehavior, playing = playing)

    @Test
    fun `a pad playing on screen holds the screen on and lets it dim`() {
        val plan = screenPlanFor(play(DishPresence.ON_SCREEN), screenHeld = false)

        assertEquals(ScreenPlan(keepsScreenOn = true, dims = true, streaming = true), plan)
    }

    @Test
    fun `a tile holds the screen on and never dims the app in front`() {
        val plan = screenPlanFor(play(DishPresence.TILE), screenHeld = false)

        assertEquals(ScreenPlan(keepsScreenOn = true, dims = false, streaming = true), plan)
    }

    @Test
    fun `with background play chosen a Direct pad on screen still holds the screen on and lets it dim`() {
        val plan = screenPlanFor(play(DishPresence.ON_SCREEN, LeaveBehavior.BACKGROUND), screenHeld = false)

        assertEquals(ScreenPlan(keepsScreenOn = true, dims = true, streaming = true), plan)
    }

    @Test
    fun `a screen that asks to be held is held and dims with nothing playing`() {
        val plan = screenPlanFor(play(DishPresence.ON_SCREEN, playing = emptySet()), screenHeld = true)

        assertEquals(ScreenPlan(keepsScreenOn = true, dims = true, streaming = false), plan)
    }

    @Test
    fun `with nothing playing and nothing held the screen is its own`() {
        val plan = screenPlanFor(play(DishPresence.ON_SCREEN, playing = emptySet()), screenHeld = false)

        assertEquals(ScreenPlan(keepsScreenOn = false, dims = false, streaming = false), plan)
    }

    @Test
    fun `showing a PC picture keeps the screen awake without dimming regardless of Keep screen on`() {
        val picture = PlayState(presence = DishPresence.ON_SCREEN, viewing = ViewingHere.PICTURE)

        assertEquals(
            ScreenPlan(keepsScreenOn = true, dims = false, streaming = false),
            screenPlanFor(picture, screenHeld = false, pictureStill = false),
        )
        assertEquals(
            ScreenPlan(keepsScreenOn = true, dims = false, streaming = false),
            screenPlanFor(picture, screenHeld = true, pictureStill = false),
        )
    }

    @Test
    fun `showing a still picture for ten minutes releases the display sleep hold and never dims`() {
        val picture = PlayState(presence = DishPresence.ON_SCREEN, playing = setOf(DIRECT_SLOT), viewing = ViewingHere.PICTURE)

        assertEquals(
            ScreenPlan(keepsScreenOn = false, dims = false, streaming = true),
            screenPlanFor(picture, screenHeld = true, pictureStill = true),
        )
    }

    @Test
    fun `playing PC sound alone never holds the screen awake`() {
        val soundOnly = PlayState(presence = DishPresence.ON_SCREEN, viewing = ViewingHere.SOUND)

        assertEquals(
            ScreenPlan(keepsScreenOn = false, dims = false, streaming = false),
            screenPlanFor(soundOnly, screenHeld = false),
        )
    }

    @Test
    fun `TV keeps the screen awake while showing a moving picture and releases after still timeout`() {
        val movingPicture =
            screenPlanFor(
                PlayState(presence = DishPresence.ON_SCREEN, viewing = ViewingHere.PICTURE),
                screenHeld = false,
                pictureStill = false,
            )
        val stillPicture =
            screenPlanFor(
                PlayState(presence = DishPresence.ON_SCREEN, viewing = ViewingHere.PICTURE),
                screenHeld = false,
                pictureStill = true,
            )
        val idleTv =
            screenPlanFor(
                PlayState(presence = DishPresence.ON_SCREEN),
                screenHeld = false,
                pictureStill = false,
            )

        assertEquals(
            ScreenPlan(keepsScreenOn = true, dims = false, streaming = false),
            effectiveScreenPlanFor(movingPicture, isTelevision = true),
        )
        assertEquals(
            ScreenPlan(keepsScreenOn = false, dims = false, streaming = false),
            effectiveScreenPlanFor(stillPicture, isTelevision = true),
        )
        assertEquals(
            ScreenPlan(keepsScreenOn = false, dims = false, streaming = false),
            effectiveScreenPlanFor(idleTv, isTelevision = true),
        )
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
    }
}
