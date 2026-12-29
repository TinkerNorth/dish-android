// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ChromaSubsampling
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrPreference
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerNumbers
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.model.clampStreamBitrateMbps
import com.tinkernorth.dish.core.model.nextPlayTelemetryHudMode
import com.tinkernorth.dish.core.model.streamAudioChannelsPreferenceOf
import com.tinkernorth.dish.core.model.streamCodecPreferenceOf
import com.tinkernorth.dish.core.model.streamFramePacingOf
import com.tinkernorth.dish.core.model.streamHdrPreferenceOf
import com.tinkernorth.dish.core.model.streamResolutionPresetOf
import com.tinkernorth.dish.core.net.buildWakeOnLanPacket
import com.tinkernorth.dish.core.net.directedBroadcastForIpv4
import com.tinkernorth.dish.core.net.normalizeMacAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeOnLanQuickSettingsAndDiagnosticsTest {
    @Test
    fun `Wake-on-LAN builds valid 102-byte magic packet and directed IPv4 broadcast`() {
        assertEquals("AA:BB:CC:DD:EE:FF", normalizeMacAddress("aa-bb-cc-dd-ee-ff"))

        val packet = buildWakeOnLanPacket("aa-bb-cc-dd-ee-ff")!!
        assertEquals(102, packet.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), packet[i])
        for (rep in 0 until 16) {
            val base = 6 + rep * 6
            assertEquals(0xAA.toByte(), packet[base])
            assertEquals(0xFF.toByte(), packet[base + 5])
        }
        assertNull(buildWakeOnLanPacket("not-a-mac"))
        assertEquals("192.168.1.255", directedBroadcastForIpv4("192.168.1.42"))
        assertNull(directedBroadcastForIpv4("8.8.8.8"))
        assertNull(directedBroadcastForIpv4("fe80::1"))
    }

    @Test
    fun `StreamQuickSettings defaults to Auto, clamps bitrate, and parses wire presets cleanly`() {
        val def = StreamQuickSettings()
        assertTrue(def.isAllAuto)
        assertEquals(STREAM_BITRATE_AUTO_MBPS, def.bitrateMbps)

        val custom =
            StreamQuickSettings(
                resolution = StreamResolutionPreset.UHD_4K,
                bitrateMbps = clampStreamBitrateMbps(999),
                hdr = StreamHdrPreference.OFF,
                pacing = StreamFramePacing.LOWEST_LATENCY,
                codec = StreamCodecPreference.AV1,
                audioChannels = StreamAudioChannelsPreference.SURROUND_71,
            )
        assertFalse(custom.isAllAuto)
        assertEquals(250, custom.bitrateMbps)
        assertEquals(5, clampStreamBitrateMbps(1))
        assertEquals(STREAM_BITRATE_AUTO_MBPS, clampStreamBitrateMbps(0))
        assertEquals(StreamResolutionPreset.UHD_4K, streamResolutionPresetOf("4k"))
        assertEquals(StreamHdrPreference.OFF, streamHdrPreferenceOf("off"))
        assertEquals(StreamFramePacing.SMOOTH, streamFramePacingOf("smooth"))
        assertEquals(StreamCodecPreference.AV1, streamCodecPreferenceOf("av1"))
        assertEquals(StreamAudioChannelsPreference.SURROUND_71, streamAudioChannelsPreferenceOf("7.1"))
    }

    @Test
    fun `Telemetry HUD cycles Off Compact Full and formats AV1 HDR10 4-4-4 and 5-1 surround`() {
        assertEquals(PlayTelemetryHudMode.COMPACT, nextPlayTelemetryHudMode(PlayTelemetryHudMode.OFF))
        assertEquals(PlayTelemetryHudMode.FULL, nextPlayTelemetryHudMode(PlayTelemetryHudMode.COMPACT))
        assertEquals(PlayTelemetryHudMode.OFF, nextPlayTelemetryHudMode(PlayTelemetryHudMode.FULL))

        val labels = PlayHudLabels("Virtual", "Mirror", "Sound on", "Sound off", "Elsewhere", "No sound")
        val av1 =
            StreamVideo(
                codec = VideoCodec.AV1,
                width = 3840,
                height = 2160,
                fps = 120,
                hdr = StreamHdrProfile.HDR10,
                chroma = ChromaSubsampling.YUV_444,
            )
        val status =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                numbers = ViewerNumbers(shownPerSecond = 120, bitsPerSecond = 85_000_000L, latencyUs = 9_000L),
                hdr10Active = true,
            )
        val compact =
            formatPlayTelemetryHud(
                video = av1,
                captureStrategy = "virtual",
                status = status,
                lossPercent = 0.0,
                audioState = PlayHudAudioState.SOUND_ON,
                labels = labels,
                mode = PlayTelemetryHudMode.COMPACT,
                audioChannels = 6,
            )
        assertEquals(
            "3840\u00D72160 \u00B7 120 fps \u00B7 AV1 \u00B7 HDR10 \u00B7 4:4:4 \u00B7 Virtual\n9 ms \u00B7 85.0 Mbps \u00B7 0.0% loss",
            compact,
        )

        val full =
            formatPlayTelemetryHud(
                video = av1,
                captureStrategy = "virtual",
                status = status,
                lossPercent = 0.0,
                audioState = PlayHudAudioState.SOUND_ON,
                labels = labels,
                mode = PlayTelemetryHudMode.FULL,
                audioChannels = 6,
            )
        assertTrue(full.contains("AV1 \u00B7 HDR10 \u00B7 4:4:4 \u00B7 Virtual"))
        assertTrue(full.contains("Sound on (5.1)"))
    }

    @Test
    fun `Streaming diagnostics detect UDP block, headless monitor, sustained Wi-Fi loss, and decoder failure`() {
        val tracker = CongestionWindowTracker(lossThresholdPercent = 5.0, sustainedMs = 5_000L)
        assertFalse(tracker.update(nowMs = 1_000L, lossPercent = 8.0))
        assertFalse(tracker.update(nowMs = 5_500L, lossPercent = 8.0))
        assertTrue(tracker.update(nowMs = 6_000L, lossPercent = 8.0))
        assertFalse(tracker.update(nowMs = 6_500L, lossPercent = 1.0))

        assertEquals(
            StreamingDiagnosticKind.DECODER_FAILED_FALLBACK_H264,
            diagnoseStreamingIssue(ViewerStatus(ViewerPhase.STREAMING, decoderSpent = true), VideoCodec.AV1, 1000L, false),
        )
        assertEquals(
            StreamingDiagnosticKind.HEADLESS_MONITOR_OFF,
            diagnoseStreamingIssue(ViewerStatus(ViewerPhase.ENDED, endReason = EndReason.CAPTURE_FAILED), VideoCodec.HEVC, 1000L, false),
        )
        assertEquals(
            StreamingDiagnosticKind.MEDIA_UDP_BLOCKED,
            diagnoseStreamingIssue(ViewerStatus(ViewerPhase.OPENING), VideoCodec.HEVC, 4_500L, false),
        )
        assertEquals(
            StreamingDiagnosticKind.WIFI_CONGESTION,
            diagnoseStreamingIssue(ViewerStatus(ViewerPhase.STREAMING), VideoCodec.HEVC, 10_000L, true),
        )
    }
}
