// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.Viewing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayPillStateTest {
    private val desktop = ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = false)
    private val steam = ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = true)
    private val granted = ScreenGrant(asked = true, granted = true)
    private val video = StreamVideo(VideoCodec.H264, 1920, 1080, 60)

    private fun baseInput(
        hasShownFirstPicture: Boolean = true,
        viewerPhase: ViewerPhase = ViewerPhase.STREAMING,
        hostHidesItsScreen: Boolean = false,
        closingActive: Boolean = false,
        stillRunningVisible: Boolean = false,
        soundFailedVisible: Boolean = false,
        soundOffVisible: Boolean = false,
    ) = PlayPillInput(
        hasShownFirstPicture = hasShownFirstPicture,
        viewerPhase = viewerPhase,
        hostHidesItsScreen = hostHidesItsScreen,
        closingActive = closingActive,
        stillRunningVisible = stillRunningVisible,
        soundFailedVisible = soundFailedVisible,
        soundOffVisible = soundOffVisible,
    )

    @Test
    fun `play pill status follows exact priority order and returns null when healthy`() {
        assertNull(playPillStatusFor(baseInput()))

        assertEquals(
            PlayPillStatus(PlayPillMessageKind.STARTING, PlayPillTone.PROGRESS),
            playPillStatusFor(baseInput(hasShownFirstPicture = false, viewerPhase = ViewerPhase.OPENING, soundOffVisible = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.STOPPED_RESPONDING, PlayPillTone.WARNING),
            playPillStatusFor(baseInput(hasShownFirstPicture = false, viewerPhase = ViewerPhase.STALLED, hostHidesItsScreen = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.STOPPED_RESPONDING, PlayPillTone.WARNING),
            playPillStatusFor(baseInput(viewerPhase = ViewerPhase.SILENT)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.SCREEN_NOT_AVAILABLE, PlayPillTone.WARNING),
            playPillStatusFor(baseInput(hostHidesItsScreen = true, closingActive = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.CLOSING, PlayPillTone.PROGRESS),
            playPillStatusFor(baseInput(closingActive = true, stillRunningVisible = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.STILL_RUNNING, PlayPillTone.MUTED),
            playPillStatusFor(baseInput(stillRunningVisible = true, soundFailedVisible = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.SOUND_FAILED, PlayPillTone.MUTED),
            playPillStatusFor(baseInput(soundFailedVisible = true, soundOffVisible = true)),
        )
        assertEquals(
            PlayPillStatus(PlayPillMessageKind.SOUND_OFF, PlayPillTone.MUTED),
            playPillStatusFor(baseInput(soundOffVisible = true)),
        )
    }

    @Test
    fun `play pill hides when idle and stays visible for status, open menu, or screen reader`() {
        assertFalse(playPillStaysVisible(hasStatus = false, menuOpen = false, screenReaderOn = false))
        assertTrue(playPillStaysVisible(hasStatus = true, menuOpen = false, screenReaderOn = false))
        assertTrue(playPillStaysVisible(hasStatus = false, menuOpen = true, screenReaderOn = false))
        assertTrue(playPillStaysVisible(hasStatus = false, menuOpen = false, screenReaderOn = true))
    }

    @Test
    fun `play pill menu omits Sound here while sound already plays here and disables it when sound unsupported`() {
        val state =
            ScreenState(
                epoch = 1L,
                apps = listOf(desktop, steam),
                app = CurrentApp(id = "steam", starting = false),
                video = ScreenPlace.Here,
                audio = ScreenSound(on = ScreenPlace.Here, route = SoundRoute.WITH_THE_PICTURE),
            )
        val features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)
        val withSound = PcScreen(grant = granted, state = state, viewing = Viewing(1L, video, sound = true))
        val menuWithSound = playPillMenuFor(PlayLayer.GAMEPAD, withSound, features, "1920 × 1080 · 60 fps · 14 ms")
        assertFalse(menuWithSound.showSoundHere)
        assertEquals(steam, menuWithSound.closeableApp)
        assertEquals("1920 × 1080 · 60 fps · 14 ms", menuWithSound.pictureFigures)

        val muted = PcScreen(grant = granted, state = state, viewing = Viewing(1L, video, sound = false))
        val menuMuted = playPillMenuFor(PlayLayer.NONE, muted, features, null)
        assertTrue(menuMuted.showSoundHere)
        assertTrue(menuMuted.soundHereEnabled)
        assertFalse(menuMuted.soundHereNotSupported)

        val noSound = features.copy(sound = false)
        val menuNoSound = playPillMenuFor(PlayLayer.NONE, muted, noSound, null)
        assertTrue(menuNoSound.showSoundHere)
        assertFalse(menuNoSound.soundHereEnabled)
        assertTrue(menuNoSound.soundHereNotSupported)

        val desktopState = state.copy(app = CurrentApp(id = "desktop", starting = false))
        val menuDesktop = playPillMenuFor(PlayLayer.MOUSE, PcScreen(grant = granted, state = desktopState), features, null)
        assertNull(menuDesktop.closeableApp)
    }

    @Test
    fun `fitPictureSize preserves aspect ratio on wider, taller, and zero-sized containers`() {
        assertEquals(FittedPictureSize(1920, 1080), fitPictureSize(2400, 1080, 1920, 1080))
        assertEquals(FittedPictureSize(1080, 608), fitPictureSize(1080, 2400, 1920, 1080))
        assertEquals(FittedPictureSize(0, 0), fitPictureSize(0, 1080, 1920, 1080))
        assertEquals(FittedPictureSize(800, 600), fitPictureSize(800, 600, 0, 0))
    }

    @Test
    fun `initialPlayLayerFor opens gamepad only when virtual pad is bound to that PC`() {
        assertEquals(PlayLayer.GAMEPAD, initialPlayLayerFor("pc-1", mapOf(VIRTUAL_SLOT_ID to "pc-1")))
        assertEquals(PlayLayer.NONE, initialPlayLayerFor("pc-1", mapOf(VIRTUAL_SLOT_ID to "pc-2")))
        assertEquals(PlayLayer.NONE, initialPlayLayerFor("pc-1", mapOf("-1000" to "pc-1")))
    }

    @Test
    fun `isTerminalPictureEnding keeps restarted and sound endings open and closes other picture endings`() {
        assertFalse(isTerminalPictureEnding(null))
        assertFalse(isTerminalPictureEnding(EndedViewing(EndReason.RESTARTED, EndedPart.PICTURE, "steam", 1L)))
        assertFalse(isTerminalPictureEnding(EndedViewing(EndReason.TAKEN_OVER, EndedPart.SOUND, "steam", 2L)))
        assertTrue(isTerminalPictureEnding(EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "steam", 3L)))
        assertTrue(isTerminalPictureEnding(EndedViewing(EndReason.VIEWER_LOST, EndedPart.PICTURE, "steam", 4L)))
    }
}
