// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.clampStreamBitrateMbps
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.model.streamAudioChannelsPreferenceOf
import com.tinkernorth.dish.core.model.streamCodecPreferenceOf
import com.tinkernorth.dish.core.model.streamFramePacingOf
import com.tinkernorth.dish.core.model.streamHdrPreferenceOf
import com.tinkernorth.dish.core.model.streamResolutionPresetOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 2 Per-PC sparse stream override persistence keyed by `hostId` (D-103, amending D-101).
 * Unset fields inherit Tier 1 ([GlobalStreamSettingsStore]). Retains full read compatibility
 * with legacy pipe-encoded entries.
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

        private val _overrides = MutableStateFlow(loadAllHostOverrides(context))
        val overrides: StateFlow<Map<String, StreamSettingsOverride>> = _overrides.asStateFlow()

        fun overrideForHost(hostId: String): StreamSettingsOverride = _overrides.value[hostId] ?: StreamSettingsOverride.EMPTY

        fun hasOverrides(hostId: String): Boolean = !overrideForHost(hostId).isEmpty

        fun updateOverride(
            hostId: String,
            override: StreamSettingsOverride,
        ) {
            val normalized = override.normalized()
            if (normalized.isEmpty) {
                reset(hostId)
                return
            }
            val encoded = encodeStreamOverride(normalized)
            prefs.edit {
                putString(OVERRIDE_PREFIX + hostId, encoded)
                remove(HOST_PREFIX + hostId)
            }
            _overrides.value = _overrides.value + (hostId to normalized)
            setState(state.value + (hostId to applyOverrideToDefaults(normalized)))
        }

        fun forHost(hostId: String): StreamQuickSettings = state.value[hostId] ?: StreamQuickSettings()

        fun update(
            hostId: String,
            settings: StreamQuickSettings,
        ) {
            val normalized = settings.normalized()
            val sparse = sparseOverrideFrom(normalized)
            updateOverride(hostId, sparse)
        }

        fun reset(hostId: String) {
            prefs.edit {
                remove(HOST_PREFIX + hostId)
                remove(OVERRIDE_PREFIX + hostId)
            }
            _overrides.value = _overrides.value - hostId
            setState(state.value - hostId)
        }

        companion object {
            const val PREFS_NAME = "dish_stream_quick_settings"
            const val HOST_PREFIX = "qs:"
            const val OVERRIDE_PREFIX = "qso:"
        }
    }

private fun applyOverrideToDefaults(override: StreamSettingsOverride): StreamQuickSettings {
    val d = StreamQuickSettings()
    return StreamQuickSettings(
        resolution = override.resolution ?: d.resolution,
        refreshRateHz = override.refreshRateHz ?: d.refreshRateHz,
        bitrateMbps = override.bitrateMbps ?: d.bitrateMbps,
        hdr = override.hdr ?: d.hdr,
        pacing = override.pacing ?: d.pacing,
        codec = override.codec ?: d.codec,
        chroma = override.chroma ?: d.chroma,
        audioChannels = override.audioChannels ?: d.audioChannels,
        displayStrategy = override.displayStrategy ?: d.displayStrategy,
        sessionMode = override.sessionMode ?: d.sessionMode,
        soundStrategy = override.soundStrategy ?: d.soundStrategy,
    )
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
    if (raw.trimStart().startsWith("{")) return decodeGlobalStreamSettings(raw)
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

private fun loadAllHostOverrides(context: Context): Map<String, StreamSettingsOverride> {
    val prefs = context.getSharedPreferences(StreamQuickSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val result = LinkedHashMap<String, StreamSettingsOverride>()
    for ((key, value) in prefs.all) {
        val text = value as? String ?: continue
        accumulateHostOverride(key, text, result)
    }
    return result
}

private fun accumulateHostOverride(
    key: String,
    text: String,
    result: MutableMap<String, StreamSettingsOverride>,
) {
    if (key.startsWith(StreamQuickSettingsStore.OVERRIDE_PREFIX)) {
        val hostId = key.removePrefix(StreamQuickSettingsStore.OVERRIDE_PREFIX)
        val parsed = decodeStreamOverride(text)
        if (!parsed.isEmpty) result[hostId] = parsed
    } else if (key.startsWith(StreamQuickSettingsStore.HOST_PREFIX)) {
        val hostId = key.removePrefix(StreamQuickSettingsStore.HOST_PREFIX)
        if (hostId !in result) {
            val sparse = sparseOverrideFrom(decodeQuickSettings(text))
            if (!sparse.isEmpty) result[hostId] = sparse
        }
    }
}

private fun loadAllQuickSettings(context: Context): Map<String, StreamQuickSettings> =
    loadAllHostOverrides(context).mapValues { (_, override) -> applyOverrideToDefaults(override) }
