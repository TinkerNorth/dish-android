// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayControlsChromeReducerPropertyTest {
    @Test
    fun `controls chrome reducer maintains visibility, peripheral auto-hide, and sticky-modifier release across 2500 steps`() {
        val rng = PropGen()
        val seed = rng.initialSeed
        val modes = PlayControlMode.entries
        var state = PlayControlsChromeModel()

        for (step in 0 until 2_500) {
            val event: PlayControlsChromeEvent =
                when (rng.nextInt(10)) {
                    0 -> PlayControlsChromeEvent.SelectModeByUser(rng.pick(modes))
                    1 -> PlayControlsChromeEvent.ApplyModeTransient(rng.pick(modes))
                    2 -> PlayControlsChromeEvent.PeripheralPresenceChanged(rng.nextBoolean(), rng.nextBoolean())
                    3 -> PlayControlsChromeEvent.SetPillExpanded(rng.nextBoolean())
                    4 -> PlayControlsChromeEvent.SetArranging(rng.nextBoolean())
                    5 -> PlayControlsChromeEvent.SetZoomed(rng.nextBoolean())
                    6 -> PlayControlsChromeEvent.InsetsChanged(rng.nextInt(120), rng.nextBoolean(), rng.nextInt(800))
                    7 -> PlayControlsChromeEvent.OverlayOpenChanged(rng.nextBoolean())
                    8 -> PlayControlsChromeEvent.ToggleDragLock
                    else -> PlayControlsChromeEvent.CloseTransientChrome
                }

            rng.record(event::class.simpleName.orEmpty())
            val ctx = rng.failureContext(step)
            val res = reducePlayControlsChrome(state, event)
            val next = res.state

            // Invariant 1: hasVisibleChrome matches exact disjunction of active visual chrome flags.
            val expectedVisible =
                next.activeMode != PlayControlMode.NONE ||
                    next.pillExpanded ||
                    next.arranging ||
                    next.imeVisible ||
                    next.isZoomed
            assertEquals("$ctx hasVisibleChrome", expectedVisible, next.hasVisibleChrome)

            // Invariant 2: explicit user mode selection clears preAutoHideMode and closes pill.
            if (event is PlayControlsChromeEvent.SelectModeByUser) {
                assertNull(ctx, next.preAutoHideMode)
                assertFalse(ctx, next.pillExpanded)
                assertEquals(ctx, event.mode == PlayControlMode.NONE, next.userExplicitNone)
                assertTrue("$ctx persist mode", PlayControlsChromeEffect.PersistMode(event.mode) in res.effects)
            }

            // Invariant 3: hiding IME always releases sticky modifiers & reconciles pointer capture.
            if (event is PlayControlsChromeEvent.InsetsChanged && state.imeVisible && !event.imeVisible) {
                assertTrue("$ctx release sticky", PlayControlsChromeEffect.ReleaseAllStickyModifiers in res.effects)
                assertTrue("$ctx reconcile capture", PlayControlsChromeEffect.ReconcilePointerCapture in res.effects)
            }

            // Invariant 4: opening overlay forces pill collapsed.
            if (event is PlayControlsChromeEvent.OverlayOpenChanged && event.open) {
                assertFalse("$ctx overlay closes pill", next.pillExpanded)
            }

            // Invariant 5: ToggleDragLock flips lock and emits SyncDragLock matching new state.
            if (event is PlayControlsChromeEvent.ToggleDragLock) {
                assertEquals("$ctx dragLock flip", !state.dragLocked, next.dragLocked)
                assertEquals("$ctx sync dragLock", listOf(PlayControlsChromeEffect.SyncDragLock(next.dragLocked)), res.effects)
            }

            state = next
        }

        // Invariant 6: at most 3 CloseTransientChrome calls always clear arranging, imeVisible, and pillExpanded.
        var closing = state
        repeat(3) {
            closing = reducePlayControlsChrome(closing, PlayControlsChromeEvent.CloseTransientChrome).state
        }
        assertFalse("seed=$seed arranging cleared", closing.arranging)
        assertFalse("seed=$seed ime cleared", closing.imeVisible)
        assertFalse("seed=$seed pill cleared", closing.pillExpanded)
        val idle = reducePlayControlsChrome(closing, PlayControlsChromeEvent.CloseTransientChrome)
        assertFalse("seed=$seed idle close unconsumed", idle.consumed)
    }
}
