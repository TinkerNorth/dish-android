// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayPillInput
import com.tinkernorth.dish.composer.PlayPillMenuSpec
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.ui.tv.TvGamepadNoticeGate
import com.tinkernorth.dish.ui.tv.TvPlayKeyAction
import com.tinkernorth.dish.ui.tv.TvPlayMenuRow
import com.tinkernorth.dish.ui.tv.classifyTvPlayKey
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode
import com.tinkernorth.dish.ui.tv.isTvPointerHoverEvent
import com.tinkernorth.dish.ui.tv.reconcileTvMenuFocus
import com.tinkernorth.dish.ui.tv.shouldSwallowTvPlayMotion
import com.tinkernorth.dish.ui.tv.tvPlayMenuRowsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPlaySurfaceKeysAndMenuTest {
    @Test
    fun `classifyTvPlayKey routes strictly by keyCode including Back and Stop and swallows every gamepad button`() {
        // Back and Media Stop ALWAYS leave, even if sent from a gamepad device (source is never checked).
        assertEquals(TvPlayKeyAction.LEAVE, classifyTvPlayKey(KeyEvent.KEYCODE_BACK))
        assertEquals(TvPlayKeyAction.LEAVE, classifyTvPlayKey(KeyEvent.KEYCODE_MEDIA_STOP))

        // Select / Menu open the TV pill menu.
        assertEquals(TvPlayKeyAction.OPEN_MENU, classifyTvPlayKey(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(TvPlayKeyAction.OPEN_MENU, classifyTvPlayKey(KeyEvent.KEYCODE_ENTER))
        assertEquals(TvPlayKeyAction.OPEN_MENU, classifyTvPlayKey(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertEquals(TvPlayKeyAction.OPEN_MENU, classifyTvPlayKey(KeyEvent.KEYCODE_MENU))

        // D-pad directions and media transport keys reveal the pill (never pause).
        val revealKeys =
            listOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_INFO,
            )
        revealKeys.forEach { code ->
            assertEquals("keyCode=$code should reveal pill", TvPlayKeyAction.REVEAL_PILL, classifyTvPlayKey(code))
        }

        // Every gamepad button (including B!) is swallowed so Android never converts B into Back.
        val gamepadKeys =
            listOf(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y,
                KeyEvent.KEYCODE_BUTTON_L1,
                KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_L2,
                KeyEvent.KEYCODE_BUTTON_R2,
                KeyEvent.KEYCODE_BUTTON_START,
                KeyEvent.KEYCODE_BUTTON_SELECT,
                KeyEvent.KEYCODE_BUTTON_THUMBL,
                KeyEvent.KEYCODE_BUTTON_THUMBR,
                KeyEvent.KEYCODE_BUTTON_MODE,
                KeyEvent.KEYCODE_BUTTON_1,
                KeyEvent.KEYCODE_BUTTON_16,
            )
        gamepadKeys.forEach { code ->
            assertTrue(isGamepadButtonKeyCode(code))
            assertEquals("keyCode=$code should swallow", TvPlayKeyAction.SWALLOW_GAMEPAD, classifyTvPlayKey(code))
        }

        // Volume and power pass through to the TV OS.
        val passThroughKeys =
            listOf(
                KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_VOLUME_MUTE,
                KeyEvent.KEYCODE_POWER,
                KeyEvent.KEYCODE_TV_POWER,
                KeyEvent.KEYCODE_HOME,
            )
        passThroughKeys.forEach { code ->
            assertEquals("keyCode=$code should pass through", TvPlayKeyAction.PASS_THROUGH, classifyTvPlayKey(code))
        }
    }

    @Test
    fun `joystick motion is swallowed while pointer hover reveals the pill`() {
        assertTrue(shouldSwallowTvPlayMotion(InputDevice.SOURCE_JOYSTICK))
        assertTrue(shouldSwallowTvPlayMotion(InputDevice.SOURCE_GAMEPAD))
        assertTrue(shouldSwallowTvPlayMotion(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD))
        assertFalse(shouldSwallowTvPlayMotion(InputDevice.SOURCE_MOUSE))

        assertTrue(isTvPointerHoverEvent(InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_HOVER_MOVE))
        assertTrue(isTvPointerHoverEvent(InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_HOVER_ENTER))
        assertFalse(isTvPointerHoverEvent(InputDevice.SOURCE_JOYSTICK, MotionEvent.ACTION_MOVE))
    }

    @Test
    fun `gamepad notice shows once per viewing and yields to higher priority pill statuses`() {
        val gate = TvGamepadNoticeGate()
        assertTrue(gate.consumeFirstNotice())
        assertFalse(gate.consumeFirstNotice())
        assertFalse(gate.consumeFirstNotice())

        val noticeStatus =
            playPillStatusFor(
                PlayPillInput(
                    hasShownFirstPicture = true,
                    viewerPhase = ViewerPhase.STREAMING,
                    hostHidesItsScreen = false,
                    closingActive = false,
                    stillRunningVisible = false,
                    soundFailedVisible = false,
                    soundOffVisible = false,
                    gamepadNoticeVisible = true,
                ),
            )
        assertEquals(PlayPillMessageKind.GAMEPAD_NOTICE, noticeStatus?.kind)
        assertEquals(PlayPillTone.MUTED, noticeStatus?.tone)

        val stallStatus =
            playPillStatusFor(
                PlayPillInput(
                    hasShownFirstPicture = true,
                    viewerPhase = ViewerPhase.STALLED,
                    hostHidesItsScreen = false,
                    closingActive = false,
                    stillRunningVisible = false,
                    soundFailedVisible = false,
                    soundOffVisible = false,
                    gamepadNoticeVisible = true,
                ),
            )
        assertEquals(PlayPillMessageKind.STOPPED_RESPONDING, stallStatus?.kind)
    }

    @Test
    fun `TV pill menu omits Controls, keeps Picture focusable, and reconciles focus as rows vanish`() {
        val steamApp = ScreenApp("bp", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = true)
        val fullSpec =
            PlayPillMenuSpec(
                activeLayer = PlayLayer.NONE,
                showSoundHere = true,
                soundHereEnabled = true,
                soundHereNotSupported = false,
                pictureFigures = "1920 × 1080 · 60 fps · 14 ms",
                closeableApp = steamApp,
            )
        val before = tvPlayMenuRowsFor(fullSpec)
        assertEquals(listOf(TvPlayMenuRow.SOUND_HERE, TvPlayMenuRow.PICTURE_FIGURES, TvPlayMenuRow.CLOSE_APP), before)

        val afterSoundReturns = tvPlayMenuRowsFor(fullSpec.copy(showSoundHere = false))
        assertEquals(listOf(TvPlayMenuRow.PICTURE_FIGURES, TvPlayMenuRow.CLOSE_APP), afterSoundReturns)
        assertEquals(
            TvPlayMenuRow.PICTURE_FIGURES,
            reconcileTvMenuFocus(before, afterSoundReturns, TvPlayMenuRow.SOUND_HERE),
        )

        val desktopOnly = tvPlayMenuRowsFor(fullSpec.copy(showSoundHere = false, closeableApp = null))
        assertEquals(listOf(TvPlayMenuRow.PICTURE_FIGURES), desktopOnly)
        assertEquals(
            TvPlayMenuRow.PICTURE_FIGURES,
            reconcileTvMenuFocus(afterSoundReturns, desktopOnly, TvPlayMenuRow.CLOSE_APP),
        )
    }
}
