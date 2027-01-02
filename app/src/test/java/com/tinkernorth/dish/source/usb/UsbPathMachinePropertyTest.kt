// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.usb

import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbPathMachinePropertyTest {
    @Test
    fun `USB path FSM preserves phase invariants, failure cleanup, and unplug totality across 3000 steps`() {
        val rng = PropGen()
        val seed = rng.initialSeed
        val failures = DirectClaimFailure.entries
        val choices = PathChoice.entries

        var current = freshController(frameworkExpected = true)
        for (step in 0 until 3_000) {
            val event: UsbEvent =
                when (rng.nextInt(10)) {
                    0 -> UsbEvent.FrameworkUp(id = 100 + rng.nextInt(20))
                    1 -> UsbEvent.FrameworkDown
                    2 -> UsbEvent.PermissionGranted
                    3 -> UsbEvent.PermissionDenied
                    4 -> UsbEvent.Choose(rng.pick(choices), userInitiated = rng.nextBoolean())
                    5 -> UsbEvent.ClaimSucceeded(syntheticId = -1 - rng.nextInt(50))
                    6 -> UsbEvent.ClaimFailed(rng.pick(failures), frameworkStolen = rng.nextBoolean())
                    7 -> UsbEvent.Timeout
                    8 -> UsbEvent.UsbUnplugged
                    else -> UsbEvent.Choose(PathChoice.Direct, userInitiated = true)
                }

            val reduction = reduce(current, event)
            if (event is UsbEvent.UsbUnplugged) {
                assertNull("seed=$seed step=$step unplug removes controller", reduction.next)
                val syntheticId = current.syntheticId
                if (syntheticId != null) {
                    assertTrue(
                        "seed=$seed step=$step unplug removes synthetic",
                        UsbEffect.RemoveSynthetic(syntheticId) in reduction.effects,
                    )
                }
                current = freshController(frameworkExpected = rng.nextBoolean())
                continue
            }

            val next = checkNotNull(reduction.next) { "seed=$seed step=$step non-unplug must keep controller" }

            // Invariant 1: Direct phase always carries a syntheticId and clears failure.
            if (next.phase == UsbPhase.Direct) {
                assertNotNull("seed=$seed step=$step direct has syntheticId", next.syntheticId)
                assertNull("seed=$seed step=$step direct has no failure", next.failure)
            }

            // Invariant 2: Routed phase never holds a stale syntheticId.
            if (next.phase == UsbPhase.Routed) {
                assertNull("seed=$seed step=$step routed clears syntheticId", next.syntheticId)
            }

            // Invariant 3: directClaimCount matches Direct phase predicate.
            val table = mapOf("pad-1" to next)
            assertEquals(
                "seed=$seed step=$step directClaimCount",
                if (next.phase == UsbPhase.Direct) 1 else 0,
                table.directClaimCount(),
            )

            // Invariant 4: transition from Direct -> AwaitingFramework emits Release + StartTimeout.
            if (current.phase == UsbPhase.Direct && next.phase == UsbPhase.AwaitingFramework) {
                assertTrue("seed=$seed step=$step emits Release", UsbEffect.Release in reduction.effects)
                assertTrue("seed=$seed step=$step emits StartTimeout", UsbEffect.StartTimeout in reduction.effects)
            }

            current = next
        }
    }
}

private fun freshController(frameworkExpected: Boolean): UsbController =
    UsbController(
        vendorId = 0x054C,
        productId = 0x0CE6,
        name = "DualSense",
        phase = UsbPhase.Routed,
        frameworkId = 10,
        hasPermission = false,
        frameworkExpected = frameworkExpected,
    )
