// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlayPillInput
import com.tinkernorth.dish.composer.PlayPillMenuSpec
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.ui.tv.TvGamepadNoticeGate
import com.tinkernorth.dish.ui.tv.TvMenuKeyAction
import com.tinkernorth.dish.ui.tv.TvPlayKeyAction
import com.tinkernorth.dish.ui.tv.TvPlayMenuRow
import com.tinkernorth.dish.ui.tv.classifyTvMenuKey
import com.tinkernorth.dish.ui.tv.classifyTvPlayKey
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode
import com.tinkernorth.dish.ui.tv.isTvPointerHoverEvent
import com.tinkernorth.dish.ui.tv.isTvRemoteControlKey
import com.tinkernorth.dish.ui.tv.nextTvOverlayAction
import com.tinkernorth.dish.ui.tv.reconcileTvMenuFocus
import com.tinkernorth.dish.ui.tv.tvOverlayActionsFor
import com.tinkernorth.dish.ui.tv.tvPlayMenuRowsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPlaySurfaceKeysAndMenuTest {
    @Test
    fun `classifyTvPlayKey summons Command Overlay on Back, Select, Menu, Guide, and D-pad, leaves only on Media Stop`() {
        assertEquals(TvPlayKeyAction.LEAVE, classifyTvPlayKey(KeyEvent.KEYCODE_MEDIA_STOP))

        val summonKeys =
            listOf(
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_GUIDE,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_INFO,
            )
        summonKeys.forEach { code ->
            assertEquals("keyCode=$code should summon overlay", TvPlayKeyAction.SUMMON_OVERLAY, classifyTvPlayKey(code))
        }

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
    fun `classifyTvMenuKey closes overlay on Back or B, activates on A, leaves on Media Stop, moves focus on D-pad`() {
        assertEquals(TvMenuKeyAction.CLOSE_MENU, classifyTvMenuKey(KeyEvent.KEYCODE_BACK))
        assertEquals(TvMenuKeyAction.CLOSE_MENU, classifyTvMenuKey(KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(TvMenuKeyAction.ACTIVATE, classifyTvMenuKey(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(TvMenuKeyAction.LEAVE_SURFACE, classifyTvMenuKey(KeyEvent.KEYCODE_MEDIA_STOP))
        assertEquals(TvMenuKeyAction.MOVE_FOCUS, classifyTvMenuKey(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(TvMenuKeyAction.MOVE_FOCUS, classifyTvMenuKey(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(TvMenuKeyAction.PASS_THROUGH, classifyTvMenuKey(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test
    fun `classifyTvPlayKey forwards every gamepad button and gamepad D-pad cleanly on TV per D-97`() {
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
            assertEquals("keyCode=$code should forward", TvPlayKeyAction.FORWARD_GAMEPAD, classifyTvPlayKey(code))
        }
        assertEquals(
            TvPlayKeyAction.FORWARD_GAMEPAD,
            classifyTvPlayKey(KeyEvent.KEYCODE_DPAD_UP, source = InputDevice.SOURCE_GAMEPAD),
        )
        assertEquals(
            TvPlayKeyAction.SUMMON_OVERLAY,
            classifyTvPlayKey(KeyEvent.KEYCODE_DPAD_UP, source = InputDevice.SOURCE_DPAD),
        )
    }

    @Test
    fun `isTvRemoteControlKey separates TV remote navigation from physical USB or Bluetooth keyboards`() {
        val remoteKeys =
            listOf(
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_GUIDE,
                KeyEvent.KEYCODE_MEDIA_STOP,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_VOLUME_UP,
            )
        remoteKeys.forEach { code -> assertTrue("remote key $code", isTvRemoteControlKey(code)) }

        val keyboardKeys =
            listOf(
                KeyEvent.KEYCODE_W,
                KeyEvent.KEYCODE_A,
                KeyEvent.KEYCODE_S,
                KeyEvent.KEYCODE_D,
                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_SHIFT_LEFT,
                KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_F1,
            )
        keyboardKeys.forEach { code -> assertFalse("keyboard key $code", isTvRemoteControlKey(code)) }
    }

    @Test
    fun `pointer hover events are detected cleanly without intercepting joystick motion`() {
        assertTrue(isTvPointerHoverEvent(InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_HOVER_MOVE))
        assertTrue(isTvPointerHoverEvent(InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_HOVER_ENTER))
        assertFalse(isTvPointerHoverEvent(InputDevice.SOURCE_JOYSTICK, MotionEvent.ACTION_MOVE))
    }

    @Test
    fun `gamepad notice shows once per viewing and yields to higher priority banner statuses`() {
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
    fun `TV Command Overlay omits Controls, focuses Leave stream first, and clamps D-pad Left Right cleanly`() {
        val steamApp = ScreenApp("bp", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = true)
        val spec =
            PlayOverlaySpec(
                actions =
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
                defaultFocusAction = PlayOverlayAction.LEAVE_STREAM,
                activeLayer = PlayLayer.NONE,
                telemetryEnabled = false,
                soundState = PlaySoundActionState.MUTE,
                closeableApp = steamApp,
            )
        val actions = tvOverlayActionsFor(spec)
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
            actions,
        )
        assertEquals(PlayOverlayAction.RESUME, nextTvOverlayAction(actions, PlayOverlayAction.LEAVE_STREAM, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(PlayOverlayAction.RESUME, nextTvOverlayAction(actions, PlayOverlayAction.RESUME, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(PlayOverlayAction.CLOSE_APP, nextTvOverlayAction(actions, PlayOverlayAction.LEAVE_STREAM, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(PlayOverlayAction.QUALITY, nextTvOverlayAction(actions, PlayOverlayAction.SOUND, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(PlayOverlayAction.MODE, nextTvOverlayAction(actions, PlayOverlayAction.QUALITY, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(PlayOverlayAction.MODE, nextTvOverlayAction(actions, PlayOverlayAction.MODE, KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun `legacy TV menu focus reconciliation remains deterministic`() {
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
        val afterSoundReturns = tvPlayMenuRowsFor(fullSpec.copy(showSoundHere = false))
        assertEquals(
            TvPlayMenuRow.PICTURE_FIGURES,
            reconcileTvMenuFocus(before, afterSoundReturns, TvPlayMenuRow.SOUND_HERE),
        )
    }
}
