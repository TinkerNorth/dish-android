// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.media.AudioDeviceInfo
import android.os.Build
import androidx.compose.ui.input.key.KeyEvent
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.composer.playOverlaySpecFor
import com.tinkernorth.dish.core.model.AudioStreamConfig
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.VideoStreamConfig
import com.tinkernorth.dish.core.model.VideoStreamOverride
import com.tinkernorth.dish.core.model.classifyAudioReconfigurePath
import com.tinkernorth.dish.core.model.classifyLiveReconfigurePath
import com.tinkernorth.dish.core.model.classifyVideoReconfigurePath
import com.tinkernorth.dish.core.model.mergeStreamDomainOverrides
import com.tinkernorth.dish.source.screen.ProbedAudioOutput
import com.tinkernorth.dish.source.screen.probeAudioOutputFacts
import com.tinkernorth.dish.ui.screens.BITRATE_GUIDE_TIER_RES
import com.tinkernorth.dish.ui.screens.STREAM_BITRATE_PRESETS_MBPS
import com.tinkernorth.dish.ui.screens.handleLibraryTvShortcutKeys
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import android.view.KeyEvent as AndroidKeyEvent

class PlayAudioVideoSeparationTest {
    @Test
    fun `video and audio domain overrides stay strictly isolated across merges`() {
        val video = VideoStreamOverride(resolution = StreamResolutionPreset.UHD_4K, bitrateMbps = 100)
        val audio =
            AudioStreamOverride(
                channels = StreamAudioChannelsPreference.SURROUND_71,
                soundStrategy = StreamSoundStrategyPreference.VIRTUAL,
            )
        val merged = mergeStreamDomainOverrides(video, audio)
        assertEquals(StreamResolutionPreset.UHD_4K, merged.resolution)
        assertEquals(100, merged.bitrateMbps)
        assertEquals(StreamAudioChannelsPreference.SURROUND_71, merged.audioChannels)
        assertEquals(StreamSoundStrategyPreference.VIRTUAL, merged.soundStrategy)

        // Resetting Video leaves Audio untouched.
        val afterVideoReset = mergeStreamDomainOverrides(VideoStreamOverride.EMPTY, audio)
        assertNull(afterVideoReset.resolution)
        assertNull(afterVideoReset.bitrateMbps)
        assertEquals(StreamAudioChannelsPreference.SURROUND_71, afterVideoReset.audioChannels)
        assertEquals(StreamSoundStrategyPreference.VIRTUAL, afterVideoReset.soundStrategy)

        // Resetting Audio leaves Video untouched.
        val afterAudioReset = mergeStreamDomainOverrides(video, AudioStreamOverride.EMPTY)
        assertEquals(StreamResolutionPreset.UHD_4K, afterAudioReset.resolution)
        assertEquals(100, afterAudioReset.bitrateMbps)
        assertNull(afterAudioReset.audioChannels)
        assertNull(afterAudioReset.soundStrategy)
    }

    @Test
    fun `live audio channel switch classifies as Fast Path 2 in-place when Satellite supports liveAudioSwitch`() {
        val before = AudioStreamConfig(channels = StreamAudioChannelsPreference.SURROUND_71)
        val after = AudioStreamConfig(channels = StreamAudioChannelsPreference.SURROUND_51)
        assertEquals(
            LiveReconfigurePath.FAST_PATH_2_IN_PLACE,
            classifyAudioReconfigurePath(before, after, isMoonlight = false, liveAudioSwitchSupported = true),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyAudioReconfigurePath(before, after, isMoonlight = true, liveAudioSwitchSupported = false),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_2_IN_PLACE,
            classifyLiveReconfigurePath(
                before =
                    com.tinkernorth.dish.core.model
                        .StreamQuickSettings(audioChannels = StreamAudioChannelsPreference.SURROUND_71),
                after =
                    com.tinkernorth.dish.core.model
                        .StreamQuickSettings(audioChannels = StreamAudioChannelsPreference.STEREO),
                isMoonlight = false,
                liveAudioSwitchSupported = true,
            ),
        )
    }

    @Test
    fun `video pacing and bitrate stay Fast Path 1 while codec switches escalate to Fast Path 3`() {
        val base = VideoStreamConfig(bitrateMbps = 50, pacing = StreamFramePacing.BALANCED, codec = StreamCodecPreference.HEVC)
        assertEquals(
            LiveReconfigurePath.FAST_PATH_1_ATOMIC,
            classifyVideoReconfigurePath(base, base.copy(bitrateMbps = 100), isMoonlight = false),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyVideoReconfigurePath(base, base.copy(codec = StreamCodecPreference.AV1), isMoonlight = false),
        )
    }

    @Test
    fun `Moonlight opens Audio stream popup identically to Satellite (DRIFT-004)`() {
        val snapshot =
            PlayOverlayMediaSnapshot(
                video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
                runningApp = null,
                soundActive = true,
                audioChannels = SOUND_CHANNELS_71,
            )
        val spec =
            playOverlaySpecFor(
                layer = PlayLayer.NONE,
                screen = null,
                hostFeatures = null,
                telemetryEnabled = false,
                isTelevision = false,
                useAudioStreamPopup = true,
                mediaSnapshot = snapshot,
            )
        assertEquals(PlaySoundActionState.AUDIO_STREAM, spec.soundState)
        assertEquals(SOUND_CHANNELS_71, snapshot.audioChannels)
    }

