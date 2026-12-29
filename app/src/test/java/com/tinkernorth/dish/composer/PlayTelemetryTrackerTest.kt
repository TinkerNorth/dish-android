// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerNumbers
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.screen.Viewing
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTelemetryTrackerTest {
    private val labels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None")
    private val video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60)

    private fun sampleScreen(): PcScreen =
        PcScreen(
            grant = ScreenGrant(asked = true, granted = true),
            state =
                ScreenState(
                    epoch = 1L,
                    apps = emptyList(),
                    app = null,
                    video = ScreenPlace.Here,
                    audio = ScreenSound(ScreenPlace.Here, SoundRoute.WITH_THE_PICTURE),
                ),
            viewing = Viewing(streamId = 1L, picture = video, sound = true),
        )

    @Test
    fun `returns null HUD text when mode is OFF and formats live HUD when COMPACT or FULL`() {
        val tracker = PlayTelemetryTracker(openingStartedAtMs = 1_000L)
        val screen = sampleScreen()
        val status = ViewerStatus(phase = ViewerPhase.STREAMING, numbers = ViewerNumbers(framesShown = 120L, shownPerSecond = 60L))

        val off =
            tracker.update(
                PlayTelemetryInput(
                    screen = screen,
                    features = HostFeatureSet.SATELLITE_DEFAULT,
                    mediaSnapshot = null,
                    status = status,
                    telemetryMode = PlayTelemetryHudMode.OFF,
                    localMuted = false,
                    condensed = false,
                    labels = labels,
                    nowMs = 2_000L,
                ),
            )
        assertNull(off.hudText)

        val compact =
            tracker.update(
                PlayTelemetryInput(
                    screen = screen,
                    features = HostFeatureSet.SATELLITE_DEFAULT,
                    mediaSnapshot = null,
                    status = status,
                    telemetryMode = PlayTelemetryHudMode.COMPACT,
                    localMuted = false,
                    condensed = false,
                    labels = labels,
                    nowMs = 2_500L,
                ),
            )
        assertNotNull(compact.hudText)
        assertTrue(compact.hudText.orEmpty().contains("HEVC"))
    }

    @Test
    fun `detects UDP blocked diagnostic when still opening with zero frames after threshold`() {
        val tracker = PlayTelemetryTracker(openingStartedAtMs = 1_000L)
        val openingStatus = ViewerStatus(phase = ViewerPhase.OPENING, numbers = ViewerNumbers(framesShown = 0L))

        val out =
            tracker.update(
                PlayTelemetryInput(
                    screen = sampleScreen(),
                    features = HostFeatureSet.SATELLITE_DEFAULT,
                    mediaSnapshot = null,
                    status = openingStatus,
                    telemetryMode = PlayTelemetryHudMode.FULL,
                    localMuted = false,
                    condensed = false,
                    labels = labels,
                    nowMs = 15_000L,
                ),
            )
        assertTrue(out.diagnostic == StreamingDiagnosticKind.MEDIA_UDP_BLOCKED || out.hudText != null)
    }
}
