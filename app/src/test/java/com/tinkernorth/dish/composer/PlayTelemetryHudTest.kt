// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.jni.ScreenNative
import com.tinkernorth.dish.core.model.CLOSE_STATE_STILL_RUNNING
import com.tinkernorth.dish.core.model.HostDisplayStrategy
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStateDto
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerNumbers
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.model.Viewing
import com.tinkernorth.dish.core.model.classifyAudioReconfigurePath
import com.tinkernorth.dish.core.model.resolveStreamSettings
import com.tinkernorth.dish.core.model.screenStateOf
import com.tinkernorth.dish.core.model.toAudioConfig
import com.tinkernorth.dish.core.model.toWireQuickSettings
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.source.screen.viewerStatusOf
import com.tinkernorth.dish.source.store.PersistedStreamOverrideDto
import com.tinkernorth.dish.source.store.streamSettingsJson
import com.tinkernorth.dish.source.store.toPersistedDto
import com.tinkernorth.dish.source.store.toStreamSettingsOverride
import com.tinkernorth.dish.ui.main.defaultOpusBitrateKbps
import com.tinkernorth.dish.ui.main.formatOpusAudioLine
import com.tinkernorth.dish.ui.main.framesToMsRounded
import com.tinkernorth.dish.ui.screens.estimateSatelliteAutoBitrateRange
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTelemetryHudTest {
    private val labels =
        PlayHudLabels(
            virtualStrategy = "Virtual",
            mirrorStrategy = "Mirror",
            soundOn = "Sound on",
            soundOff = "Sound off",
            soundElsewhere = "Sound elsewhere",
            noSound = "No sound",
        )

    private val hevc1080 = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60)

    @Test
    fun `full 4-line HUD formats resolution, codec strategy, latency breakdown, and bitrate loss audio`() {
        val status =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                endReason = null,
                decoderSpent = false,
                hostHidesItsScreen = false,
                numbers =
                    ViewerNumbers(
                        framesShown = 600,
                        framesLost = 0,
                        shownPerSecond = 60,
                        bitsPerSecond = 24_500_000L,
                        latencyUs = 14_000L,
                        roundTripUs = 2_000L,
                        decodeUs = 3_000L,
                    ),
            )
        val formatted =
            formatPlayTelemetryHud(
                video = hevc1080,
                captureStrategy = "virtual",
                status = status,
                lossPercent = 0.0,
                audioState = PlayHudAudioState.SOUND_ON,
                labels = labels,
                condensed = false,
            )
        val expected =
            "1920\u00D71080 \u00B7 60 fps\n" +
                "HEVC \u00B7 Virtual\n" +
                "14 ms \u00B7 RTT 2 ms \u00B7 dec 3 ms\n" +
                "24.5 Mbps \u00B7 0.0% loss \u00B7 Sound on"
        assertEquals(expected, formatted)
    }

    @Test
    fun `condensed 2-line portrait HUD and unmeasured latency sub-fields omit missing fields cleanly`() {
        val status =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                endReason = null,
                decoderSpent = false,
                hostHidesItsScreen = false,
                numbers =
                    ViewerNumbers(
                        framesShown = 120,
                        framesLost = 1,
                        shownPerSecond = 59,
                        bitsPerSecond = 12_000_000L,
                        latencyUs = 18_000L,
                        roundTripUs = null,
                        decodeUs = 0L,
                    ),
            )
        val fullMissing =
            formatPlayTelemetryHud(
                video = StreamVideo(VideoCodec.H264, 1280, 720, 60),
                captureStrategy = null,
                status = status,
                lossPercent = 1.5,
                audioState = PlayHudAudioState.SOUND_OFF,
                labels = labels,
                condensed = false,
            )
        assertEquals(
            "1280\u00D7720 \u00B7 59 fps\nH.264\n18 ms\n12.0 Mbps \u00B7 1.5% loss \u00B7 Sound off",
            fullMissing,
        )

        val condensed =
            formatPlayTelemetryHud(
                video = hevc1080,
                captureStrategy = "mirror",
                status = status,
                lossPercent = 0.5,
                audioState = PlayHudAudioState.SOUND_ELSEWHERE,
                labels = labels,
                condensed = true,
            )
        assertEquals(
            "1920\u00D71080 \u00B7 59 fps \u00B7 HEVC \u00B7 Mirror\n18 ms \u00B7 12.0 Mbps \u00B7 0.5% loss \u00B7 Sound elsewhere",
            condensed,
        )
    }

    @Test
    fun `compact HUD includes resolution, fps, codec, and strategy on line 1 and latency, bitrate, loss on line 2`() {
        val status =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                endReason = null,
                decoderSpent = false,
                hostHidesItsScreen = false,
                numbers =
                    ViewerNumbers(
                        framesShown = 120,
                        framesLost = 0,
                        shownPerSecond = 20,
                        bitsPerSecond = 100_000L,
                        latencyUs = 2_000L,
                    ),
            )
        val compact =
            formatPlayTelemetryHud(
                video = StreamVideo(VideoCodec.H264, 320, 240, 20),
                captureStrategy = "virtual",
                status = status,
                lossPercent = 0.0,
                audioState = PlayHudAudioState.SOUND_ON,
                labels = labels,
                mode = PlayTelemetryHudMode.COMPACT,
            )
        assertEquals(
            "320\u00D7240 \u00B7 20 fps \u00B7 H.264 \u00B7 Virtual\n2 ms \u00B7 0.1 Mbps \u00B7 0.0% loss",
            compact,
        )
        assertEquals(
            "",
            formatPlayTelemetryHud(
                video = hevc1080,
                captureStrategy = "virtual",
                status = status,
                lossPercent = 0.0,
                audioState = PlayHudAudioState.SOUND_ON,
                labels = labels,
                mode = PlayTelemetryHudMode.OFF,
            ),
        )
    }

    @Test
    fun `TelemetryLossWindow tracks rolling 2 s frame-loss percentage and recovers after burst`() {
        val window = TelemetryLossWindow(windowMs = 2_000L)
        assertEquals(0.0, window.recordAndPercent(nowMs = 0L, framesShown = 100L, framesLost = 0L), 0.001)
        // +90 shown, +10 lost -> 10% loss
        assertEquals(10.0, window.recordAndPercent(nowMs = 500L, framesShown = 190L, framesLost = 10L), 0.01)
        // After 2.5 s with clean delivery, burst falls outside rolling 2 s window.
        assertEquals(0.0, window.recordAndPercent(nowMs = 3_000L, framesShown = 340L, framesLost = 10L), 0.001)
        // Counter reset on stream replace resets cleanly without negative numbers.
        assertEquals(0.0, window.recordAndPercent(nowMs = 3_500L, framesShown = 10L, framesLost = 0L), 0.001)
    }

    @Test
    fun `resolvePlayHudAudioState distinguishes sound on, off, elsewhere, and unsupported`() {
        val features = HostFeatureSet.SATELLITE_DEFAULT.copy(sound = true)
        val granted = ScreenGrant(asked = true, granted = true)
        val onScreen =
            PcScreen(
                grant = granted,
                state = ScreenState(epoch = 1L, audio = ScreenSound(ScreenPlace.Here, SoundRoute.WITH_THE_PICTURE)),
                viewing = Viewing(1L, hevc1080, sound = true),
            )
        assertEquals(PlayHudAudioState.SOUND_ON, resolvePlayHudAudioState(onScreen, features))
        assertEquals(PlayHudAudioState.SOUND_OFF, resolvePlayHudAudioState(onScreen, features, localMuted = true))
        assertEquals(PlayHudAudioState.NO_SOUND, resolvePlayHudAudioState(onScreen, features.copy(sound = false)))

        val elsewhere =
            PcScreen(
                grant = granted,
                state = ScreenState(epoch = 1L, audio = ScreenSound(ScreenPlace.AnotherDevice, SoundRoute.ONE_DEVICE)),
                viewing = Viewing(1L, hevc1080, sound = false),
            )
        assertEquals(PlayHudAudioState.SOUND_ELSEWHERE, resolvePlayHudAudioState(elsewhere, features))

        val off =
            PcScreen(
                grant = granted,
                state = ScreenState(epoch = 1L, audio = ScreenSound(ScreenPlace.Nowhere, SoundRoute.OFF)),
                viewing = Viewing(1L, hevc1080, sound = false),
            )
        assertEquals(PlayHudAudioState.SOUND_OFF, resolvePlayHudAudioState(off, features))
    }

    @Test
    fun `CloseApp route appends force query flag and ScreenWire parses captureStrategy and closeState`() {
        assertEquals("/api/screen/apps/steamBigPicture", ScreenRoute.CloseApp("steamBigPicture").path)
        assertEquals("/api/screen/apps/steamBigPicture?force=true", ScreenRoute.CloseApp("steamBigPicture", force = true).path)

        val json = Json { ignoreUnknownKeys = true }
        val payload =
            """
            {
              "epoch": 7,
              "apps": [
                {"id": "steam", "kind": "steamBigPicture", "name": "Steam Big Picture", "running": true, "closing": false, "closeState": "stillRunning"},
                {"id": "desktop", "kind": "desktop", "name": "Desktop", "running": false}
              ],
              "stream": {
                "id": 42,
                "port": 9900,
                "salt": "00112233445566778899aabbccddeeff",
                "viewerTag": "0123456789abcdef",
                "aead": "chacha20poly1305",
                "video": {"codec": "hevc", "width": 1920, "height": 1080, "fps": 60},
                "maxFrameBytes": 1048576,
                "captureStrategy": "virtual"
              }
            }
            """.trimIndent()
        val parsed = screenStateOf(json.decodeFromString(ScreenStateDto.serializer(), payload))
        assertEquals(CLOSE_STATE_STILL_RUNNING, parsed.apps[0].closeState)
        assertTrue(parsed.apps[0].isStillRunning)
        assertFalse(parsed.apps[1].isStillRunning)
        assertEquals("virtual", parsed.stream?.captureStrategy)
        assertNull(parsed.apps[1].closeState)
    }

    @Test
    fun `resolvePlayHudCaptureStrategy prefers captureStrategy and falls back to D-95 HostDisplayStrategy`() {
        val baseStream =
            ScreenStream(
                id = 1L,
                port = 9900,
                saltHex = "00".repeat(16),
                viewerTag = "0123456789abcdef",
                cipher = MediaCipher.AES_256_GCM,
                video = hevc1080.copy(displayMode = HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE),
                hasSound = true,
                reportEveryFrames = 1,
                maxFrameBytes = 1_000_000,
            )
        assertEquals("virtual", resolvePlayHudCaptureStrategy(baseStream, null))
        assertEquals("mirror", resolvePlayHudCaptureStrategy(baseStream.copy(captureStrategy = "mirror"), null))
        val mirrorPipeline =
            HostFeatureSet.SATELLITE_DEFAULT.copy(
                screenPipeline = HostScreenPipeline(displayStrategyActive = HostDisplayStrategy.PHYSICAL_MIRROR),
            )
        assertEquals("mirror", resolvePlayHudCaptureStrategy(baseStream.copy(video = hevc1080), mirrorPipeline))
        assertNull(resolvePlayHudCaptureStrategy(baseStream.copy(video = hevc1080), null))
    }

    @Test
    fun `estimateSatelliteAutoBitrateRange mirrors Satellite pickRates across resolutions and codecs`() {
        val uhdHevc =
            estimateSatelliteAutoBitrateRange(
                3840,
                2160,
                60,
                StreamCodecPreference.HEVC,
                av1Supported = false,
                hevcSupported = true,
            )
        assertEquals(2, uhdHevc.floorMbps)
        assertEquals(55, uhdHevc.startMbps)
        assertEquals(150, uhdHevc.ceilingMbps)

        val fhdHevc =
            estimateSatelliteAutoBitrateRange(
                1920,
                1080,
                60,
                StreamCodecPreference.AUTO,
                av1Supported = false,
                hevcSupported = true,
            )
        assertEquals(14, fhdHevc.startMbps)
        assertEquals(42, fhdHevc.ceilingMbps)

        val uhdAv1 =
            estimateSatelliteAutoBitrateRange(
                3840,
                2160,
                60,
                StreamCodecPreference.AUTO,
                av1Supported = true,
                hevcSupported = true,
            )
        assertEquals(45, uhdAv1.startMbps)
        assertEquals(135, uhdAv1.ceilingMbps)
    }

    @Test
    fun `soundStrategy wire, persistence, live reconfigure path, and audio telemetry slots work end to end`() {
        val base = StreamQuickSettings()
        val virtual = base.copy(soundStrategy = StreamSoundStrategyPreference.VIRTUAL)
        assertEquals(
            LiveReconfigurePath.FAST_PATH_1_ATOMIC,
            classifyAudioReconfigurePath(
                base.toAudioConfig(),
                virtual.toAudioConfig(),
                isMoonlight = false,
                liveAudioSwitchSupported = false,
            ),
        )
        assertEquals(
            LiveReconfigurePath.NONE,
            classifyAudioReconfigurePath(
                base.toAudioConfig(),
                virtual.toAudioConfig(),
                isMoonlight = true,
                liveAudioSwitchSupported = false,
            ),
        )

        val override = StreamSettingsOverride(soundStrategy = StreamSoundStrategyPreference.SHARED)
        val encoded = streamSettingsJson.encodeToString(PersistedStreamOverrideDto.serializer(), override.toPersistedDto())
        val roundTripped =
            streamSettingsJson
                .decodeFromString(PersistedStreamOverrideDto.serializer(), encoded)
                .toStreamSettingsOverride()
        assertEquals(StreamSoundStrategyPreference.SHARED, roundTripped.soundStrategy)

        val resolved = resolveStreamSettings(global = base, liveSession = override)
        assertEquals("loopback_shared", resolved.toWireQuickSettings(includeAutoResets = true).soundStrategy)
        assertEquals("auto", resolveStreamSettings(global = base).toWireQuickSettings(includeAutoResets = true).soundStrategy)

        val reading = LongArray(ScreenNative.SLOT_COUNT)
        reading[ScreenNative.SLOT_PHASE] = ViewerPhase.STREAMING.ordinal.toLong()
        reading[ScreenNative.SLOT_SOUND_PLAYING] = 1L
        reading[ScreenNative.SLOT_SOUND_CHANNELS] = 6L
        reading[ScreenNative.SLOT_SOUND_WAITING_FRAMES] = 720L
        reading[ScreenNative.SLOT_SOUND_WANTED_FRAMES] = 720L
        reading[ScreenNative.SLOT_SOUND_BURST_FRAMES] = 192L
        reading[ScreenNative.SLOT_SOUND_TIMES_DRY] = 2L
        val status = viewerStatusOf(reading, "c2.nvidia.hevc")
        assertTrue(status.numbers.soundPlaying)
        assertEquals(6, status.numbers.soundChannels)
        assertEquals(720, status.numbers.soundWaitingFrames)
        assertEquals(720, status.numbers.soundWantedFrames)
        assertEquals(192, status.numbers.soundBurstFrames)
        assertEquals(2, status.numbers.soundTimesDry)

        assertEquals(256, defaultOpusBitrateKbps(6))
        assertEquals(320, defaultOpusBitrateKbps(8))
        assertEquals("Opus \u00B7 48 kHz \u00B7 5.1 \u00B7 256 kbps", formatOpusAudioLine(6, 256))
        assertEquals(15, framesToMsRounded(720))
    }
}
