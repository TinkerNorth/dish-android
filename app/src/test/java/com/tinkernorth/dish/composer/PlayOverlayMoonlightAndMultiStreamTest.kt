// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode
import com.tinkernorth.dish.ui.screens.inputPolicyLabelRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayOverlayMoonlightAndMultiStreamTest {
    @Test
    fun `Moonlight PlayOverlayMediaSnapshot exposes Close app, Telemetry, and Sound without PcScreen`() {
        val mlApp = ScreenApp(id = "42", kind = ScreenAppKind.OTHER, name = "Elden Ring", running = true)
        val mlVideo = StreamVideo(codec = VideoCodec.HEVC, width = 1920, height = 1080, fps = 60)
        val spec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = null,
                hostFeatures = null,
                telemetryEnabled = true,
                isTelevision = false,
                telemetryMode = PlayTelemetryHudMode.COMPACT,
                useAudioStreamPopup = false,
                mediaSnapshot =
                    PlayOverlayMediaSnapshot(
                        video = mlVideo,
                        runningApp = mlApp,
                        soundActive = true,
                    ),
            )
        assertEquals(mlApp, spec.closeableApp)
        assertEquals(PlaySoundActionState.MUTE, spec.soundState)
        assertTrue(PlayOverlayAction.CLOSE_APP in spec.actions)
        assertTrue(PlayOverlayAction.TELEMETRY in spec.actions)
        assertTrue(PlayOverlayAction.SOUND in spec.actions)
        assertFalse(PlayOverlayAction.MOVE_SCREEN in spec.actions)
        assertFalse(PlayOverlayAction.VIEWERS in spec.actions)
    }

    @Test
    fun `Satellite v8 PlayOverlay includes MOVE_SCREEN and VIEWERS when enabled`() {
        val spec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = null,
                hostFeatures = null,
                telemetryEnabled = false,
                isTelevision = false,
                telemetryMode = PlayTelemetryHudMode.OFF,
                useAudioStreamPopup = true,
                multiStream = PlayOverlayMultiStreamFlags(canMoveScreen = true, showViewers = true),
            )
        assertTrue(PlayOverlayAction.MOVE_SCREEN in spec.actions)
        assertTrue(PlayOverlayAction.VIEWERS in spec.actions)
        assertEquals(PlaySoundActionState.AUDIO_STREAM, spec.soundState)
    }

    @Test
    fun `InputControlMode maps to exact canonical policy string resources`() {
        assertEquals(R.string.policy_interactive, inputPolicyLabelRes(InputControlMode.INTERACTIVE))
        assertEquals(R.string.policy_gamepad_only, inputPolicyLabelRes(InputControlMode.GAMEPAD_ONLY))
        assertEquals(R.string.policy_view_only, inputPolicyLabelRes(InputControlMode.VIEW_ONLY))
    }
}
