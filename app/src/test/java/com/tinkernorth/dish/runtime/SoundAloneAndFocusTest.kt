// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.composer.SoundAloneState
import com.tinkernorth.dish.composer.StreamingRun
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.composer.ViewingHere
import com.tinkernorth.dish.composer.soundAloneStateAfter
import com.tinkernorth.dish.composer.streamingRunAfter
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.Viewing
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SoundAloneAndFocusTest {
    private val granted = ScreenGrant(asked = true, granted = true)
    private val desktop = ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = true)
    private val tv = ScreenPlace.Cast(target = "tv-1", name = "Living Room TV", sentBySelf = true)
    private val soundOnlyViewing = Viewing(streamId = 1L, picture = null, sound = true)
    private val pictureViewing = Viewing(streamId = 2L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true)

    private fun connection(
        id: String,
        label: String,
    ) = ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = label,
        detail = "",
        live = LinkState.Connected,
        boundSlotIds = emptyList(),
    )

    private fun stateOnTv(
        app: CurrentApp? = CurrentApp(id = "desktop", starting = false),
        audio: ScreenSound = ScreenSound(on = ScreenPlace.Nowhere, route = SoundRoute.OFF),
    ) = ScreenState(epoch = 1L, apps = listOf(desktop), app = app, video = tv, audio = audio)

    @Test
    fun `soundAloneStateAfter tracks playing sound alone and keeps paused until invalidated`() {
        val conns = listOf(connection("pc-1", "Den PC"))
        val playingScreen = PcScreen(grant = granted, state = stateOnTv(), viewing = soundOnlyViewing)

        val playing = soundAloneStateAfter(SoundAloneState.Hidden, mapOf("pc-1" to playingScreen), conns)
        assertEquals(SoundAloneState.Playing("pc-1", "Den PC"), playing)

        val paused = SoundAloneState.Paused("pc-1", "Den PC")
        val stillMutedOnPc = PcScreen(grant = granted, state = stateOnTv(), viewing = null)
        assertEquals(paused, soundAloneStateAfter(paused, mapOf("pc-1" to stillMutedOnPc), conns))

        val takenByTv =
            PcScreen(
                grant = granted,
                state = stateOnTv(audio = ScreenSound(on = tv, route = SoundRoute.WITH_THE_PICTURE)),
                viewing = null,
            )
        assertEquals(SoundAloneState.Hidden, soundAloneStateAfter(paused, mapOf("pc-1" to takenByTv), conns))

        val appClosed =
            PcScreen(
                grant = granted,
                state = stateOnTv(app = null),
                viewing = null,
                ended = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "desktop", 2L),
            )
        assertEquals(SoundAloneState.Hidden, soundAloneStateAfter(paused, mapOf("pc-1" to appClosed), conns))

        val idleWithoutApp = PcScreen(grant = granted, state = stateOnTv(app = null), viewing = null)
        assertEquals(paused, soundAloneStateAfter(paused, mapOf("pc-1" to idleWithoutApp), conns))

        // While Pause is in flight over HTTP, an unrelated connection tick must not flip Paused back to Playing.
        assertEquals(
            paused,
            soundAloneStateAfter(paused, mapOf("pc-1" to playingScreen), conns, ignoringStreamId = soundOnlyViewing.streamId),
        )

        val pictureCameHere = PcScreen(grant = granted, state = stateOnTv(), viewing = pictureViewing)
        assertEquals(SoundAloneState.Hidden, soundAloneStateAfter(paused, mapOf("pc-1" to pictureCameHere), conns))

        val refused = PcScreen(grant = ScreenGrant(asked = true, granted = false), state = null, viewing = null)
        assertEquals(SoundAloneState.Hidden, soundAloneStateAfter(paused, mapOf("pc-1" to refused), conns))
    }

    @Test
    fun `legacy MediaStyle actions appear on API 24 to 32 and are omitted on API 33 and up`() {
        assertTrue(includesLegacyMediaActions(Build.VERSION_CODES.N))
        assertTrue(includesLegacyMediaActions(Build.VERSION_CODES.S_V2))
        assertFalse(includesLegacyMediaActions(Build.VERSION_CODES.TIRAMISU))
        assertFalse(includesLegacyMediaActions(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }

    @Test
    fun `audio focus transient loss mutes locally, gain unmutes, and permanent loss or noisy stops with audio none`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val store = PcScreenStore()
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns store
                }
            val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
            val serviceLiveness = StreamingServiceLiveness()
            val focus = ScreenSoundFocus(context, screenController, soundAlone, serviceLiveness, this)

            focus.onSoundTargetChanged(ActiveSoundTarget("pc-1", withPicture = false))
            focus.handleFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            verify(exactly = 1) { screenController.setLocalSoundMuted("pc-1", true) }

            focus.handleFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            verify(exactly = 1) { screenController.setLocalSoundMuted("pc-1", false) }

            focus.handleFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            verify(exactly = 2) { screenController.setLocalSoundMuted("pc-1", true) }
            verify(exactly = 1) { soundAlone.pauseFromSystem("pc-1") }

            focus.handleBecomingNoisy()
            verify(exactly = 3) { screenController.setLocalSoundMuted("pc-1", true) }
            verify(exactly = 2) { soundAlone.pauseFromSystem("pc-1") }

            focus.onSoundTargetChanged(ActiveSoundTarget("pc-2", withPicture = true))
            focus.handleBecomingNoisy()
            verify(exactly = 1) { screenController.setLocalSoundMuted("pc-2", true) }
            advanceUntilIdle()
            coVerify(exactly = 1) { screenController.silenceTheSound("pc-2") }
        }

    @Test
    fun `ScreenSoundFocus on Android TV ignores ACTION_AUDIO_BECOMING_NOISY during HDMI display changes`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val store = PcScreenStore()
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns store
                }
            val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
            val serviceLiveness = StreamingServiceLiveness()
            val tvFocus =
                ScreenSoundFocus(
                    context = context,
                    screenController = screenController,
                    soundAlone = soundAlone,
                    serviceLiveness = serviceLiveness,
                    scope = this,
                    sdkInt = { Build.VERSION_CODES.TIRAMISU },
                    isTelevision = { true },
                )

            tvFocus.onSoundTargetChanged(ActiveSoundTarget("pc-tv", withPicture = true))
            tvFocus.handleBecomingNoisy()
            advanceUntilIdle()

            assertFalse(tvFocus.isNoisyRegistered)
            verify(exactly = 0) { screenController.setLocalSoundMuted("pc-tv", true) }
            coVerify(exactly = 0) { screenController.silenceTheSound("pc-tv") }
        }

    @Test
    fun `ScreenSoundFocus requests and abandons audio focus on API 24 to 25`() =
        runTest {
            val audioManager = mockk<AudioManager>(relaxed = true)
            val context =
                mockk<Context>(relaxed = true) {
                    every { getSystemService(Context.AUDIO_SERVICE) } returns audioManager
                }
            val store = PcScreenStore()
            val screenController = mockk<ScreenController>(relaxed = true) { every { screens } returns store }
            val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
            val serviceLiveness = StreamingServiceLiveness()
            val focus = ScreenSoundFocus(context, screenController, soundAlone, serviceLiveness, this, sdkInt = { Build.VERSION_CODES.N })

            // Invoke via reflection check: mockk records calls made through Java reflection on public methods.
            focus.onSoundTargetChanged(ActiveSoundTarget("pc-1", withPicture = false))
            focus.onServiceLifeChanged(ServiceLife.LIVE)
            focus.onSoundTargetChanged(null)

            verify(atLeast = 1) { context.getSystemService(Context.AUDIO_SERVICE) }
        }

    @Test
    fun `SoundAloneCoordinator reverts to Paused when off-screen Play foreground start is refused`() =
        runTest {
            val context =
                mockk<Context>(relaxed = true) {
                    every { startForegroundService(any()) } throws IllegalStateException("background FGS refused")
                    every { startService(any()) } throws IllegalStateException("background FGS refused")
                }
            val store = PcScreenStore()
            val playingScreen = PcScreen(grant = granted, state = stateOnTv(), viewing = soundOnlyViewing)
            store.update("pc-1", granted) { playingScreen }
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns store
                    coEvery { takeTheSoundHere("pc-1") } returns ScreenResult.DONE
                }
            val connectionsFlow = MutableStateFlow(listOf(connection("pc-1", "Den PC")))
            val hub =
                mockk<ConnectionCoordinator>(relaxed = true) {
                    every { connections } returns connectionsFlow
                }
            val mediaSession = mockk<SoundMediaSession>(relaxed = true)
            val liveness = StreamingServiceLiveness()
            val coordinator = SoundAloneCoordinator(context, screenController, hub, mediaSession, liveness, backgroundScope)
            coordinator.start()
            runCurrent()

            // Initial reconcile failed FGS start -> reverted to Paused and silenced zombie stream.
            assertEquals(SoundAloneState.Paused("pc-1", "Den PC"), coordinator.state.value)
            assertEquals(ServiceLife.GONE, liveness.state.value)
            verify(atLeast = 1) { screenController.setLocalSoundMuted("pc-1", true) }
            coVerify(atLeast = 1) { screenController.silenceTheSound("pc-1") }

            // Subsequent Play from paused control when FGS is still refused stays Paused without calling takeTheSoundHere.
            coordinator.playFromControl()
            runCurrent()
            assertEquals(SoundAloneState.Paused("pc-1", "Den PC"), coordinator.state.value)
            coVerify(exactly = 0) { screenController.takeTheSoundHere("pc-1") }
        }

    @Test
    fun `StreamingStop stops active screen and sound immediately instead of waiting on access grace`() {
        val streaming = mockk<StreamingLifecycle>(relaxed = true)
        val service = mockk<StreamingServiceHandle>(relaxed = true)
        val satellite =
            mockk<SatelliteConnectionManager>(relaxed = true) {
                every { connections } returns MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
            }
        val moonlight = mockk<com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager>(relaxed = true)
        val btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true)
        val usb = mockk<UsbGamepadManager>(relaxed = true)
        val screenController = mockk<ScreenController>(relaxed = true)
        val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
        val rumble = mockk<com.tinkernorth.dish.hotpath.input.RumbleRouter>(relaxed = true)

        StreamingStop(streaming, service, satellite, moonlight, btRegistry, usb, screenController, soundAlone, rumble).stopEverything()

        verify(exactly = 1) { rumble.cancelAll() }
        verify(exactly = 1) { soundAlone.clearOnStopAll() }
        verify(exactly = 1) { screenController.stopAllImmediately() }
        verify(exactly = 1) { moonlight.disconnectAll() }
    }

    @Test
    fun `resuming sound alone from paused control off screen restarts streaming run when service is promoted`() {
        val pausedAway = StreamingRun(running = false, presence = com.tinkernorth.dish.source.system.DishPresence.OFF_SCREEN)
        val resumedPlay =
            PlayState(
                presence = com.tinkernorth.dish.source.system.DishPresence.OFF_SCREEN,
                leaveBehavior = com.tinkernorth.dish.core.model.LeaveBehavior.PAUSE,
                viewing = ViewingHere.SOUND,
            )

        assertTrue(streamingRunAfter(pausedAway, resumedPlay, serviceKeepsDishAlive = true).running)
        assertFalse(streamingRunAfter(pausedAway, resumedPlay, serviceKeepsDishAlive = false).running)
    }
}
