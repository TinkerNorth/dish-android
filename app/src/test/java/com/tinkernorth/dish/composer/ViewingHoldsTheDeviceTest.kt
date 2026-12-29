// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.Viewing
import com.tinkernorth.dish.runtime.AwayPlay
import com.tinkernorth.dish.runtime.ForegroundMode
import com.tinkernorth.dish.runtime.RefreshAction
import com.tinkernorth.dish.runtime.StreamingSnapshot
import com.tinkernorth.dish.runtime.awayPlayFor
import com.tinkernorth.dish.runtime.refreshActionFor
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.DishPresence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A PC's picture or sound holds what a playing pad holds, on a device that has no pad.
@OptIn(ExperimentalCoroutinesApi::class)
class ViewingHoldsTheDeviceTest {
    private val granted = ScreenGrant(asked = true, granted = true)
    private val picture = Viewing(1, StreamVideo(VideoCodec.HEVC, 1920, 1080, 60), sound = true)
    private val soundOnly = Viewing(2, picture = null, sound = true)

    private fun viewing(
        what: ViewingHere,
        presence: DishPresence = DishPresence.ON_SCREEN,
        leave: LeaveBehavior = LeaveBehavior.BACKGROUND,
    ) = PlayState(presence = presence, leaveBehavior = leave, viewing = what)

    private fun soundSnapshot(soundAlone: SoundAloneState) =
        StreamingSnapshot(
            streamingSlots = 0,
            connections = emptyList(),
            directClaims = 0,
            micArmed = false,
            micState = MicIndicatorState.HIDDEN,
            soundAlone = soundAlone,
        )

    @Test
    fun `one picture anywhere is a picture, and a PC only read is nothing`() {
        assertEquals(ViewingHere.NOTHING, viewingHereOf(listOf(PcScreen(granted))))
        assertEquals(ViewingHere.SOUND, viewingHereOf(listOf(PcScreen(granted, viewing = soundOnly))))
        val both = listOf(PcScreen(granted, viewing = soundOnly), PcScreen(granted, viewing = picture))
        assertEquals(ViewingHere.PICTURE, viewingHereOf(both))
    }

    @Test
    fun `a picture lights the screen where Dish is seen, a sound only keeps the device awake`() {
        assertEquals(
            WakeState(0, shouldKeepScreenOn = true, keepsAwake = true, isViewing = true, isPlayingSoundAlone = false),
            wakeStateFor(viewing(ViewingHere.PICTURE)),
        )
        assertEquals(
            WakeState(0, shouldKeepScreenOn = false, keepsAwake = true, isViewing = true, isPlayingSoundAlone = true),
            wakeStateFor(viewing(ViewingHere.SOUND)),
        )
        assertFalse(holdsTheScreenOn(viewing(ViewingHere.PICTURE, DishPresence.OFF_SCREEN)))
        assertEquals(WakeState.Idle, wakeStateFor(viewing(ViewingHere.NOTHING)))
    }

    @Test
    fun `the composer follows the store with no pad bound`() =
        runTest {
            val play = PlayComposerHarness(backgroundScope)
            play.comeOnScreen()
            val state = play.composer.state
            testScheduler.runCurrent()
            assertEquals(ViewingHere.NOTHING, state.value.viewing)
            play.pcScreens.update("pc", granted) { it.copy(viewing = picture) }
            testScheduler.runCurrent()
            assertEquals(ViewingHere.PICTURE, state.value.viewing)
            assertEquals(emptySet<String>(), state.value.playing)
        }

    @Test
    fun `sound taken alone plays on off screen regardless of Leaving Dish and never drives the controller away state`() {
        val before = StreamingRun(running = true, presence = DishPresence.ON_SCREEN)
        val awayBackground = viewing(ViewingHere.SOUND, DishPresence.OFF_SCREEN, LeaveBehavior.BACKGROUND)
        val carriedBackground = streamingRunAfter(before, awayBackground, serviceKeepsDishAlive = true)
        assertTrue(carriedBackground.isAway)
        assertEquals(AwayPlay.NONE, awayPlayFor(carriedBackground, awayBackground))

        val awayPause = viewing(ViewingHere.SOUND, DishPresence.OFF_SCREEN, LeaveBehavior.PAUSE)
        val carriedPause = streamingRunAfter(before, awayPause, serviceKeepsDishAlive = true)
        assertTrue(carriedPause.isAway)
        assertEquals(AwayPlay.NONE, awayPlayFor(carriedPause, awayPause))

        val pictureAway = viewing(ViewingHere.PICTURE, DishPresence.OFF_SCREEN, LeaveBehavior.BACKGROUND)
        assertFalse(streamingRunAfter(before, pictureAway, serviceKeepsDishAlive = true).running)
    }

    @Test
    fun `the service stays up for sound taken alone and stops when hidden or paused with no controllers`() {
        val playing = SoundAloneState.Playing("pc", "Den PC")
        val paused = SoundAloneState.Paused("pc", "Den PC")
        assertEquals(
            RefreshAction.NOTIFY,
            refreshActionFor(soundSnapshot(playing), declared = ForegroundMode(sound = true)),
        )
        assertEquals(
            RefreshAction.REDECLARE,
            refreshActionFor(soundSnapshot(playing), declared = ForegroundMode(controllers = true)),
        )
        assertEquals(
            RefreshAction.STOP,
            refreshActionFor(soundSnapshot(paused), declared = ForegroundMode(sound = true)),
        )
        assertEquals(
            RefreshAction.STOP,
            refreshActionFor(soundSnapshot(SoundAloneState.Hidden), declared = ForegroundMode(sound = true)),
        )
    }

    @Test
    fun `a person listening is not idle, however long the pads lie still`() {
        val started = idleWatchStartedAt(mapOf("p" to 5L), nowMs = 0)
        val listening = idleWatchAfter(started, mapOf("p" to 5L), nowMs = IDLE_STOP_MS, isViewing = true)
        assertFalse(hasIdledOut(listening, IDLE_STOP_MS + 1))
        assertTrue(hasIdledOut(idleWatchAfter(started, mapOf("p" to 5L), IDLE_STOP_MS), IDLE_STOP_MS))
    }
}
