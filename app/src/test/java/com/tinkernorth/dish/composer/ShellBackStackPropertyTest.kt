// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellBackStackPropertyTest {
    @Test
    fun `shell navigation preserves HOME root, entity pruning, dirty guard, and codec round-trip across 3000 steps`() {
        val rng = PropGen()
        val seed = rng.initialSeed
        val weirdIds =
            listOf(
                "pc:1",
                "host/with/slash",
                "encoded%20id",
                "日本語:ホスト",
                "",
                "slot-0",
                "slot:a/b%c",
                "🎮-pad",
            )

        var state = ShellNavState()
        for (step in 0 until 3_000) {
            val event = nextShellEvent(rng, weirdIds)
            val reduction =
                reduceShellNav(
                    state,
                    event,
                    editBindingDirty = rng.nextBoolean(),
                    hasOpenModal = rng.nextBoolean(),
                    isTelevision = rng.nextBoolean(),
                )
            assertShellInvariants(event, reduction, step, "seed=$seed step=$step")
            state = reduction.state
        }

        assertPhoneBackDrainConvergesToExit(state, seed)
    }

    @Test
    fun `decodeShellBackStack always produces HOME-rooted stack on arbitrary corrupted input`() {
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME)), decodeShellBackStack(null))
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME)), decodeShellBackStack(emptyList()))
        assertEquals(
            listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.PcDetail("pc:1")),
            decodeShellBackStack(
                listOf(
                    "not-json",
                    """{"type":"pc","connectionId":"pc:1"}""",
                    """{"type":"tab","place":"HOME"}""",
                ),
            ),
        )
    }
}

private fun nextShellEvent(
    rng: PropGen,
    weirdIds: List<String>,
): ShellNavEvent =
    when (rng.nextInt(10)) {
        0 -> ShellNavEvent.SelectTab(rng.pick(ShellPlace.entries))
        1 -> ShellNavEvent.PushDetail(ShellEntry.PcDetail(rng.pick(weirdIds), rng.nextBoolean()))
        2 -> ShellNavEvent.PushDetail(ShellEntry.AppLibrary(rng.pick(weirdIds)))
        3 -> ShellNavEvent.PushDetail(ShellEntry.ControllerDetail(rng.pick(weirdIds)))
        4 -> ShellNavEvent.PushDetail(ShellEntry.EditBinding(rng.pick(weirdIds), rng.pick(weirdIds)))
        5 -> ShellNavEvent.PushDetail(ShellEntry.ButtonRemap(rng.pick(weirdIds)))
        6 -> ShellNavEvent.PopDetail
        7 -> ShellNavEvent.BackPressed
        8 -> ShellNavEvent.SetTvDrawerExpanded(rng.nextBoolean())
        else ->
            ShellNavEvent.EntitiesChanged(
                knownSlotIds = weirdIds.filter { rng.nextBoolean() }.toSet(),
                knownConnectionIds = weirdIds.filter { rng.nextBoolean() }.toSet(),
            )
    }

private fun assertShellInvariants(
    event: ShellNavEvent,
    reduction: ShellNavReduction,
    step: Int,
    ctx: String,
) {
    val next = reduction.state
    assertTrue("$ctx non-empty", next.backStack.isNotEmpty())
    assertEquals("$ctx root HOME", ShellEntry.Tab(ShellPlace.HOME), next.backStack.first())

    if (event is ShellNavEvent.PushDetail && reduction.effect == null) {
        assertEquals("$ctx top matches pushed", event.entry, next.topEntry)
        assertFalse("$ctx drawer closes on push", next.tvDrawerExpanded)
    }
    if (event is ShellNavEvent.EntitiesChanged) {
        assertEntitiesPruned(next.backStack, event, ctx)
    }
    if (step % 5 == 0) {
        assertEquals("$ctx codec round-trip", next.backStack, decodeShellBackStack(encodeShellBackStack(next.backStack)))
    }
}

private fun assertEntitiesPruned(
    stack: List<ShellEntry>,
    event: ShellNavEvent.EntitiesChanged,
    ctx: String,
) {
    for (entry in stack) {
        when (entry) {
            is ShellEntry.Tab -> Unit
            is ShellEntry.PcDetail -> assertTrue(ctx, entry.connectionId in event.knownConnectionIds)
            is ShellEntry.AppLibrary -> assertTrue(ctx, entry.connectionId in event.knownConnectionIds)
            is ShellEntry.ControllerDetail -> assertTrue(ctx, entry.slotId in event.knownSlotIds)
            is ShellEntry.EditBinding -> assertTrue(ctx, entry.slotId in event.knownSlotIds)
            is ShellEntry.ButtonRemap -> assertTrue(ctx, entry.slotId in event.knownSlotIds)
        }
    }
}

private fun assertPhoneBackDrainConvergesToExit(
    state: ShellNavState,
    seed: Long,
) {
    var drain = state.copy(tvDrawerExpanded = false)
    var exitSeen = false
    val maxSteps = drain.backStack.size + 4
    repeat(maxSteps) {
        if (!exitSeen) {
            val res = reduceShellNav(drain, ShellNavEvent.BackPressed, editBindingDirty = false, hasOpenModal = false, isTelevision = false)
            drain = res.state
            if (res.effect == ShellNavEffect.AllowSystemExit) {
                exitSeen = true
                assertEquals("seed=$seed drain at HOME", listOf(ShellEntry.Tab(ShellPlace.HOME)), drain.backStack)
            }
        }
    }
    assertTrue("seed=$seed phone back must converge to AllowSystemExit", exitSeen)
}
