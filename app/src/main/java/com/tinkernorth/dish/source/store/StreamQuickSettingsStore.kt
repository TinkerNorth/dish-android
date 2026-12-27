// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.clampStreamBitrateMbps
import com.tinkernorth.dish.core.model.streamAudioChannelsPreferenceOf
import com.tinkernorth.dish.core.model.streamCodecPreferenceOf
import com.tinkernorth.dish.core.model.streamFramePacingOf
import com.tinkernorth.dish.core.model.streamHdrPreferenceOf
import com.tinkernorth.dish.core.model.streamResolutionPresetOf
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-PC persistence for the 6-control [StreamQuickSettings] (D-101).
 * Defaults to all-Auto for every PC so zero setup is required before streaming.
 */
@Singleton
class StreamQuickSettingsStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<Map<String, StreamQuickSettings>>(
            initialState = loadAllQuickSettings(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun forHost(hostId: String): StreamQuickSettings = state.value[hostId] ?: StreamQuickSettings()

        fun update(
            hostId: String,
            settings: StreamQuickSettings,
        ) {
            val normalized = settings.copy(bitrateMbps = clampStreamBitrateMbps(settings.bitrateMbps))
            val encoded = encodeQuickSettings(normalized)
            prefs.edit { putString(HOST_PREFIX + hostId, encoded) }
            setState(state.value + (hostId to normalized))
        }

        fun reset(hostId: String) {
            prefs.edit { remove(HOST_PREFIX + hostId) }
            setState(state.value - hostId)
        }

        companion object {
            const val PREFS_NAME = "dish_stream_quick_settings"
            const val HOST_PREFIX = "qs:"
        }
    }

internal fun encodeQuickSettings(s: StreamQuickSettings): String =
    listOf(
        s.resolution.wire,
        s.bitrateMbps.toString(),
        s.hdr.wire,
        s.pacing.wire,
        s.codec.wire,
        s.audioChannels.wire,
    ).joinToString("|")

internal fun decodeQuickSettings(raw: String?): StreamQuickSettings {
    if (raw.isNullOrBlank()) return StreamQuickSettings()
    val parts = raw.split('|')
    if (parts.size < 6) return StreamQuickSettings()
    return StreamQuickSettings(
        resolution = streamResolutionPresetOf(parts[0]),
        bitrateMbps = clampStreamBitrateMbps(parts[1].toIntOrNull() ?: 0),
        hdr = streamHdrPreferenceOf(parts[2]),
        pacing = streamFramePacingOf(parts[3]),
        codec = streamCodecPreferenceOf(parts[4]),
        audioChannels = streamAudioChannelsPreferenceOf(parts[5]),
    )
}

private fun loadAllQuickSettings(context: Context): Map<String, StreamQuickSettings> {
    val prefs = context.getSharedPreferences(StreamQuickSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val result = LinkedHashMap<String, StreamQuickSettings>()
    for ((key, value) in prefs.all) {
        if (!key.startsWith(StreamQuickSettingsStore.HOST_PREFIX)) continue
        val text = value as? String ?: continue
        result[key.removePrefix(StreamQuickSettingsStore.HOST_PREFIX)] = decodeQuickSettings(text)
    }
    return result
}
