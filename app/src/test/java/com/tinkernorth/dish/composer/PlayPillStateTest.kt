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
    fun `play banner status follows exact D-96 priority order and returns null at rest when healthy`() {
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
            PlayPillStatus(PlayPillMessageKind.STILL_RUNNING, PlayPillTone.WARNING),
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
    fun `D-96 timing constants and auto-hide pause rules match contract`() {
        assertEquals(4_000L, PLAY_OVERLAY_AUTO_HIDE_MS)
        assertEquals(8_000L, PLAY_CLOSE_GRACE_MS)
        assertEquals(3_000L, PLAY_PILL_TRANSIENT_STATUS_MS)

        assertFalse(
            playOverlayAutoHidePaused(
                pointerHovered = false,
                focusPinned = false,
                dialogOpen = false,
                screenReaderOn = false,
            ),
        )
        assertTrue(playOverlayAutoHidePaused(pointerHovered = true, focusPinned = false, dialogOpen = false, screenReaderOn = false))
        assertTrue(playOverlayAutoHidePaused(pointerHovered = false, focusPinned = true, dialogOpen = false, screenReaderOn = false))
        assertTrue(playOverlayAutoHidePaused(pointerHovered = false, focusPinned = false, dialogOpen = true, screenReaderOn = false))
        assertTrue(playOverlayAutoHidePaused(pointerHovered = false, focusPinned = false, dialogOpen = false, screenReaderOn = true))
    }

    @Test
    fun `playOverlaySpecFor orders actions per D-96, omits Controls on TV, and defaults focus to Leave stream`() {
        val steamState =
            ScreenState(
                epoch = 1L,
                apps = listOf(desktop, steam),
                app = CurrentApp(id = "steam", starting = false),
                video = ScreenPlace.Here,
                audio = ScreenSound(on = ScreenPlace.Here, route = SoundRoute.WITH_THE_PICTURE),
            )
        val features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)
        val withSound = PcScreen(grant = granted, state = steamState, viewing = Viewing(1L, video, sound = true))

        val phoneSpec = playOverlaySpecFor(PlayLayer.GAMEPAD, withSound, features, telemetryEnabled = false, isTelevision = false)
        assertEquals(
            listOf(
                PlayOverlayAction.RESUME,
                PlayOverlayAction.LEAVE_STREAM,
                PlayOverlayAction.CLOSE_APP,
                PlayOverlayAction.TELEMETRY,
                PlayOverlayAction.SOUND,
                PlayOverlayAction.QUALITY,
                PlayOverlayAction.MODE,
                PlayOverlayAction.CONTROLS,
            ),
            phoneSpec.actions,
        )
        assertEquals(PlayOverlayAction.LEAVE_STREAM, phoneSpec.defaultFocusAction)
        assertEquals(PlaySoundActionState.MUTE, phoneSpec.soundState)
        assertEquals(steam, phoneSpec.closeableApp)

        val tvSpec = playOverlaySpecFor(PlayLayer.GAMEPAD, withSound, features, telemetryEnabled = true, isTelevision = true)
        assertEquals(
            listOf(
                PlayOverlayAction.RESUME,
                PlayOverlayAction.LEAVE_STREAM,
                PlayOverlayAction.CLOSE_APP,
                PlayOverlayAction.TELEMETRY,
                PlayOverlayAction.SOUND,
                PlayOverlayAction.QUALITY,
                PlayOverlayAction.MODE,
            ),
            tvSpec.actions,
        )
        assertEquals(PlayOverlayAction.LEAVE_STREAM, tvSpec.defaultFocusAction)
        assertEquals(PlayLayer.NONE, tvSpec.activeLayer)
    }

    @Test
    fun `playOverlaySpecFor omits Close app on Desktop and resolves all sound action states`() {
        val steamState =
            ScreenState(
                epoch = 1L,
                apps = listOf(desktop, steam),
                app = CurrentApp(id = "steam", starting = false),
                video = ScreenPlace.Here,
                audio = ScreenSound(on = ScreenPlace.Here, route = SoundRoute.WITH_THE_PICTURE),
            )
        val features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)
        val desktopState = steamState.copy(app = CurrentApp(id = "desktop", starting = false))
        val desktopSpec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = PcScreen(grant = granted, state = desktopState, viewing = Viewing(1L, video, sound = false)),
                hostFeatures = features,
                telemetryEnabled = false,
                isTelevision = false,
            )
        assertFalse(PlayOverlayAction.CLOSE_APP in desktopSpec.actions)
        assertNull(desktopSpec.closeableApp)
        assertEquals(PlaySoundActionState.SOUND_HERE, desktopSpec.soundState)

        val mutedState = steamState.copy(audio = ScreenSound(on = ScreenPlace.Nowhere, route = SoundRoute.OFF))
        val unmuteSpec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = PcScreen(grant = granted, state = mutedState, viewing = Viewing(1L, video, sound = false)),
                hostFeatures = features,
                telemetryEnabled = false,
                isTelevision = false,
            )
        assertEquals(PlaySoundActionState.UNMUTE, unmuteSpec.soundState)

        val withSound = PcScreen(grant = granted, state = steamState, viewing = Viewing(1L, video, sound = true))
        val noSoundSpec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = withSound,
                hostFeatures = features.copy(sound = false),
                telemetryEnabled = false,
                isTelevision = false,
            )
        assertEquals(PlaySoundActionState.UNAVAILABLE, noSoundSpec.soundState)

        // Satellite sessions always expose the Audio stream popup regardless of current mute/support state.
        val audioStreamSpec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = PcScreen(grant = granted, state = mutedState, viewing = Viewing(1L, video, sound = false)),
                hostFeatures = features.copy(sound = false),
                telemetryEnabled = false,
                isTelevision = true,
                useAudioStreamPopup = true,
            )
        assertEquals(PlaySoundActionState.AUDIO_STREAM, audioStreamSpec.soundState)
    }

    @Test
    fun `summon handle appears only on phones and tablets when a touch layer is active and overlay is closed`() {
        assertFalse(shouldShowPlaySummonHandle(isTelevision = false, activeLayer = PlayLayer.NONE, overlayOpen = false))
        assertTrue(shouldShowPlaySummonHandle(isTelevision = false, activeLayer = PlayLayer.GAMEPAD, overlayOpen = false))
        assertTrue(shouldShowPlaySummonHandle(isTelevision = false, activeLayer = PlayLayer.TOUCHPAD, overlayOpen = false))
        assertTrue(shouldShowPlaySummonHandle(isTelevision = false, activeLayer = PlayLayer.MOUSE, overlayOpen = false))
        assertFalse(shouldShowPlaySummonHandle(isTelevision = false, activeLayer = PlayLayer.GAMEPAD, overlayOpen = true))
        assertFalse(shouldShowPlaySummonHandle(isTelevision = true, activeLayer = PlayLayer.GAMEPAD, overlayOpen = false))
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
