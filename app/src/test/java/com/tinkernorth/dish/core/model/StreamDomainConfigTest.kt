// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamDomainConfigTest {
    @Test
    fun `VideoStreamConfig isAllAuto detects every single non-default knob and normalizes bounds`() {
        val auto = VideoStreamConfig()
        assertTrue(auto.isAllAuto)
        assertFalse(auto.copy(resolution = StreamResolutionPreset.FHD_1080).isAllAuto)
        assertFalse(auto.copy(refreshRateHz = 60).isAllAuto)
        assertFalse(auto.copy(hdr = StreamHdrPreference.ON).isAllAuto)
        assertFalse(auto.copy(bitrateMbps = 50).isAllAuto)
        assertFalse(auto.copy(pacing = StreamFramePacing.LOWEST_LATENCY).isAllAuto)
        assertFalse(auto.copy(codec = StreamCodecPreference.HEVC).isAllAuto)
        assertFalse(auto.copy(chroma = StreamChromaPreference.YUV_444).isAllAuto)
        assertFalse(auto.copy(displayStrategy = StreamDisplayStrategyPreference.VIRTUAL).isAllAuto)
        assertFalse(auto.copy(sessionMode = StreamSessionModePreference.GAME).isAllAuto)

        val clamped = auto.copy(refreshRateHz = 9999, bitrateMbps = 9999).normalized()
        assertEquals(clampStreamRefreshHz(9999), clamped.refreshRateHz)
        assertEquals(clampStreamBitrateMbps(9999), clamped.bitrateMbps)
    }

    @Test
    fun `VideoStreamOverride counts every non-null knob, normalizes, and merges cleanly over base`() {
        assertTrue(VideoStreamOverride.EMPTY.isEmpty)
        assertEquals(0, VideoStreamOverride.EMPTY.overrideCount)
        assertFalse(VideoStreamOverride.ALL_AUTO.isEmpty)
        assertEquals(9, VideoStreamOverride.ALL_AUTO.overrideCount)

        val base =
            VideoStreamOverride(
                resolution = StreamResolutionPreset.FHD_1080,
                refreshRateHz = 60,
                hdr = StreamHdrPreference.OFF,
                bitrateMbps = 30,
                pacing = StreamFramePacing.SMOOTH,
                codec = StreamCodecPreference.H264,
                chroma = StreamChromaPreference.YUV_420,
                displayStrategy = StreamDisplayStrategyPreference.PHYSICAL,
                sessionMode = StreamSessionModePreference.DESKTOP,
            )
        val top = VideoStreamOverride(resolution = StreamResolutionPreset.UHD_4K, bitrateMbps = 9999, refreshRateHz = 9999)
        val merged = top.normalized().mergedOver(base)
        assertEquals(StreamResolutionPreset.UHD_4K, merged.resolution)
        assertEquals(clampStreamRefreshHz(9999), merged.refreshRateHz)
        assertEquals(clampStreamBitrateMbps(9999), merged.bitrateMbps)
        assertEquals(StreamHdrPreference.OFF, merged.hdr)
        assertEquals(StreamFramePacing.SMOOTH, merged.pacing)
        assertEquals(StreamCodecPreference.H264, merged.codec)
        assertEquals(StreamChromaPreference.YUV_420, merged.chroma)
        assertEquals(StreamDisplayStrategyPreference.PHYSICAL, merged.displayStrategy)
        assertEquals(StreamSessionModePreference.DESKTOP, merged.sessionMode)
        assertEquals(VideoStreamOverride.EMPTY, VideoStreamOverride.EMPTY.normalized())
    }

    @Test
    fun `AudioStreamConfig and AudioStreamOverride handle defaults, non-auto knobs, and merges`() {
        val auto = AudioStreamConfig()
        assertTrue(auto.isAllAuto)
        assertFalse(auto.copy(channels = StreamAudioChannelsPreference.SURROUND_51).isAllAuto)
        assertFalse(auto.copy(soundStrategy = StreamSoundStrategyPreference.SHARED).isAllAuto)

        assertTrue(AudioStreamOverride.EMPTY.isEmpty)
        val base = AudioStreamOverride(StreamAudioChannelsPreference.STEREO, StreamSoundStrategyPreference.VIRTUAL)
        val top = AudioStreamOverride(channels = StreamAudioChannelsPreference.SURROUND_71)
        assertFalse(top.isEmpty)
        assertEquals(
            AudioStreamOverride(StreamAudioChannelsPreference.SURROUND_71, StreamSoundStrategyPreference.VIRTUAL),
            top.mergedOver(base),
        )
        assertEquals(base, AudioStreamOverride.EMPTY.mergedOver(base))
    }

    @Test
    fun `StreamQuickSettings and StreamSettingsOverride convert and merge video and audio domains independently`() {
        val quick =
            StreamQuickSettings(
                resolution = StreamResolutionPreset.QHD_1440,
                refreshRateHz = 120,
                hdr = StreamHdrPreference.ON,
                bitrateMbps = 80,
                pacing = StreamFramePacing.LOWEST_LATENCY,
                codec = StreamCodecPreference.AV1,
                chroma = StreamChromaPreference.YUV_444,
                audioChannels = StreamAudioChannelsPreference.SURROUND_71,
                displayStrategy = StreamDisplayStrategyPreference.VIRTUAL,
                sessionMode = StreamSessionModePreference.GAME,
                soundStrategy = StreamSoundStrategyPreference.VIRTUAL,
            )
        val vCfg = quick.toVideoConfig()
        val aCfg = quick.toAudioConfig()
        assertEquals(StreamResolutionPreset.QHD_1440, vCfg.resolution)
        assertEquals(StreamAudioChannelsPreference.SURROUND_71, aCfg.channels)
        assertEquals(StreamSoundStrategyPreference.VIRTUAL, aCfg.soundStrategy)

        val videoOv = VideoStreamOverride(resolution = StreamResolutionPreset.FHD_1080, codec = StreamCodecPreference.HEVC)
        val audioOv = AudioStreamOverride(channels = StreamAudioChannelsPreference.SURROUND_51)
        val combined = mergeStreamDomainOverrides(videoOv, audioOv)
        assertEquals(videoOv, combined.toVideoOverride())
        assertEquals(audioOv, combined.toAudioOverride())

        val updatedVideo = combined.withVideoOverride(VideoStreamOverride(resolution = StreamResolutionPreset.UHD_4K))
        assertEquals(StreamResolutionPreset.UHD_4K, updatedVideo.resolution)
        assertEquals(StreamAudioChannelsPreference.SURROUND_51, updatedVideo.audioChannels)

        val updatedAudio =
            updatedVideo.withAudioOverride(
                AudioStreamOverride(soundStrategy = StreamSoundStrategyPreference.SHARED),
            )
        assertEquals(StreamResolutionPreset.UHD_4K, updatedAudio.resolution)
        assertEquals(StreamSoundStrategyPreference.SHARED, updatedAudio.soundStrategy)
    }

    @Test
    fun `classifyVideoReconfigurePath covers every Satellite and Moonlight fast-path branch`() {
        val base = VideoStreamConfig()
        assertEquals(LiveReconfigurePath.NONE, classifyVideoReconfigurePath(base, base, isMoonlight = false))
        assertEquals(LiveReconfigurePath.NONE, classifyVideoReconfigurePath(base, base, isMoonlight = true))

        // Moonlight: pacing-only is FAST_PATH_1_ATOMIC; bitrate or resolution is FAST_PATH_3_RECONNECT.
        val pacingChanged = base.copy(pacing = StreamFramePacing.LOWEST_LATENCY)
        assertEquals(LiveReconfigurePath.FAST_PATH_1_ATOMIC, classifyVideoReconfigurePath(base, pacingChanged, isMoonlight = true))
        val bitrateChanged = base.copy(bitrateMbps = 40)
        assertEquals(LiveReconfigurePath.FAST_PATH_3_RECONNECT, classifyVideoReconfigurePath(base, bitrateChanged, isMoonlight = true))

        // Satellite: bitrate/pacing is FAST_PATH_1_ATOMIC; resolution is FAST_PATH_2_IN_PLACE; codec/chroma is FAST_PATH_3_RECONNECT.
        assertEquals(LiveReconfigurePath.FAST_PATH_1_ATOMIC, classifyVideoReconfigurePath(base, bitrateChanged, isMoonlight = false))
        val resChanged = base.copy(resolution = StreamResolutionPreset.QHD_1440)
        assertEquals(LiveReconfigurePath.FAST_PATH_2_IN_PLACE, classifyVideoReconfigurePath(base, resChanged, isMoonlight = false))
        val codecChanged = base.copy(codec = StreamCodecPreference.HEVC)
        assertEquals(LiveReconfigurePath.FAST_PATH_3_RECONNECT, classifyVideoReconfigurePath(base, codecChanged, isMoonlight = false))
        val chromaChanged = base.copy(chroma = StreamChromaPreference.YUV_444)
        assertEquals(LiveReconfigurePath.FAST_PATH_3_RECONNECT, classifyVideoReconfigurePath(base, chromaChanged, isMoonlight = false))
    }

    @Test
    fun `classifyAudioReconfigurePath covers every Satellite and Moonlight audio transition branch`() {
        val base = AudioStreamConfig()
        assertEquals(
            LiveReconfigurePath.NONE,
            classifyAudioReconfigurePath(base, base, isMoonlight = false, liveAudioSwitchSupported = true),
        )

        val chChanged = base.copy(channels = StreamAudioChannelsPreference.SURROUND_51)
        val stratChanged = base.copy(soundStrategy = StreamSoundStrategyPreference.VIRTUAL)

        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyAudioReconfigurePath(base, chChanged, isMoonlight = true, liveAudioSwitchSupported = true),
        )
        assertEquals(
            LiveReconfigurePath.NONE,
            classifyAudioReconfigurePath(base, stratChanged, isMoonlight = true, liveAudioSwitchSupported = true),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_2_IN_PLACE,
            classifyAudioReconfigurePath(base, chChanged, isMoonlight = false, liveAudioSwitchSupported = true),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyAudioReconfigurePath(base, chChanged, isMoonlight = false, liveAudioSwitchSupported = false),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_1_ATOMIC,
            classifyAudioReconfigurePath(base, stratChanged, isMoonlight = false, liveAudioSwitchSupported = false),
        )
    }
}
