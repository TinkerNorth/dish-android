// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.source.screen.AudioOutputDeviceFacts
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerNumbers
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.ui.kit.DishTone
import java.util.Locale
import kotlin.math.roundToInt

private const val AUDIO_FRAMES_PER_MS = 48.0

internal enum class LiveReconfigureBanner {
    NONE,
    APPLYING,
    SWITCHING,
}

internal data class LiveReconfigureDispatch(
    val sendToHost: Boolean,
    val bannerKind: LiveReconfigureBanner,
)

internal fun liveReconfigureDispatchAction(
    path: LiveReconfigurePath,
    isMoonlight: Boolean,
    hostSupportsLiveReconfigure: Boolean = true,
): LiveReconfigureDispatch =
    when {
        path == LiveReconfigurePath.NONE -> LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        isMoonlight && path == LiveReconfigurePath.FAST_PATH_1_ATOMIC ->
            LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        !isMoonlight && !hostSupportsLiveReconfigure ->
            LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        path == LiveReconfigurePath.FAST_PATH_1_ATOMIC ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.NONE)
        path == LiveReconfigurePath.FAST_PATH_3_RECONNECT ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.SWITCHING)
        else ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.APPLYING)
    }

internal data class AudioStreamPrefsInput(
    val effectiveChannels: StreamAudioChannelsPreference,
    val effectiveSoundStrategy: StreamSoundStrategyPreference,
    val liveAudio: AudioStreamOverride,
)

internal data class AudioStreamTransientUiInput(
    val routeOverride: AudioStreamRouteChoice?,
    val confirmRoute: AudioStreamRouteChoice?,
    val hasStaged: Boolean,
    val appId: String?,
    val notice: String?,
)

internal data class AudioStreamBuildInput(
    val connectionId: String,
    val isMoonlight: Boolean,
    val isTelevision: Boolean,
    val moonlightSessionChannels: Int?,
    val screen: PcScreen?,
    val features: HostFeatureSet?,
    val status: ViewerStatus?,
    val localMuted: Boolean,
    val audioOutput: AudioOutputDeviceFacts,
    val prefs: AudioStreamPrefsInput,
    val uiState: AudioStreamTransientUiInput,
)

internal fun buildAudioHealthSnapshot(
    context: Context,
    isMoonlight: Boolean,
    moonlightSessionChannels: Int?,
    screen: PcScreen?,
    features: HostFeatureSet?,
    status: ViewerStatus?,
    localMuted: Boolean,
): PlayAudioHealthSnapshot =
    PlayAudioStreamUiMapper(context).buildHealthSnapshot(
        isMoonlight = isMoonlight,
        moonlightSessionChannels = moonlightSessionChannels,
        screen = screen,
        features = features,
        status = status,
        localMuted = localMuted,
    )

internal fun buildAudioStreamUi(
    context: Context,
    input: AudioStreamBuildInput,
): PlayAudioStreamUi = PlayAudioStreamUiMapper(context).buildUi(input)

internal fun channelLayoutLabel(channels: Int): String =
    when (channels) {
        SOUND_CHANNELS_71 -> "7.1"
        SOUND_CHANNELS_51 -> "5.1"
        1 -> "1.0"
        else -> "2.0"
    }

internal fun defaultOpusBitrateKbps(channels: Int): Int =
    when {
        channels >= SOUND_CHANNELS_71 -> 320
        channels >= SOUND_CHANNELS_51 -> 256
        channels == 1 -> 80
        else -> 128
    }

/** Formats the live Opus audio description without hardcoding a frame duration (DRIFT-007). */
internal fun formatOpusAudioLine(
    channels: Int,
    bitrateKbps: Int,
): String = String.format(Locale.ROOT, "Opus \u00B7 48 kHz \u00B7 %s \u00B7 %d kbps", channelLayoutLabel(channels), bitrateKbps)

internal fun framesToMsRounded(frames: Int): Int = (frames.toDouble() / AUDIO_FRAMES_PER_MS).roundToInt().coerceAtLeast(0)

private data class LocalAudioHealth(
    val bufferText: String?,
    val burstText: String?,
    val underruns: Int?,
)

