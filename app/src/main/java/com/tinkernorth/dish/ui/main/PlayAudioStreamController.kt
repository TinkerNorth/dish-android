// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Coordinates the live mid-stream Satellite Audio stream popup inside [PlaySurfaceActivity].
 * Shares live-session override state with [PlayQuickSettingsController] so channel layout and PC
 * sound capture changes stay synchronized with Stream quality and Save for game/PC actions.
 */
@Stable
internal class PlayAudioStreamController(
    private val activity: PlaySurfaceActivity,
    private val connectionId: String,
    private val isTelevision: Boolean,
    private val isHandheld: Boolean,
    private val screenController: ScreenController,
    private val hostFeaturesStore: SatelliteHostFeaturesStore,
    private val streamSettings: StreamSettingsRepository,
    private val themePreferenceStore: ThemePreferenceStore,
    private val quickSettings: PlayQuickSettingsController,
    private val onSoundFailed: () -> Unit,
) {
    private val visible = MutableStateFlow(false)
    private var installed = false

    val isOpen: Boolean get() = visible.value

    fun open(container: ComposeView) {
        if (!installed) {
            installed = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            val dismiss: () -> Unit = { close(container) }
            container.setContent { AudioStreamOverlayContent(onDismiss = dismiss) }
        }
        quickSettings.clearNotice()
        visible.value = true
        container.isVisible = true
    }

    fun close(container: ComposeView) {
        visible.value = false
        container.visibility = View.GONE
    }

    fun dispose() {
        visible.value = false
    }

    @Composable
    private fun AudioStreamOverlayContent(onDismiss: () -> Unit) {
        val isVisible by visible.collectAsStateWithLifecycle()
        val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
        val screens by screenController.screens.state.collectAsStateWithLifecycle()
        val live by quickSettings.liveOverrideState.collectAsStateWithLifecycle()
        val notice by quickSettings.noticeState.collectAsStateWithLifecycle()
        val global by streamSettings.globalState.collectAsStateWithLifecycle()
        val perPc by streamSettings.perPcOverrides.collectAsStateWithLifecycle()
        val perGame by streamSettings.perGameOverrides.collectAsStateWithLifecycle()
        val panel by streamSettings.panelState.collectAsStateWithLifecycle()
        if (!isVisible) return

        // Poll lock-free native audio health at 2 Hz only while the Audio stream overlay is open.
        var tick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(AUDIO_POLL_MS)
                tick++
            }
        }
        val screen = screens[connectionId]
        val features = hostFeaturesStore.featuresFor(connectionId)
        val status = remember(tick, screen) { screenController.viewerStatus(connectionId) }
        val localMuted = remember(tick, screen) { screenController.isUserLocalSoundMuted(connectionId) }
        val appId = quickSettings.currentAppId()
        val resolved =
            remember(panel, global, perPc, perGame, live, appId) {
                streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = live, panel = panel)
            }
        val ui =
            buildAudioStreamUi(
                screen = screen,
                features = features,
                status = status,
                localMuted = localMuted,
                effectiveChannels = resolved.effective.audioChannels,
                effectiveSoundStrategy = resolved.effective.soundStrategy,
                live = live,
                appId = appId,
                notice = notice,
            )
        val darkTheme =
            when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
        val callbacks =
            remember(onDismiss) {
                PlayAudioStreamCallbacks(
                    onSelectRoute = ::selectRoute,
                    onSelectLocalMute = ::selectLocalMute,
                    onSelectChannels = { ch ->
                        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(audioChannels = ch))
                    },
                    onResetChannels = {
                        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(audioChannels = null))
                    },
                    onSelectSoundStrategy = { strategy ->
                        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(soundStrategy = strategy))
                    },
                    onResetSoundStrategy = {
                        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(soundStrategy = null))
                    },
                    onSaveForGame = quickSettings::saveForCurrentGame,
                    onSaveForPc = quickSettings::saveForCurrentPc,
                    onResetAudioDefaults = ::resetAudioOverrides,
                    onDismiss = onDismiss,
                )
            }
        DishTheme(darkTheme = darkTheme) {
            PlayAudioStreamOverlay(
                ui = ui,
                isTelevision = isTelevision,
                isHandheld = isHandheld,
                callbacks = callbacks,
            )
        }
    }

    private fun selectRoute(choice: AudioStreamRouteChoice) {
        activity.lifecycleScope.launch {
            when (choice) {
                AudioStreamRouteChoice.WITH_SCREEN -> {
                    val result = screenController.giveTheSoundBack(connectionId)
                    if (result == ScreenResult.NOTHING_PLAYABLE) onSoundFailed()
                }
                AudioStreamRouteChoice.OFF -> {
                    screenController.silenceTheSound(connectionId)
                }
            }
        }
    }

    private fun selectLocalMute(choice: AudioLocalMuteChoice) {
        screenController.setUserLocalSoundMuted(connectionId, choice == AudioLocalMuteChoice.MUTED_LOCALLY)
    }

    private fun resetAudioOverrides() {
        val current = quickSettings.liveOverrideState.value
        quickSettings.applyLiveOverride(current.copy(audioChannels = null, soundStrategy = null))
    }

    private fun buildAudioStreamUi(
        screen: PcScreen?,
        features: HostFeatureSet?,
        status: ViewerStatus?,
        localMuted: Boolean,
        effectiveChannels: StreamAudioChannelsPreference,
        effectiveSoundStrategy: StreamSoundStrategyPreference,
        live: StreamSettingsOverride,
        appId: String?,
        notice: String?,
    ): PlayAudioStreamUi {
        val hostSupportsSound = features?.sound != false
        val viewingSound = screen?.viewing?.sound == true
        val numbers = status?.numbers
        val soundPlaying = numbers?.soundPlaying == true
        val audioPlace = screen?.state?.audio?.on
        val audioRoute = screen?.state?.audio?.route
        val (statusText, statusTone) =
            resolveAudioStatusLine(
                hostSupportsSound = hostSupportsSound,
                viewingSound = viewingSound,
                localMuted = localMuted,
                soundPlaying = soundPlaying,
                audioPlace = audioPlace,
                audioRoute = audioRoute,
            )
        val stream = screen?.state?.stream
        val activeChannels =
            numbers?.soundChannels?.takeIf { it > 0 }
                ?: stream?.audioChannels
                ?: SOUND_CHANNELS
        val bitrateKbps =
            stream?.audioBitrateKbps?.takeIf { it > 0 } ?: defaultOpusBitrateKbps(activeChannels)
        val formatText =
            if (viewingSound || stream?.hasSound == true) {
                formatOpusAudioLine(activeChannels, bitrateKbps)
            } else {
                activity.getString(R.string.play_audio_capture_inactive)
            }
        val activeStrategy =
            stream?.soundStrategy
                ?: stream?.telemetry?.soundStrategyActive
                ?: features?.screenPipeline?.soundStrategyActive
        val captureText = formatCaptureStrategyLine(activeStrategy, features?.screenPipeline?.soundPeriodMs)
        val showLocalHealth = viewingSound && !localMuted && numbers != null
        val bufferText =
            if (showLocalHealth && numbers.soundWantedFrames > 0) {
                val waitingMs = framesToMsRounded(numbers.soundWaitingFrames)
                val targetMs = framesToMsRounded(numbers.soundWantedFrames)
                activity.getString(R.string.play_audio_buffer_value_dd, waitingMs, targetMs)
            } else {
                null
            }
        val burstText =
            if (showLocalHealth && numbers.soundBurstFrames > 0) {
                val burstMs = String.format(Locale.ROOT, "%.1f", numbers.soundBurstFrames.toDouble() / AUDIO_FRAMES_PER_MS)
                activity.resources.getQuantityString(
                    R.plurals.play_audio_burst_value_sd,
                    numbers.soundBurstFrames,
                    burstMs,
                    numbers.soundBurstFrames,
                )
            } else {
                null
            }
        val underruns = if (showLocalHealth && soundPlaying) numbers.soundTimesDry else null
        val configuredOnHost = features?.screenPipeline?.soundStrategyConfigured
        val lockedByHost =
            !configuredOnHost.isNullOrBlank() &&
                !configuredOnHost.equals("auto", ignoreCase = true)
        val routeChoice =
            if (audioRoute == SoundRoute.OFF) AudioStreamRouteChoice.OFF else AudioStreamRouteChoice.WITH_SCREEN
        return PlayAudioStreamUi(
            statusText = statusText,
            statusTone = statusTone,
            formatText = formatText,
            captureText = captureText,
            bufferText = bufferText,
            burstText = burstText,
            underrunCount = underruns,
            hostSupportsSound = hostSupportsSound,
            routeChoice = routeChoice,
            receivingSoundStream = viewingSound,
            localMuteChoice = if (localMuted) AudioLocalMuteChoice.MUTED_LOCALLY else AudioLocalMuteChoice.ACTIVE,
            audioChannels = effectiveChannels,
            audioChannelsCustom = live.audioChannels != null,
            soundStrategy = effectiveSoundStrategy,
            soundStrategyCustom = live.soundStrategy != null,
            soundStrategyLockedByHost = lockedByHost,
            canSaveForGame = !appId.isNullOrBlank(),
            canSaveForPc = connectionId.isNotBlank(),
            hasCustomAudioOverrides = live.audioChannels != null || live.soundStrategy != null,
            statusNotice = notice,
        )
    }

    private fun resolveAudioStatusLine(
        hostSupportsSound: Boolean,
        viewingSound: Boolean,
        localMuted: Boolean,
        soundPlaying: Boolean,
        audioPlace: ScreenPlace?,
        audioRoute: SoundRoute?,
    ): Pair<String, DishTone> =
        when {
            !hostSupportsSound -> activity.getString(R.string.play_audio_status_unsupported) to DishTone.WARNING
            viewingSound && localMuted -> activity.getString(R.string.play_audio_status_local_muted) to DishTone.MUTED
            viewingSound && soundPlaying -> activity.getString(R.string.play_audio_status_playing) to DishTone.SUCCESS
            viewingSound -> activity.getString(R.string.play_audio_status_waiting) to DishTone.PRIMARY
            audioPlace is ScreenPlace.Cast ->
                activity.getString(R.string.play_audio_status_cast_s, audioPlace.name) to DishTone.MUTED
            audioPlace == ScreenPlace.AnotherDevice ->
                activity.getString(R.string.play_audio_status_other_device) to DishTone.MUTED
            audioRoute == SoundRoute.OFF -> activity.getString(R.string.play_audio_status_off) to DishTone.MUTED
            else -> activity.getString(R.string.play_audio_status_off) to DishTone.MUTED
        }

    private fun formatCaptureStrategyLine(
        strategy: HostSoundStrategy?,
        periodMs: Double?,
    ): String {
        val base =
            when (strategy) {
                HostSoundStrategy.VIRTUAL_SINK -> activity.getString(R.string.play_audio_capture_virtual_active)
                HostSoundStrategy.LOOPBACK_SHARED -> activity.getString(R.string.play_audio_capture_shared_active)
                null -> activity.getString(R.string.play_audio_capture_inactive)
            }
        return if (periodMs != null && periodMs > 0.0 && strategy != null) {
            val formattedMs =
                if (periodMs == periodMs.roundToInt().toDouble()) {
                    String.format(Locale.ROOT, "%d ms", periodMs.roundToInt())
                } else {
                    String.format(Locale.ROOT, "%.1f ms", periodMs)
                }
            "$base \u00B7 $formattedMs"
        } else {
            base
        }
    }

    private companion object {
        const val AUDIO_POLL_MS = 500L
        const val AUDIO_FRAMES_PER_MS = 48.0
    }
}

internal fun defaultOpusBitrateKbps(channels: Int): Int =
    when {
        channels >= SOUND_CHANNELS_71 -> 320
        channels >= SOUND_CHANNELS_51 -> 256
        channels == 1 -> 80
        else -> 128
    }

internal fun formatOpusAudioLine(
    channels: Int,
    bitrateKbps: Int,
): String {
    val layout =
        when (channels) {
            SOUND_CHANNELS_71 -> "7.1"
            SOUND_CHANNELS_51 -> "5.1"
            1 -> "1.0"
            else -> "2.0"
        }
    return String.format(Locale.ROOT, "Opus \u00B7 48 kHz \u00B7 5 ms \u00B7 %s \u00B7 %d kbps", layout, bitrateKbps)
}

internal fun framesToMsRounded(frames: Int): Int = (frames.toDouble() / 48.0).roundToInt().coerceAtLeast(0)
