// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Strictly video-only stream configuration (9 knobs, D-110).
 * Audio preferences live exclusively in [AudioStreamConfig] so saving or resetting Video
 * never touches Audio and vice versa (DRIFT-006).
 */
data class VideoStreamConfig(
    val resolution: StreamResolutionPreset = StreamResolutionPreset.AUTO,
    val refreshRateHz: Int = STREAM_REFRESH_AUTO_HZ,
    val hdr: StreamHdrPreference = StreamHdrPreference.AUTO,
    val bitrateMbps: Int = STREAM_BITRATE_AUTO_MBPS,
    val pacing: StreamFramePacing = StreamFramePacing.BALANCED,
    val codec: StreamCodecPreference = StreamCodecPreference.AUTO,
    val chroma: StreamChromaPreference = StreamChromaPreference.YUV_420,
    val displayStrategy: StreamDisplayStrategyPreference = StreamDisplayStrategyPreference.AUTO,
    val sessionMode: StreamSessionModePreference = StreamSessionModePreference.AUTO,
) {
    val isAllAuto: Boolean
        get() =
            resolution == StreamResolutionPreset.AUTO &&
                refreshRateHz == STREAM_REFRESH_AUTO_HZ &&
                hdr == StreamHdrPreference.AUTO &&
                bitrateMbps == STREAM_BITRATE_AUTO_MBPS &&
                pacing == StreamFramePacing.BALANCED &&
                codec == StreamCodecPreference.AUTO &&
                chroma == StreamChromaPreference.YUV_420 &&
                displayStrategy == StreamDisplayStrategyPreference.AUTO &&
                sessionMode == StreamSessionModePreference.AUTO

    fun normalized(): VideoStreamConfig =
        copy(
            refreshRateHz = clampStreamRefreshHz(refreshRateHz),
            bitrateMbps = clampStreamBitrateMbps(bitrateMbps),
        )
}

/** Sparse video-only override across all 9 video knobs. */
data class VideoStreamOverride(
    val resolution: StreamResolutionPreset? = null,
    val refreshRateHz: Int? = null,
    val hdr: StreamHdrPreference? = null,
    val bitrateMbps: Int? = null,
    val pacing: StreamFramePacing? = null,
    val codec: StreamCodecPreference? = null,
    val chroma: StreamChromaPreference? = null,
    val displayStrategy: StreamDisplayStrategyPreference? = null,
    val sessionMode: StreamSessionModePreference? = null,
) {
    val overrideCount: Int
        get() {
            var count = 0
            if (resolution != null) count++
            if (refreshRateHz != null) count++
            if (hdr != null) count++
            if (bitrateMbps != null) count++
            if (pacing != null) count++
            if (codec != null) count++
            if (chroma != null) count++
            if (displayStrategy != null) count++
            if (sessionMode != null) count++
            return count
        }

    val isEmpty: Boolean get() = overrideCount == 0

    fun normalized(): VideoStreamOverride =
        copy(
            refreshRateHz = refreshRateHz?.let(::clampStreamRefreshHz),
            bitrateMbps = bitrateMbps?.let(::clampStreamBitrateMbps),
        )

    fun mergedOver(base: VideoStreamOverride): VideoStreamOverride =
        VideoStreamOverride(
            resolution = resolution ?: base.resolution,
            refreshRateHz = refreshRateHz ?: base.refreshRateHz,
            hdr = hdr ?: base.hdr,
            bitrateMbps = bitrateMbps ?: base.bitrateMbps,
            pacing = pacing ?: base.pacing,
            codec = codec ?: base.codec,
            chroma = chroma ?: base.chroma,
            displayStrategy = displayStrategy ?: base.displayStrategy,
            sessionMode = sessionMode ?: base.sessionMode,
        )

    companion object {
        val EMPTY = VideoStreamOverride()
        val ALL_AUTO =
            VideoStreamOverride(
                resolution = StreamResolutionPreset.AUTO,
                refreshRateHz = STREAM_REFRESH_AUTO_HZ,
                hdr = StreamHdrPreference.AUTO,
                bitrateMbps = STREAM_BITRATE_AUTO_MBPS,
                pacing = StreamFramePacing.BALANCED,
                codec = StreamCodecPreference.AUTO,
                chroma = StreamChromaPreference.YUV_420,
                displayStrategy = StreamDisplayStrategyPreference.AUTO,
                sessionMode = StreamSessionModePreference.AUTO,
            )
    }
}

/** Strictly audio-only stream configuration (2 knobs, D-110). */
data class AudioStreamConfig(
    val channels: StreamAudioChannelsPreference = StreamAudioChannelsPreference.AUTO,
    val soundStrategy: StreamSoundStrategyPreference = StreamSoundStrategyPreference.AUTO,
) {
    val isAllAuto: Boolean
        get() = channels == StreamAudioChannelsPreference.AUTO && soundStrategy == StreamSoundStrategyPreference.AUTO
}

