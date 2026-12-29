// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.hotpath.overlay.screenPlanFor
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayComposerMoonlightTest {
    @Test
    fun `active Moonlight video yields ViewingHere PICTURE and disables OLED LowPowerDim`() {
        assertEquals(ViewingHere.PICTURE, viewingHereOf(emptyList(), moonlightVideoActive = true))
        val play = PlayState(presence = DishPresence.ON_SCREEN, viewing = ViewingHere.PICTURE)
        val plan = screenPlanFor(play, screenHeld = true, pictureStill = false)
        assertTrue(plan.keepsScreenOn)
        assertFalse("OLED LowPowerDim must not activate over live Moonlight video", plan.dims)
    }

    @Test
    fun `PlayComposer reacts to Moonlight activeVideoPlaying flow`() =
        runTest {
            val moonlightActive = MutableStateFlow(false)
            val harness = PlayComposerHarness(backgroundScope)
            val composer =
                PlayComposer(
                    hub =
                        io.mockk.mockk {
                            io.mockk.every { bindings } returns harness.bindings
                            io.mockk.every { connections } returns harness.connections
                        },
                    registry =
                        io.mockk.mockk {
                            io.mockk.every { devices } returns harness.pads
                        },
                    presence = harness.presence,
                    leaveBehavior = harness.leaveBehavior,
                    backgroundAsks =
                        com.tinkernorth.dish.source.system
                            .BackgroundAskSource(),
                    screens = harness.pcScreens,
                    scope = backgroundScope,
                    moonlightVideoPlaying = moonlightActive,
                )
            harness.comeOnScreen()
            val state = composer.state
            testScheduler.runCurrent()
            assertEquals(ViewingHere.NOTHING, state.value.viewing)

            moonlightActive.value = true
            testScheduler.runCurrent()
            assertEquals(ViewingHere.PICTURE, state.value.viewing)

            moonlightActive.value = false
            testScheduler.runCurrent()
            assertEquals(ViewingHere.NOTHING, state.value.viewing)
        }
}