private class PlayAudioStreamUiMapper(
    private val context: Context,
) {
    fun buildHealthSnapshot(
        isMoonlight: Boolean,
        moonlightSessionChannels: Int?,
        screen: PcScreen?,
        features: HostFeatureSet?,
        status: ViewerStatus?,
        localMuted: Boolean,
    ): PlayAudioHealthSnapshot {
        val hostSupportsSound = isMoonlight || features?.sound != false
        val viewingSound = if (isMoonlight) !localMuted else screen?.viewing?.sound == true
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
        val activeChannels = resolveActiveChannels(isMoonlight, moonlightSessionChannels, screen, numbers)
        return PlayAudioHealthSnapshot(
            statusText = statusText,
            statusTone = statusTone,
            formatText = buildFormatLine(isMoonlight, viewingSound, screen?.state?.stream, numbers, activeChannels),
            captureText = formatHostCaptureLine(isMoonlight, screen, features),
            bufferText = health.bufferText,
            burstText = health.burstText,
            underrunCount = health.underruns,
        )
    }

    fun buildUi(input: AudioStreamBuildInput): PlayAudioStreamUi {
        val screen = input.screen
        val features = input.features
        val hostSupportsSound = input.isMoonlight || features?.sound != false
        val viewingSound = if (input.isMoonlight) !input.localMuted else screen?.viewing?.sound == true
        val numbers = input.status?.numbers
        val (statusText, statusTone) =
            resolveAudioStatusLine(
                hostSupportsSound = hostSupportsSound,
                viewingSound = viewingSound,
                localMuted = input.localMuted,
                soundPlaying = numbers?.soundPlaying == true,
                audioPlace = screen?.state?.audio?.on,
                audioRoute = screen?.state?.audio?.route,
            )
        val health = buildLocalAudioHealth(viewingSound && !input.localMuted, numbers)
        val activeChannels = resolveActiveChannels(input.isMoonlight, input.moonlightSessionChannels, screen, numbers)
        val autoAudioSummary =
            context.getString(
                R.string.dish_audio_auto_resolved,
                channelLayoutLabel(input.audioOutput.maxChannels),
                input.audioOutput.outputLabel,
            )
        return PlayAudioStreamUi(
            statusText = statusText,
            statusTone = statusTone,
            formatText = buildFormatLine(input.isMoonlight, viewingSound, screen?.state?.stream, numbers, activeChannels),
            captureText = formatHostCaptureLine(input.isMoonlight, screen, features),
            bufferText = health.bufferText,
            burstText = health.burstText,
            underrunCount = health.underruns,
            isMoonlight = input.isMoonlight,
            hostSupportsSound = hostSupportsSound,
            routeChoice = resolveRouteChoice(screen, input.uiState.routeOverride),
            receivingSoundStream = viewingSound,
            localMuteChoice = if (input.localMuted) AudioLocalMuteChoice.MUTED_LOCALLY else AudioLocalMuteChoice.ACTIVE,
            audioChannels = input.prefs.effectiveChannels,
            audioChannelsCustom = input.prefs.liveAudio.channels != null,
            autoAudioSummary = autoAudioSummary,
            captureMismatchBanner =
                buildCaptureMismatchBanner(input.isMoonlight, viewingSound, screen?.state?.stream?.capturedChannels, activeChannels),
            soundStrategy = input.prefs.effectiveSoundStrategy,
            soundStrategyCustom = input.prefs.liveAudio.soundStrategy != null,
            soundStrategyLockedByHost = isSoundStrategyLockedOnHost(screen, features),
            moveHereConfirmPrompt = buildMoveHereConfirmPrompt(input.isTelevision, input.uiState.confirmRoute),
            hasStagedReconnectChanges = input.uiState.hasStaged,
            canSaveForGame = !input.uiState.appId.isNullOrBlank(),
            canSaveForPc = input.connectionId.isNotBlank(),
            hasCustomAudioOverrides = !input.prefs.liveAudio.isEmpty,
            statusNotice = input.uiState.notice,
        )
    }

    private fun isSoundStrategyLockedOnHost(
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): Boolean {
        val configuredOnHost = features?.screenPipeline?.soundStrategyConfigured
        return screen?.state?.stream?.soundStrategyLocked == true ||
            (!configuredOnHost.isNullOrBlank() && !configuredOnHost.equals("auto", ignoreCase = true))
    }

    private fun formatHostCaptureLine(
        isMoonlight: Boolean,
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): String? =
        if (isMoonlight) {
            null
        } else {
            val stream = screen?.state?.stream
            val strategy = stream?.soundStrategy ?: stream?.telemetry?.soundStrategyActive ?: features?.screenPipeline?.soundStrategyActive
            formatCaptureStrategyLine(strategy, features?.screenPipeline?.soundPeriodMs)
        }

    private fun buildCaptureMismatchBanner(
        isMoonlight: Boolean,
        viewingSound: Boolean,
        capturedChannels: Int?,
        activeChannels: Int,
    ): String? {
        val hasMismatch = !isMoonlight && viewingSound && capturedChannels != null
        if (!hasMismatch || capturedChannels !in 1 until activeChannels) return null
        return context.getString(
            R.string.dish_audio_pc_capture_mismatch,
            channelLayoutLabel(capturedChannels),
            channelLayoutLabel(activeChannels),
        )
    }

    private fun buildMoveHereConfirmPrompt(
        isTelevision: Boolean,
        confirmRoute: AudioStreamRouteChoice?,
    ): String? {
        if (confirmRoute == null) return null
        val deviceName = if (isTelevision) context.getString(R.string.dish_this_tv) else context.getString(R.string.dish_this_phone)
        return context.getString(R.string.dish_move_sound_to_s, deviceName)
    }

    private fun resolveRouteChoice(
        screen: PcScreen?,
        override: AudioStreamRouteChoice?,
    ): AudioStreamRouteChoice {
        if (override != null) return override
        val audio = screen?.state?.audio
        val streamHasSound = screen?.state?.stream?.hasSound == true || screen?.viewing?.sound == true
        return when {
            audio?.route == SoundRoute.OFF -> AudioStreamRouteChoice.OFF
            audio?.route == SoundRoute.ONE_DEVICE && audio.on != ScreenPlace.Here -> AudioStreamRouteChoice.PC_SPEAKERS_ONLY
            !streamHasSound && audio != null && audio.on != ScreenPlace.Here -> AudioStreamRouteChoice.PC_SPEAKERS_ONLY
            else -> AudioStreamRouteChoice.THIS_DEVICE_ONLY
        }
    }

    private fun resolveActiveChannels(
        isMoonlight: Boolean,
        moonlightSessionChannels: Int?,
        screen: PcScreen?,
        numbers: ViewerNumbers?,
    ): Int =
        if (isMoonlight) {
            numbers?.soundChannels?.takeIf { it > 0 } ?: moonlightSessionChannels ?: SOUND_CHANNELS
        } else {
            numbers?.soundChannels?.takeIf { it > 0 } ?: screen?.state?.stream?.audioChannels ?: SOUND_CHANNELS
        }

    private fun buildFormatLine(
        isMoonlight: Boolean,
        viewingSound: Boolean,
        stream: ScreenStream?,
        numbers: ViewerNumbers?,
        activeChannels: Int,
    ): String {
        if (!isMoonlight && !viewingSound && stream?.hasSound != true) {
            return context.getString(R.string.play_audio_capture_inactive)
        }
        val channels = numbers?.soundChannels?.takeIf { it > 0 } ?: activeChannels
        val bitrateKbps = stream?.audioBitrateKbps?.takeIf { it > 0 } ?: defaultOpusBitrateKbps(channels)
        return formatOpusAudioLine(channels, bitrateKbps)
    }

    private fun buildLocalAudioHealth(
        showHealth: Boolean,
        numbers: ViewerNumbers?,
    ): LocalAudioHealth {
        if (!showHealth || numbers == null) return LocalAudioHealth(null, null, null)
        val bufferText =
            if (numbers.soundWantedFrames > 0) {
                context.getString(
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
                context.resources.getQuantityString(
                    R.plurals.play_audio_burst_value_sd,
                    numbers.soundBurstFrames,
                    burstMs,
                    numbers.soundBurstFrames,
                )
            } else {
                null
            }
        return LocalAudioHealth(bufferText, burstText, if (numbers.soundPlaying) numbers.soundTimesDry else null)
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
            !hostSupportsSound -> context.getString(R.string.play_audio_status_unsupported) to DishTone.WARNING
            localMuted -> context.getString(R.string.play_audio_status_local_muted) to DishTone.MUTED
            viewingSound && soundPlaying -> context.getString(R.string.play_audio_status_playing) to DishTone.SUCCESS
            viewingSound -> context.getString(R.string.play_audio_status_waiting) to DishTone.PRIMARY
            audioPlace is ScreenPlace.Cast -> context.getString(R.string.play_audio_status_cast_s, audioPlace.name) to DishTone.MUTED
            audioPlace == ScreenPlace.AnotherDevice -> context.getString(R.string.play_audio_status_other_device) to DishTone.MUTED
            audioRoute == SoundRoute.OFF -> context.getString(R.string.play_audio_status_off) to DishTone.MUTED
            else -> context.getString(R.string.play_audio_status_off) to DishTone.MUTED
        }

    private fun formatCaptureStrategyLine(
        strategy: HostSoundStrategy?,
        periodMs: Double?,
    ): String {
        val base =
            when (strategy) {
                HostSoundStrategy.VIRTUAL_SINK -> context.getString(R.string.play_audio_capture_virtual_active)
                HostSoundStrategy.LOOPBACK_SHARED -> context.getString(R.string.play_audio_capture_shared_active)
                null -> context.getString(R.string.play_audio_capture_inactive)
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
}
