// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

fun clampStreamBitrateMbps(mbps: Int): Int =
    if (mbps <= 0) STREAM_BITRATE_AUTO_MBPS else mbps.coerceIn(STREAM_BITRATE_MIN_MBPS, STREAM_BITRATE_MAX_MBPS)

fun clampStreamRefreshHz(hz: Int): Int = if (hz <= 0) STREAM_REFRESH_AUTO_HZ else hz.coerceIn(STREAM_REFRESH_MIN_HZ, STREAM_REFRESH_MAX_HZ)

fun streamResolutionPresetOf(wire: String?): StreamResolutionPreset =
    StreamResolutionPreset.entries.firstOrNull { it.wire == wire } ?: StreamResolutionPreset.AUTO

fun streamFramePacingOf(wire: String?): StreamFramePacing =
    StreamFramePacing.entries.firstOrNull { it.wire == wire } ?: StreamFramePacing.BALANCED

fun streamHdrPreferenceOf(wire: String?): StreamHdrPreference =
    when (wire) {
        "on", "hdr10" -> StreamHdrPreference.ON
        "off", "sdr" -> StreamHdrPreference.OFF
        else -> StreamHdrPreference.AUTO
    }

fun streamCodecPreferenceOf(wire: String?): StreamCodecPreference =
    StreamCodecPreference.entries.firstOrNull { it.wire == wire } ?: StreamCodecPreference.AUTO

fun streamChromaPreferenceOf(wire: String?): StreamChromaPreference =
    StreamChromaPreference.entries.firstOrNull { it.wire == wire } ?: StreamChromaPreference.YUV_420

fun streamAudioChannelsPreferenceOf(wire: String?): StreamAudioChannelsPreference =
    StreamAudioChannelsPreference.entries.firstOrNull { it.wire == wire } ?: StreamAudioChannelsPreference.AUTO

fun streamDisplayStrategyPreferenceOf(wire: String?): StreamDisplayStrategyPreference =
    StreamDisplayStrategyPreference.entries.firstOrNull { it.wire == wire } ?: StreamDisplayStrategyPreference.AUTO

fun streamSessionModePreferenceOf(wire: String?): StreamSessionModePreference =
    StreamSessionModePreference.entries.firstOrNull { it.wire == wire } ?: StreamSessionModePreference.AUTO

fun streamSoundStrategyPreferenceOf(wire: String?): StreamSoundStrategyPreference =
    when (wire) {
        StreamSoundStrategyPreference.VIRTUAL.wire, "virtual" -> StreamSoundStrategyPreference.VIRTUAL
        StreamSoundStrategyPreference.SHARED.wire, "shared" -> StreamSoundStrategyPreference.SHARED
        else -> StreamSoundStrategyPreference.AUTO
    }
