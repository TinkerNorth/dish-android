// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Per-PC 6-control Stream Quick Settings (D-101). Every control defaults to Auto so zero
 * configuration is required out of the box, while power users can tune resolution/refresh,
 * bitrate (5..250 Mbps), HDR, frame pacing, codec, and surround sound per PC.
 */
enum class StreamResolutionPreset(
    val wire: String,
    val width: Int?,
    val height: Int?,
) {
    AUTO("auto", null, null),
    HD_720("720p", 1280, 720),
    FHD_1080("1080p", 1920, 1080),
    QHD_1440("1440p", 2560, 1440),
    UHD_4K("4k", 3840, 2160),
}

enum class StreamFramePacing(
    val wire: String,
) {
    LOWEST_LATENCY("lowest_latency"),
    BALANCED("balanced"),
    SMOOTH("smooth"),
}

enum class StreamHdrPreference(
    val wire: String,
) {
    AUTO("auto"),
    OFF("off"),
}

enum class StreamCodecPreference(
    val wire: String,
) {
    AUTO("auto"),
    AV1("av1"),
    HEVC("hevc"),
    H264("h264"),
}

enum class StreamAudioChannelsPreference(
    val wire: String,
    val channels: Int?,
) {
    AUTO("auto", null),
    STEREO("stereo", SOUND_CHANNELS),
    SURROUND_51("5.1", SOUND_CHANNELS_51),
    SURROUND_71("7.1", SOUND_CHANNELS_71),
}

const val STREAM_BITRATE_AUTO_MBPS = 0
const val STREAM_BITRATE_MIN_MBPS = 5
const val STREAM_BITRATE_MAX_MBPS = 250

data class StreamQuickSettings(
    val resolution: StreamResolutionPreset = StreamResolutionPreset.AUTO,
    // 0 = Auto; otherwise clamped to 5..250 Mbps.
    val bitrateMbps: Int = STREAM_BITRATE_AUTO_MBPS,
    val hdr: StreamHdrPreference = StreamHdrPreference.AUTO,
    val pacing: StreamFramePacing = StreamFramePacing.LOWEST_LATENCY,
    val codec: StreamCodecPreference = StreamCodecPreference.AUTO,
    val audioChannels: StreamAudioChannelsPreference = StreamAudioChannelsPreference.AUTO,
) {
    val isAllAuto: Boolean
        get() =
            resolution == StreamResolutionPreset.AUTO &&
                bitrateMbps == STREAM_BITRATE_AUTO_MBPS &&
                hdr == StreamHdrPreference.AUTO &&
                pacing == StreamFramePacing.LOWEST_LATENCY &&
                codec == StreamCodecPreference.AUTO &&
                audioChannels == StreamAudioChannelsPreference.AUTO
}

fun clampStreamBitrateMbps(mbps: Int): Int =
    if (mbps <= 0) STREAM_BITRATE_AUTO_MBPS else mbps.coerceIn(STREAM_BITRATE_MIN_MBPS, STREAM_BITRATE_MAX_MBPS)

fun streamResolutionPresetOf(wire: String?): StreamResolutionPreset =
    StreamResolutionPreset.entries.firstOrNull { it.wire == wire } ?: StreamResolutionPreset.AUTO

fun streamFramePacingOf(wire: String?): StreamFramePacing =
    StreamFramePacing.entries.firstOrNull { it.wire == wire } ?: StreamFramePacing.LOWEST_LATENCY

fun streamHdrPreferenceOf(wire: String?): StreamHdrPreference =
    StreamHdrPreference.entries.firstOrNull { it.wire == wire } ?: StreamHdrPreference.AUTO

fun streamCodecPreferenceOf(wire: String?): StreamCodecPreference =
    StreamCodecPreference.entries.firstOrNull { it.wire == wire } ?: StreamCodecPreference.AUTO

fun streamAudioChannelsPreferenceOf(wire: String?): StreamAudioChannelsPreference =
    StreamAudioChannelsPreference.entries.firstOrNull { it.wire == wire } ?: StreamAudioChannelsPreference.AUTO
