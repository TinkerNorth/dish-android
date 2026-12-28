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

internal class PlayAudioStreamDeps(
    val screenController: ScreenController,
    val hostFeaturesStore: SatelliteHostFeaturesStore,
    val streamSettings: StreamSettingsRepository,
    val themePreferenceStore: ThemePreferenceStore,
)

internal fun createPlayAudioStreamController(
    activity: PlaySurfaceActivity,
    connectionId: String,
    quickSettings: PlayQuickSettingsController,
    overlay: PlaySurfacePillController,
): PlayAudioStreamController =
    PlayAudioStreamController(
        activity = activity,
        connectionId = connectionId,
        isTelevision = activity.tvFormFactor.isTelevision,
        isHandheld = activity.handheldFormFactor.isHandheldActive(hasAttachedPhysicalController = true),
        deps =
            PlayAudioStreamDeps(
                screenController = activity.screenController,
                hostFeaturesStore = activity.hostFeaturesStore,
                streamSettings = activity.streamSettingsRepository,
                themePreferenceStore = activity.themePreferenceStore,
            ),
        quickSettings = quickSettings,
        onSoundFailed = overlay::showSoundFailed,
    )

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
    private val deps: PlayAudioStreamDeps,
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
        val themeMode by deps.themePreferenceStore.state.collectAsStateWithLifecycle()
        val screens by deps.screenController.screens.state
            .collectAsStateWithLifecycle()
        val live by quickSettings.liveOverrideState.collectAsStateWithLifecycle()
        val notice by quickSettings.noticeState.collectAsStateWithLifecycle()
        val global by deps.streamSettings.globalState.collectAsStateWithLifecycle()
        val perPc by deps.streamSettings.perPcOverrides.collectAsStateWithLifecycle()
        val perGame by deps.streamSettings.perGameOverrides.collectAsStateWithLifecycle()
        val panel by deps.streamSettings.panelState.collectAsStateWithLifecycle()
        if (!isVisible) return

        var tick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(AUDIO_POLL_MS)
                tick++
            }
        }
        val screen = screens[connectionId]
        val appId = quickSettings.currentAppId()
        val resolved =
            remember(panel, global, perPc, perGame, live, appId) {
                deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = live, panel = panel)
            }
        val ui =
            buildAudioStreamUi(
                screen = screen,
                features = deps.hostFeaturesStore.featuresFor(connectionId),
                status = remember(tick, screen) { deps.screenController.viewerStatus(connectionId) },
                localMuted = remember(tick, screen) { deps.screenController.isUserLocalSoundMuted(connectionId) },
                effectiveChannels = resolved.effective.audioChannels,
                effectiveSoundStrategy = resolved.effective.soundStrategy,
                live = live,
                appId = appId,
                notice = notice,
            )
        val darkTheme = themeMode == ThemeMode.DARK || (themeMode == ThemeMode.SYSTEM && isSystemInDarkTheme())
        val callbacks = remember(onDismiss) { createCallbacks(onDismiss) }
        DishTheme(darkTheme = darkTheme) {
            PlayAudioStreamOverlay(ui = ui, isTelevision = isTelevision, isHandheld = isHandheld, callbacks = callbacks)
        }
    }

    private fun createCallbacks(onDismiss: () -> Unit): PlayAudioStreamCallbacks =
        PlayAudioStreamCallbacks(
            onSelectRoute = ::selectRoute,
            onSelectLocalMute = ::selectLocalMute,
            onSelectChannels = ::selectChannels,
            onSelectSoundStrategy = ::selectSoundStrategy,
            onSaveForGame = quickSettings::saveForCurrentGame,
            onSaveForPc = quickSettings::saveForCurrentPc,
            onResetAudioDefaults = ::resetAudioOverrides,
            onDismiss = onDismiss,
        )

    private fun selectChannels(channels: StreamAudioChannelsPreference?) {
        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(audioChannels = channels))
    }

    private fun selectSoundStrategy(strategy: StreamSoundStrategyPreference?) {
        quickSettings.applyLiveOverride(quickSettings.liveOverrideState.value.copy(soundStrategy = strategy))
    }

    private fun selectRoute(choice: AudioStreamRouteChoice) {
        activity.lifecycleScope.launch {
            when (choice) {
                AudioStreamRouteChoice.WITH_SCREEN -> {
                    val result = deps.screenController.giveTheSoundBack(connectionId)
                    if (result == ScreenResult.NOTHING_PLAYABLE) onSoundFailed()
                }
                AudioStreamRouteChoice.OFF -> {
                    deps.screenController.silenceTheSound(connectionId)
                }
            }
        }
    }

    private fun selectLocalMute(choice: AudioLocalMuteChoice) {
        deps.screenController.setUserLocalSoundMuted(connectionId, choice == AudioLocalMuteChoice.MUTED_LOCALLY)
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
        val (statusText, statusTone) =
            resolveAudioStatusLine(
                hostSupportsSound = hostSupportsSound,
                viewingSound = viewingSound,
                localMuted = localMuted,
                soundPlaying = numbers?.soundPlaying == true,
                audioPlace = screen?.state?.audio?.on,
                audioRoute = screen?.state?.audio?.route,
            )
        val health = buildLocalAudioHealth(viewingSound && !localMuted, numbers)
        val configuredOnHost = features?.screenPipeline?.soundStrategyConfigured
        val lockedByHost = !configuredOnHost.isNullOrBlank() && !configuredOnHost.equals("auto", ignoreCase = true)
        return PlayAudioStreamUi(
            statusText = statusText,
            statusTone = statusTone,
            formatText = buildFormatLine(viewingSound, screen?.state?.stream, numbers),
            captureText = formatCaptureStrategyLine(activeCaptureStrategy(screen, features), features?.screenPipeline?.soundPeriodMs),
            bufferText = health.bufferText,
            burstText = health.burstText,
            underrunCount = health.underruns,
            hostSupportsSound = hostSupportsSound,
            routeChoice =
                if (screen?.state?.audio?.route == SoundRoute.OFF) {
                    AudioStreamRouteChoice.OFF
                } else {
                    AudioStreamRouteChoice.WITH_SCREEN
                },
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

    private fun buildFormatLine(
        viewingSound: Boolean,
        stream: com.tinkernorth.dish.core.model.ScreenStream?,
        numbers: com.tinkernorth.dish.source.screen.ViewerNumbers?,
    ): String {
        if (!viewingSound && stream?.hasSound != true) return activity.getString(R.string.play_audio_capture_inactive)
        val activeChannels = numbers?.soundChannels?.takeIf { it > 0 } ?: stream?.audioChannels ?: SOUND_CHANNELS
        val bitrateKbps = stream?.audioBitrateKbps?.takeIf { it > 0 } ?: defaultOpusBitrateKbps(activeChannels)
        return formatOpusAudioLine(activeChannels, bitrateKbps)
    }

    private fun activeCaptureStrategy(
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): HostSoundStrategy? {
        val stream = screen?.state?.stream
        return stream?.soundStrategy ?: stream?.telemetry?.soundStrategyActive ?: features?.screenPipeline?.soundStrategyActive
    }

    private data class LocalAudioHealth(
        val bufferText: String?,
        val burstText: String?,
        val underruns: Int?,
    )

    private fun buildLocalAudioHealth(
        showHealth: Boolean,
        numbers: com.tinkernorth.dish.source.screen.ViewerNumbers?,
    ): LocalAudioHealth {
        if (!showHealth || numbers == null) return LocalAudioHealth(null, null, null)
        val bufferText =
            if (numbers.soundWantedFrames > 0) {
                activity.getString(
                    R.string.play_audio_buffer_value_dd,
                    framesToMsRounded(numbers.soundWaitingFrames),
                    framesToMsRounded(numbers.soundWantedFrames),
                )
            } else {
                null
            }
        val burstText =
            if (numbers.soundBurstFrames > 0) {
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
        val underruns = if (numbers.soundPlaying) numbers.soundTimesDry else null
        return LocalAudioHealth(bufferText = bufferText, burstText = burstText, underruns = underruns)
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
