// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStateTest {
    private fun link(
        id: String,
        live: LinkState,
    ) = ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = id,
        detail = "",
        live = live,
        boundSlotIds = emptyList(),
    )

    private fun play(
        presence: DishPresence,
        live: LinkState = LinkState.Connected,
        bindings: Map<String, String> = EVERY_PAD_BOUND,
        deviceIds: Set<Int> = setOf(DIRECT_PAD, FRAMEWORK_PAD),
        leaveBehavior: LeaveBehavior = LeaveBehavior.PAUSE,
        closedByThePerson: Boolean = false,
    ): PlayState =
        playStateFor(
            bindings = bindings,
            summaries = listOf(link(PC, live).copy(closedByThePerson = closedByThePerson)),
            deviceIds = deviceIds,
            presence = presence,
            leaveBehavior = leaveBehavior,
        )

    private fun holdsTheScreenForEveryPadOnScreen(leaveBehavior: LeaveBehavior): Boolean =
        holdsTheScreenOn(play(DishPresence.ON_SCREEN, leaveBehavior = leaveBehavior))

    private fun holdsTheScreenForADirectPadOnScreen(leaveBehavior: LeaveBehavior): Boolean =
        holdsTheScreenOn(play(DishPresence.ON_SCREEN, bindings = mapOf(DIRECT_SLOT to PC), leaveBehavior = leaveBehavior))

    @Test
    fun `on screen every bound pad on a streaming link plays`() {
        val state = play(DishPresence.ON_SCREEN)

        assertEquals(setOf(DIRECT_SLOT, FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.playing)
        assertEquals(emptySet<String>(), state.waitingForTheWindow)
        assertEquals(emptySet<String>(), state.waitingForTheLink)
    }

    // Nothing brings back a link the person closed (Stop, or Disconnect on the Connections screen)
    // until they connect it again, so a pad bound to it is not waiting for anything.
    @Test
    fun `off screen a pad bound to a link the person closed waits for nothing`() {
        val state = play(DishPresence.OFF_SCREEN, live = LinkState.Ready, closedByThePerson = true)

        assertEquals(emptySet<String>(), state.waitingForTheLink)
        assertEquals(emptySet<String>(), state.playing)
    }

    @Test
    fun `on screen a pad bound to a link the person closed waits for nothing either`() {
        val state = play(DishPresence.ON_SCREEN, live = LinkState.Saved, closedByThePerson = true)

        assertEquals(emptySet<String>(), state.waitingForTheLink)
    }

    @Test
    fun `a link that dropped by itself is still one to wait for`() {
        val state = play(DishPresence.OFF_SCREEN, live = LinkState.Ready)

        assertEquals(setOf(DIRECT_SLOT), state.waitingForTheLink)
    }

    @Test
    fun `an unstable link still plays`() {
        val state = play(DishPresence.ON_SCREEN, live = LinkState.Unstable)

        assertEquals(setOf(DIRECT_SLOT, FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.playing)
    }

    @Test
    fun `on screen a pad whose link is still connecting waits for the link`() {
        val state = play(DishPresence.ON_SCREEN, live = LinkState.Connecting)

        assertEquals(emptySet<String>(), state.playing)
        assertEquals(setOf(DIRECT_SLOT, FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.waitingForTheLink)
    }

    @Test
    fun `a pad bound to a host Dish no longer lists waits for the link`() {
        val state = play(DishPresence.ON_SCREEN, bindings = mapOf(DIRECT_SLOT to FORGOTTEN_PC))

        assertEquals(emptySet<String>(), state.playing)
        assertEquals(setOf(DIRECT_SLOT), state.waitingForTheLink)
    }

    @Test
    fun `a binding whose pad is gone counts for nothing`() {
        val state = play(DishPresence.ON_SCREEN, deviceIds = setOf(FRAMEWORK_PAD))

        assertEquals(setOf(FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.playing)
    }

    @Test
    fun `in a tile a Direct pad plays and the pads the window feeds wait for it`() {
        val state = play(DishPresence.TILE)

        assertEquals(setOf(DIRECT_SLOT), state.playing)
        assertEquals(setOf(FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.waitingForTheWindow)
    }

    @Test
    fun `off screen a Direct pad plays and the pads the window feeds wait for it`() {
        val state = play(DishPresence.OFF_SCREEN)

        assertEquals(setOf(DIRECT_SLOT), state.playing)
        assertEquals(setOf(FRAMEWORK_SLOT, ON_SCREEN_SLOT), state.waitingForTheWindow)
    }

    @Test
    fun `off screen only a Direct pad waits for a link that is down`() {
        val state = play(DishPresence.OFF_SCREEN, live = LinkState.Saved)

        assertEquals(emptySet<String>(), state.playing)
        assertEquals(setOf(DIRECT_SLOT), state.waitingForTheLink)
        assertEquals(emptySet<String>(), state.waitingForTheWindow)
    }

    @Test
    fun `the state carries where Dish is and what leaving does`() {
        val state = play(DishPresence.TILE, leaveBehavior = LeaveBehavior.BACKGROUND)

        assertEquals(DishPresence.TILE, state.presence)
        assertEquals(LeaveBehavior.BACKGROUND, state.leaveBehavior)
    }

    @Test
    fun `the pads that play without the window are the Direct ones`() {
        assertEquals(setOf(DIRECT_SLOT), play(DishPresence.ON_SCREEN).playingWithoutTheWindow)
    }

    @Test
    fun `the pads that play through the window are the ones leaving Dish would pause`() {
        assertEquals(setOf(FRAMEWORK_SLOT, ON_SCREEN_SLOT), play(DishPresence.ON_SCREEN).playingThroughTheWindow)
    }

    @Test
    fun `the host named for some slots is the lowest slot's, so the name holds still`() {
        val bindings = mapOf("-1001" to FORGOTTEN_PC, "-1000" to PC)

        assertEquals(PC, hostLabelOf(setOf("-1001", "-1000"), bindings, listOf(link(PC, LinkState.Connected))))
    }

    @Test
    fun `no slots, an unbound slot or a host Dish no longer lists has no name`() {
        val hosts = listOf(link(PC, LinkState.Connected))

        assertEquals(null, hostLabelOf(emptySet(), mapOf(DIRECT_SLOT to PC), hosts))
        assertEquals(null, hostLabelOf(setOf(DIRECT_SLOT), emptyMap(), hosts))
        assertEquals(null, hostLabelOf(setOf(DIRECT_SLOT), mapOf(DIRECT_SLOT to FORGOTTEN_PC), hosts))
    }

    @Test
    fun `nothing playing holds no screen on`() {
        assertFalse(holdsTheScreenOn(play(DishPresence.ON_SCREEN, live = LinkState.Connecting)))
    }

    @Test
    fun `a pad playing on screen holds the screen on, whatever leaving does`() {
        val held = LeaveBehavior.entries.associateWith(::holdsTheScreenForEveryPadOnScreen)

        assertEquals(EVERY_CHOICE_HOLDS, held)
    }

    @Test
    fun `a Direct pad playing on screen holds the screen on, whatever leaving does, so the dim takes over`() {
        val held = LeaveBehavior.entries.associateWith(::holdsTheScreenForADirectPadOnScreen)

        assertEquals(EVERY_CHOICE_HOLDS, held)
    }

    @Test
    fun `a tile holds the screen on whatever leaving does`() {
        val state =
            play(
                DishPresence.TILE,
                bindings = mapOf(DIRECT_SLOT to PC),
                leaveBehavior = LeaveBehavior.BACKGROUND,
            )

        assertTrue(holdsTheScreenOn(state))
    }

    @Test
    fun `off screen there is no screen to hold`() {
        assertFalse(holdsTheScreenOn(play(DishPresence.OFF_SCREEN, leaveBehavior = LeaveBehavior.BACKGROUND)))
    }

    @Test
    fun `a pad playing keeps the phone awake`() {
        assertTrue(keepsThePhoneAwake(play(DishPresence.OFF_SCREEN)))
    }

    @Test
    fun `off screen a Direct pad waiting for its link keeps the phone awake for the reconnect`() {
        assertTrue(keepsThePhoneAwake(play(DishPresence.OFF_SCREEN, live = LinkState.Saved)))
    }

    @Test
    fun `on screen a pad waiting for its link holds nothing awake`() {
        assertFalse(keepsThePhoneAwake(play(DishPresence.ON_SCREEN, live = LinkState.Connecting)))
    }

    @Test
    fun `with nothing bound nothing is held awake`() {
        assertFalse(keepsThePhoneAwake(play(DishPresence.OFF_SCREEN, bindings = emptyMap())))
    }

    private companion object {
        const val PC = "sat:pc"
        const val FORGOTTEN_PC = "sat:gone"
        const val DIRECT_PAD = -1000
        const val FRAMEWORK_PAD = 7
        const val DIRECT_SLOT = "-1000"
        const val FRAMEWORK_SLOT = "7"
        const val ON_SCREEN_SLOT = "virtual"
        val EVERY_PAD_BOUND = mapOf(DIRECT_SLOT to PC, FRAMEWORK_SLOT to PC, ON_SCREEN_SLOT to PC)
        val EVERY_CHOICE_HOLDS = LeaveBehavior.entries.associateWith { true }
    }
}
