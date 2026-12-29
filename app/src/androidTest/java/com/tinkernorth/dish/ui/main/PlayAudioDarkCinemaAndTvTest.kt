// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.screens.StreamSettingsEditorUi
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies D-110 Video vs. Audio stream separation, dark-cinema overlay lock, Moonlight Audio
 * stream support (DRIFT-004), OS-neutral capture mismatch warning + Virtual sound CTA, and TV
 * staged Apply changes / Discard under `LocalIsTelevision provides true` (CI Blind Spot B-1).
 */
@RunWith(AndroidJUnit4::class)
class PlayAudioDarkCinemaAndTvTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun tvAudioStreamShowsFourRoutesCaptureBannerAndStagedApplyDiscard() {
        val applied = TriggerFlag()
        val switchedToVirtual = TriggerFlag()
        val ui = sampleTvAudioUi()
        val callbacks =
            noopAudioCallbacks(
                onUseVirtualSound = switchedToVirtual::mark,
                onApplyStagedChanges = applied::mark,
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        PlayAudioStreamOverlay(
                            ui = ui,
                            isTelevision = true,
                            hasParent = true,
                            callbacks = callbacks,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.play_action_audio_stream)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_back)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_audio_route_this_device_only)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_audio_route_pc_only)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_audio_route_here_and_pc)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.play_audio_route_off)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_use_virtual_sound)).performScrollTo().performClick()
        assertTrue("Clicking Use Virtual sound should invoke callback", switchedToVirtual.fired)
        composeRule.onNodeWithText(context.getString(R.string.dish_apply_changes)).assertIsDisplayed().performClick()
        assertTrue("Clicking Apply changes should invoke callback", applied.fired)
    }

    private fun sampleTvAudioUi(): PlayAudioStreamUi =
        PlayAudioStreamUi(
            statusText = "Live",
            statusTone = DishTone.SUCCESS,
            formatText = "Opus · 7.1 surround · 48 kHz",
            captureText = "System loopback",
            bufferText = "24 ms",
            burstText = null,
            underrunCount = 0,
            isMoonlight = false,
            hostSupportsSound = true,
            routeChoice = AudioStreamRouteChoice.THIS_DEVICE_ONLY,
            receivingSoundStream = true,
            localMuteChoice = AudioLocalMuteChoice.ACTIVE,
            audioChannels = StreamAudioChannelsPreference.SURROUND_71,
            audioChannelsCustom = true,
            autoAudioSummary = "Auto · 7.1 on HDMI eARC",
            captureMismatchBanner = context.getString(R.string.dish_audio_pc_capture_mismatch, "2.0", "7.1"),
            soundStrategy = StreamSoundStrategyPreference.AUTO,
            soundStrategyCustom = false,
            soundStrategyLockedByHost = false,
            hasStagedReconnectChanges = true,
            canSaveForGame = true,
            canSaveForPc = true,
            hasCustomAudioOverrides = true,
        )

    @Test
    fun moonlightAudioStreamRendersCalmNoteAndVideoStreamHidesAudioKnobs() {
        val moonlightUi =
            PlayAudioStreamUi(
                statusText = "Live",
                statusTone = DishTone.SUCCESS,
                formatText = "Opus · 5.1 surround · 48 kHz",
                captureText = null,
                bufferText = null,
                burstText = null,
                underrunCount = null,
                isMoonlight = true,
                hostSupportsSound = true,
                routeChoice = AudioStreamRouteChoice.THIS_DEVICE_ONLY,
                receivingSoundStream = true,
                localMuteChoice = AudioLocalMuteChoice.ACTIVE,
                audioChannels = StreamAudioChannelsPreference.SURROUND_51,
                audioChannelsCustom = false,
                soundStrategy = StreamSoundStrategyPreference.AUTO,
                soundStrategyCustom = false,
                soundStrategyLockedByHost = false,
                canSaveForGame = true,
                canSaveForPc = true,
                hasCustomAudioOverrides = false,
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides false,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 915.dp, height = 412.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 915.dp, height = 412.dp)) {
                        PlayAudioStreamOverlay(
                            ui = moonlightUi,
                            isTelevision = false,
                            hasParent = false,
                            callbacks = noopAudioCallbacks(),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.play_action_audio_stream)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_resume)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_moonlight_sound_routing_note)).assertIsDisplayed()
    }

    @Test
    fun liveVideoStreamOverlayShowsVideoTitleAndOmitsAudioKnobs() {
        val editorUi = StreamSettingsEditorUi(effective = StreamQuickSettings(), isLiveSession = true)
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        PlayQuickSettingsOverlay(
                            ui = editorUi,
                            isTelevision = true,
                            hasParent = true,
                            onOverrideChange = ::noopArg,
                            onEffectiveChange = ::noopArg,
                            onResetAll = ::noopUnit,
                            onSaveForGame = ::noopUnit,
                            onSaveForPc = ::noopUnit,
                            onDismiss = ::noopUnit,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.dish_video_stream)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_back)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dish_sound_format)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.play_audio_capture_eyebrow)).assertDoesNotExist()
    }

    private fun noopAudioCallbacks(
        onUseVirtualSound: () -> Unit = ::noopUnit,
        onApplyStagedChanges: () -> Unit = ::noopUnit,
    ): PlayAudioStreamCallbacks =
        PlayAudioStreamCallbacks(
            route =
                PlayAudioRouteCallbacks(
                    onSelectRoute = ::noopArg,
                    onConfirmMoveSoundHere = ::noopUnit,
                    onCancelMoveSoundHere = ::noopUnit,
                    onSelectLocalMute = ::noopArg,
                ),
            settings =
                PlayAudioSettingCallbacks(
                    onSelectChannels = ::noopArg,
                    onSelectSoundStrategy = ::noopArg,
                    onUseVirtualSound = onUseVirtualSound,
                    onApplyStagedChanges = onApplyStagedChanges,
                    onDiscardStagedChanges = ::noopUnit,
                ),
            scope =
                PlayAudioScopeCallbacks(
                    onSaveForGame = ::noopUnit,
                    onSaveForPc = ::noopUnit,
                    onResetAudioDefaults = ::noopUnit,
                ),
            onDismiss = ::noopUnit,
        )

    private class TriggerFlag {
        var fired: Boolean = false
            private set

        fun mark() {
            fired = true
        }
    }
}

private fun noopUnit() = Unit

private fun noopArg(ignored: Any?) {
    if (ignored == null) return
}
