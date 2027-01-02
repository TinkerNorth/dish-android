// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamQuickSettingsTest {
    @Test
    fun `StreamQuickSettings isAllAuto detects every knob and normalizes bounds`() {
        val auto = StreamQuickSettings()
        assertTrue(auto.isAllAuto)
        assertFalse(auto.copy(resolution = StreamResolutionPreset.HD_720).isAllAuto)
        assertFalse(auto.copy(refreshRateHz = 120).isAllAuto)
        assertFalse(auto.copy(bitrateMbps = 40).isAllAuto)
        assertFalse(auto.copy(hdr = StreamHdrPreference.ON).isAllAuto)
        assertFalse(auto.copy(pacing = StreamFramePacing.SMOOTH).isAllAuto)
        assertFalse(auto.copy(codec = StreamCodecPreference.AV1).isAllAuto)
        assertFalse(auto.copy(chroma = StreamChromaPreference.YUV_444).isAllAuto)
        assertFalse(auto.copy(audioChannels = StreamAudioChannelsPreference.STEREO).isAllAuto)
        assertFalse(auto.copy(displayStrategy = StreamDisplayStrategyPreference.VIRTUAL).isAllAuto)
        assertFalse(auto.copy(sessionMode = StreamSessionModePreference.GAME).isAllAuto)
        assertFalse(auto.copy(soundStrategy = StreamSoundStrategyPreference.VIRTUAL).isAllAuto)

        val norm = auto.copy(refreshRateHz = 9999, bitrateMbps = 9999).normalized()
        assertEquals(STREAM_REFRESH_MAX_HZ, norm.refreshRateHz)
        assertEquals(STREAM_BITRATE_MAX_MBPS, norm.bitrateMbps)
    }

    @Test
    fun `StreamSettingsOverride tracks, clears, normalizes, and merges every single knob`() {
        assertTrue(StreamSettingsOverride.EMPTY.isEmpty)
        assertEquals(0, StreamSettingsOverride.EMPTY.overrideCount)
        for (knob in StreamSettingKnob.entries) {
            assertFalse(StreamSettingsOverride.EMPTY.hasOverride(knob))
        }

        val full =
            StreamSettingsOverride(
                resolution = StreamResolutionPreset.QHD_1440,
                refreshRateHz = 999,
                hdr = StreamHdrPreference.ON,
                bitrateMbps = 999,
                pacing = StreamFramePacing.LOWEST_LATENCY,
                codec = StreamCodecPreference.HEVC,
                chroma = StreamChromaPreference.YUV_444,
                audioChannels = StreamAudioChannelsPreference.SURROUND_51,
                displayStrategy = StreamDisplayStrategyPreference.PHYSICAL,
                sessionMode = StreamSessionModePreference.DESKTOP,
                soundStrategy = StreamSoundStrategyPreference.SHARED,
            )
        assertEquals(11, full.overrideCount)
        assertFalse(full.isEmpty)
        var cleared = full
        for (knob in StreamSettingKnob.entries) {
            assertTrue(full.hasOverride(knob))
            cleared = cleared.clearing(knob)
            assertFalse(cleared.hasOverride(knob))
        }
        assertTrue(cleared.isEmpty)

        val norm = full.normalized()
        assertEquals(STREAM_REFRESH_MAX_HZ, norm.refreshRateHz)
        assertEquals(STREAM_BITRATE_MAX_MBPS, norm.bitrateMbps)
        assertEquals(full, StreamSettingsOverride.EMPTY.mergedOver(full))
        assertEquals(full, full.mergedOver(StreamSettingsOverride.EMPTY))
    }

    @Test
    fun `resolveStreamSettings, sparseOverrideFrom, tierOf, and soundStrategy parser cover all tiers`() {
        assertEquals(StreamSoundStrategyPreference.VIRTUAL, streamSoundStrategyPreferenceOf("virtual_sink"))
        assertEquals(StreamSoundStrategyPreference.VIRTUAL, streamSoundStrategyPreferenceOf("virtual"))
        assertEquals(StreamSoundStrategyPreference.SHARED, streamSoundStrategyPreferenceOf("loopback_shared"))
        assertEquals(StreamSoundStrategyPreference.SHARED, streamSoundStrategyPreferenceOf("shared"))
        assertEquals(StreamSoundStrategyPreference.AUTO, streamSoundStrategyPreferenceOf("unknown"))
        assertEquals(StreamSoundStrategyPreference.AUTO, streamSoundStrategyPreferenceOf(null))

        val resolved =
            resolveStreamSettings(
                global = StreamQuickSettings(codec = StreamCodecPreference.H264, hdr = StreamHdrPreference.OFF),
                perPc = StreamSettingsOverride(resolution = StreamResolutionPreset.FHD_1080, bitrateMbps = 45),
                perGame = StreamSettingsOverride(refreshRateHz = 120, hdr = StreamHdrPreference.ON),
                liveSession =
                    StreamSettingsOverride(
                        pacing = StreamFramePacing.SMOOTH,
                        audioChannels = StreamAudioChannelsPreference.SURROUND_71,
                    ),
                displayWidth = 1080,
                displayHeight = 2400,
                displayRefreshHz = 90,
                displayHdr10 = true,
                deviceAudioMaxChannels = 6,
            )
        assertEquals(1920, resolved.targetWidth)
        assertEquals(1080, resolved.targetHeight)
        assertEquals(120, resolved.targetRefreshHz)
        assertTrue(resolved.hdr10Enabled)
        assertEquals(45_000, resolved.bitrateKbps)
        assertEquals(8, resolved.resolvedAudioChannels)
        assertEquals(StreamSettingTier.PER_PC, resolved.sources.tierOf(StreamSettingKnob.RESOLUTION))
        assertEquals(StreamSettingTier.PER_GAME, resolved.sources.tierOf(StreamSettingKnob.REFRESH_RATE))
        assertEquals(StreamSettingTier.PER_GAME, resolved.sources.tierOf(StreamSettingKnob.HDR))
        assertEquals(StreamSettingTier.PER_PC, resolved.sources.tierOf(StreamSettingKnob.BITRATE))
        assertEquals(StreamSettingTier.LIVE_SESSION, resolved.sources.tierOf(StreamSettingKnob.PACING))
        assertEquals(StreamSettingTier.GLOBAL, resolved.sources.tierOf(StreamSettingKnob.CODEC))
        assertEquals(StreamSettingTier.GLOBAL, resolved.sources.tierOf(StreamSettingKnob.CHROMA))
        assertEquals(StreamSettingTier.LIVE_SESSION, resolved.sources.tierOf(StreamSettingKnob.AUDIO_CHANNELS))
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.tierOf(StreamSettingKnob.DISPLAY_STRATEGY))
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.tierOf(StreamSettingKnob.SESSION_MODE))
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.tierOf(StreamSettingKnob.SOUND_STRATEGY))

        val autoResolved = resolveStreamSettings(displayWidth = 1080, displayHeight = 2400, displayHdr10 = true)
        assertEquals(2400, autoResolved.targetWidth)
        assertEquals(1080, autoResolved.targetHeight)
        assertTrue(autoResolved.hdr10Enabled)

        val diff = sparseOverrideFrom(resolved.effective, StreamQuickSettings())
        assertEquals(StreamResolutionPreset.FHD_1080, diff.resolution)
        assertEquals(120, diff.refreshRateHz)
        assertNull(diff.displayStrategy)
    }
}