    @Test
    fun `formatOpusAudioLine never hardcodes 5 ms frame duration (DRIFT-007)`() {
        val line71 = formatOpusAudioLine(SOUND_CHANNELS_71, 320)
        assertFalse(line71.contains("5 ms"))
        assertEquals("Opus \u00B7 48 kHz \u00B7 7.1 \u00B7 320 kbps", line71)
        assertEquals("Opus \u00B7 48 kHz \u00B7 5.1 \u00B7 256 kbps", formatOpusAudioLine(SOUND_CHANNELS_51, 256))
    }

    @Test
    fun `canonical 11-stop bitrate guide matches all 11 presets (DRIFT-008)`() {
        assertEquals(11, STREAM_BITRATE_PRESETS_MBPS.size)
        assertEquals(11, BITRATE_GUIDE_TIER_RES.size)
    }

    @Test
    fun `DRIFT-013 hides collapsed QuickPill in NONE mode and keeps hit height at least 48dp`() {
        val noneState = PlayControlsChromeState(activeMode = PlayControlMode.NONE, pillExpanded = false)
        assertFalse(shouldShowQuickPill(noneState))
        assertTrue(shouldShowQuickPill(noneState.copy(pillExpanded = true)))
        assertTrue(shouldShowQuickPill(noneState.copy(activeMode = PlayControlMode.GAMEPAD)))
        assertTrue(QUICK_PILL_HIT_H.value >= 48f)
    }

    @Test
    fun `probeAudioOutputFacts recognizes TYPE_LINE_DIGITAL surround and eARC labels (AUD-6)`() {
        val optical = ProbedAudioOutput(type = AudioDeviceInfo.TYPE_LINE_DIGITAL, channelCounts = intArrayOf(2, 6))
        val factsOptical = probeAudioOutputFacts(listOf(optical), listOf(optical), sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(SOUND_CHANNELS_51, factsOptical.maxChannels)
        assertEquals("Optical", factsOptical.outputLabel)

        val earc = ProbedAudioOutput(type = AudioDeviceInfo.TYPE_HDMI_EARC, channelCounts = intArrayOf(2, 6, 8))
        val factsEarc = probeAudioOutputFacts(listOf(earc), listOf(earc), sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(SOUND_CHANNELS_71, factsEarc.maxChannels)
        assertEquals("HDMI eARC", factsEarc.outputLabel)
    }

    @Test
    fun `D-113 phone and tablet never intercept ButtonB, ButtonX, or ButtonY while TV pairs KeyDown and KeyUp`() {
        val dismissed = LatchCounter()
        val latch = PlayOverlayBackKeyLatch()
        val btnBDown = mockComposeKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_BUTTON_B)
        val btnBUp = mockComposeKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_BUTTON_B)

        // Phone/tablet: ButtonB is NEVER intercepted on Down or Up.
        assertFalse(latch.handle(btnBDown, isTelevision = false, onDismiss = dismissed::inc))
        assertFalse(latch.handle(btnBUp, isTelevision = false, onDismiss = dismissed::inc))
        assertEquals(0, dismissed.count)

        // Android TV: ButtonB consumes Down, fires dismiss only on paired Up, and drops stray Up.
        assertTrue(latch.handle(btnBDown, isTelevision = true, onDismiss = dismissed::inc))
        assertEquals(0, dismissed.count)
        assertTrue(latch.handle(btnBUp, isTelevision = true, onDismiss = dismissed::inc))
        assertEquals(1, dismissed.count)
        assertTrue(latch.handle(btnBUp, isTelevision = true, onDismiss = dismissed::inc))
        assertEquals(1, dismissed.count)

        // App library shortcuts: ButtonX / ButtonY ignored on phone/tablet, active on TV.
        val settingsOpened = LatchCounter()
        val filterCycled = LatchCounter()
        val btnXDown = mockComposeKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_BUTTON_X)
        val btnYDown = mockComposeKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_BUTTON_Y)
        assertFalse(
            handleLibraryTvShortcutKeys(
                event = btnXDown,
                isTelevision = false,
                drawerOpen = false,
                onOpenFocusedSettings = settingsOpened::inc,
                onCycleFilter = filterCycled::inc,
            ),
        )
        assertFalse(
            handleLibraryTvShortcutKeys(
                event = btnYDown,
                isTelevision = false,
                drawerOpen = false,
                onOpenFocusedSettings = settingsOpened::inc,
                onCycleFilter = filterCycled::inc,
            ),
        )
        assertEquals(0, settingsOpened.count)
        assertEquals(0, filterCycled.count)

        assertTrue(
            handleLibraryTvShortcutKeys(
                event = btnXDown,
                isTelevision = true,
                drawerOpen = false,
                onOpenFocusedSettings = settingsOpened::inc,
                onCycleFilter = filterCycled::inc,
            ),
        )
        assertTrue(
            handleLibraryTvShortcutKeys(
                event = btnYDown,
                isTelevision = true,
                drawerOpen = false,
                onOpenFocusedSettings = settingsOpened::inc,
                onCycleFilter = filterCycled::inc,
            ),
        )
        assertEquals(1, settingsOpened.count)
        assertEquals(1, filterCycled.count)
    }

    private fun mockComposeKeyEvent(
        action: Int,
        keyCode: Int,
    ): KeyEvent {
        val native =
            mockk<AndroidKeyEvent>(relaxed = true) {
                every { this@mockk.action } returns action
                every { this@mockk.keyCode } returns keyCode
            }
        return KeyEvent(native)
    }

    private class LatchCounter {
        var count: Int = 0
            private set

        fun inc() {
            count++
        }
    }
}
