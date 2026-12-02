// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.testing.composerTest
import com.tinkernorth.dish.architecture.testing.probe
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeStateComposerTest {
    @Test
    fun `idle when no bindings`() =
        composerTest {
            val play = PlayComposerHarness(backgroundScope)
            play.comeOnScreen()
            val probe = WakeStateComposer(play.composer, backgroundScope).probe(this)
            testScheduler.runCurrent()

            probe.assertLatest(WakeState.Idle)
        }

    @Test
    fun `streamingSlotCount counts slots whose link streams`() =
        composerTest {
            val play =
                PlayComposerHarness(
                    backgroundScope,
                    bindings = mapOf("slot-1" to "sat-A", "slot-2" to "sat-B"),
                    connections = listOf(satelliteLink("sat-A", LinkState.Connected), satelliteLink("sat-B", LinkState.Connecting)),
                )
            play.comeOnScreen()
            val probe = WakeStateComposer(play.composer, backgroundScope).probe(this)
            testScheduler.runCurrent()

            probe.assertLatest(WakeState(streamingSlotCount = 1, shouldKeepScreenOn = true, keepsAwake = true))
        }

    @Test
    fun `shouldKeepScreenOn flips when last Connected slot disconnects`() =
        composerTest {
            val play =
                PlayComposerHarness(
                    backgroundScope,
                    bindings = mapOf("slot-1" to "sat-A"),
                    connections = listOf(satelliteLink("sat-A", LinkState.Connected)),
                )
            play.comeOnScreen()
            val probe = WakeStateComposer(play.composer, backgroundScope).probe(this)
            testScheduler.runCurrent()
            assertEquals(true, probe.latest.shouldKeepScreenOn)

            play.connections.value = listOf(satelliteLink("sat-A", LinkState.Saved))
            testScheduler.runCurrent()

            assertEquals(false, probe.latest.shouldKeepScreenOn)
            assertEquals(0, probe.latest.streamingSlotCount)
        }

    @Test
    fun `a slot on an unstable link still counts, since its pad is still sending`() {
        val play =
            PlayState(
                presence = DishPresence.ON_SCREEN,
                playing = setOf("slot-1", "slot-2", "slot-3"),
                waitingForTheLink = setOf("slot-4"),
            )

        assertEquals(WakeState(streamingSlotCount = 3, shouldKeepScreenOn = true, keepsAwake = true), wakeStateFor(play))
    }

    @Test
    fun `a Direct pad playing off screen counts and keeps the phone awake with no screen to hold`() {
        val play = PlayState(presence = DishPresence.OFF_SCREEN, leaveBehavior = LeaveBehavior.BACKGROUND, playing = setOf(DIRECT_SLOT))

        assertEquals(WakeState(streamingSlotCount = 1, shouldKeepScreenOn = false, keepsAwake = true), wakeStateFor(play))
    }

    @Test
    fun `off screen a pad waiting for its link counts for nothing but keeps the phone awake`() {
        val play =
            PlayState(
                presence = DishPresence.OFF_SCREEN,
                leaveBehavior = LeaveBehavior.BACKGROUND,
                waitingForTheLink = setOf(DIRECT_SLOT),
            )

        assertEquals(WakeState(streamingSlotCount = 0, shouldKeepScreenOn = false, keepsAwake = true), wakeStateFor(play))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
    }
}