/** Sparse audio-only override across the 2 audio knobs. */
data class AudioStreamOverride(
    val channels: StreamAudioChannelsPreference? = null,
    val soundStrategy: StreamSoundStrategyPreference? = null,
) {
    val isEmpty: Boolean get() = channels == null && soundStrategy == null

    fun mergedOver(base: AudioStreamOverride): AudioStreamOverride =
        AudioStreamOverride(
            channels = channels ?: base.channels,
            soundStrategy = soundStrategy ?: base.soundStrategy,
        )

    companion object {
        val EMPTY = AudioStreamOverride()
    }
}

data class StreamDomainConfig(
    val video: VideoStreamConfig = VideoStreamConfig(),
    val audio: AudioStreamConfig = AudioStreamConfig(),
)

data class StreamDomainOverride(
    val video: VideoStreamOverride = VideoStreamOverride.EMPTY,
    val audio: AudioStreamOverride = AudioStreamOverride.EMPTY,
)

fun StreamQuickSettings.toVideoConfig(): VideoStreamConfig =
    VideoStreamConfig(
        resolution = resolution,
        refreshRateHz = refreshRateHz,
        hdr = hdr,
        bitrateMbps = bitrateMbps,
        pacing = pacing,
        codec = codec,
        chroma = chroma,
        displayStrategy = displayStrategy,
        sessionMode = sessionMode,
    )

fun StreamQuickSettings.toAudioConfig(): AudioStreamConfig =
    AudioStreamConfig(
        channels = audioChannels,
        soundStrategy = soundStrategy,
    )

fun StreamSettingsOverride.toVideoOverride(): VideoStreamOverride =
    VideoStreamOverride(
        resolution = resolution,
        refreshRateHz = refreshRateHz,
        hdr = hdr,
        bitrateMbps = bitrateMbps,
        pacing = pacing,
        codec = codec,
        chroma = chroma,
        displayStrategy = displayStrategy,
        sessionMode = sessionMode,
    )

fun StreamSettingsOverride.toAudioOverride(): AudioStreamOverride =
    AudioStreamOverride(
        channels = audioChannels,
        soundStrategy = soundStrategy,
    )

fun StreamSettingsOverride.withVideoOverride(video: VideoStreamOverride): StreamSettingsOverride =
    copy(
        resolution = video.resolution,
        refreshRateHz = video.refreshRateHz,
        hdr = video.hdr,
        bitrateMbps = video.bitrateMbps,
        pacing = video.pacing,
        codec = video.codec,
        chroma = video.chroma,
        displayStrategy = video.displayStrategy,
        sessionMode = video.sessionMode,
    )

fun StreamSettingsOverride.withAudioOverride(audio: AudioStreamOverride): StreamSettingsOverride =
    copy(
        audioChannels = audio.channels,
        soundStrategy = audio.soundStrategy,
    )

fun mergeStreamDomainOverrides(
    video: VideoStreamOverride,
    audio: AudioStreamOverride,
): StreamSettingsOverride =
    StreamSettingsOverride(
        resolution = video.resolution,
        refreshRateHz = video.refreshRateHz,
        hdr = video.hdr,
        bitrateMbps = video.bitrateMbps,
        pacing = video.pacing,
        codec = video.codec,
        chroma = video.chroma,
        audioChannels = audio.channels,
        displayStrategy = video.displayStrategy,
        sessionMode = video.sessionMode,
        soundStrategy = audio.soundStrategy,
    )

fun classifyVideoReconfigurePath(
    before: VideoStreamConfig,
    after: VideoStreamConfig,
    isMoonlight: Boolean,
): LiveReconfigurePath {
    val a = before.normalized()
    val b = after.normalized()
    if (a == b) return LiveReconfigurePath.NONE
    val pacingOnly = a.copy(pacing = b.pacing) == b
    val fastPath1 = a.copy(bitrateMbps = b.bitrateMbps, pacing = b.pacing) == b
    val fastPath3 = a.codec != b.codec || a.chroma != b.chroma
    return when {
        isMoonlight && pacingOnly -> LiveReconfigurePath.FAST_PATH_1_ATOMIC
        isMoonlight -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        fastPath3 -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        fastPath1 -> LiveReconfigurePath.FAST_PATH_1_ATOMIC
        else -> LiveReconfigurePath.FAST_PATH_2_IN_PLACE
    }
}

fun classifyAudioReconfigurePath(
    before: AudioStreamConfig,
    after: AudioStreamConfig,
    isMoonlight: Boolean,
    liveAudioSwitchSupported: Boolean,
): LiveReconfigurePath {
    if (before == after) return LiveReconfigurePath.NONE
    val channelsChanged = before.channels != after.channels
    val strategyChanged = before.soundStrategy != after.soundStrategy
    return when {
        isMoonlight && channelsChanged -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        isMoonlight -> LiveReconfigurePath.NONE
        channelsChanged && liveAudioSwitchSupported -> LiveReconfigurePath.FAST_PATH_2_IN_PLACE
        channelsChanged -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        strategyChanged -> LiveReconfigurePath.FAST_PATH_1_ATOMIC
        else -> LiveReconfigurePath.NONE
    }
}
