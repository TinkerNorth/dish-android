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
import com.tinkernorth.dish.core.model.clampStreamRefreshHz
import com.tinkernorth.dish.core.model.streamAudioChannelsPreferenceOf
import com.tinkernorth.dish.core.model.streamChromaPreferenceOf
import com.tinkernorth.dish.core.model.streamCodecPreferenceOf
import com.tinkernorth.dish.core.model.streamDisplayStrategyPreferenceOf
import com.tinkernorth.dish.core.model.streamFramePacingOf
import com.tinkernorth.dish.core.model.streamHdrPreferenceOf
import com.tinkernorth.dish.core.model.streamResolutionPresetOf
import com.tinkernorth.dish.core.model.streamSessionModePreferenceOf
import com.tinkernorth.dish.core.model.streamSoundStrategyPreferenceOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 1 Global device-wide stream defaults (D-103): every knob defaults to Auto (or Balanced
 * frame pacing / 4:2:0 color) and is inherited by every PC and game unless overridden.
 */
@Singleton
class GlobalStreamSettingsStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<StreamQuickSettings>(
            initialState = loadGlobalStreamSettings(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun update(settings: StreamQuickSettings) {
            val normalized = settings.normalized()
            prefs.edit { putString(PREF_DEFAULTS, encodeGlobalStreamSettings(normalized)) }
            setState(normalized)
        }

        fun reset() {
            val defaults = StreamQuickSettings()
            prefs.edit { remove(PREF_DEFAULTS) }
            setState(defaults)
        }

        companion object {
            const val PREFS_NAME = "dish_global_stream_settings"
            const val PREF_DEFAULTS = "stream_defaults"
        }
    }

@Serializable
internal data class PersistedStreamOverrideDto(
    val resolution: String? = null,
    val refreshRateHz: Int? = null,
    val hdr: String? = null,
    val bitrateMbps: Int? = null,
    val pacing: String? = null,
    val codec: String? = null,
    val chroma: String? = null,
    val audioChannels: String? = null,
    val displayStrategy: String? = null,
    val sessionMode: String? = null,
    val soundStrategy: String? = null,
)

private val streamSettingsJson =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

internal fun encodeStreamOverride(override: StreamSettingsOverride): String {
    val n = override.normalized()
    val dto =
        PersistedStreamOverrideDto(
            resolution = n.resolution?.wire,
            refreshRateHz = n.refreshRateHz,
            hdr = n.hdr?.wire,
            bitrateMbps = n.bitrateMbps,
            pacing = n.pacing?.wire,
            codec = n.codec?.wire,
            chroma = n.chroma?.wire,
            audioChannels = n.audioChannels?.wire,
            displayStrategy = n.displayStrategy?.wire,
            sessionMode = n.sessionMode?.wire,
            soundStrategy = n.soundStrategy?.wire,
        )
    return streamSettingsJson.encodeToString(PersistedStreamOverrideDto.serializer(), dto)
}

internal fun decodeStreamOverride(raw: String?): StreamSettingsOverride {
    if (raw.isNullOrBlank()) return StreamSettingsOverride.EMPTY
    val dto =
        runCatching { streamSettingsJson.decodeFromString(PersistedStreamOverrideDto.serializer(), raw) }
            .getOrNull() ?: return StreamSettingsOverride.EMPTY
    return StreamSettingsOverride(
        resolution = dto.resolution?.let(::streamResolutionPresetOf),
        refreshRateHz = dto.refreshRateHz?.let(::clampStreamRefreshHz),
        hdr = dto.hdr?.let(::streamHdrPreferenceOf),
        bitrateMbps = dto.bitrateMbps?.let(::clampStreamBitrateMbps),
        pacing = dto.pacing?.let(::streamFramePacingOf),
        codec = dto.codec?.let(::streamCodecPreferenceOf),
        chroma = dto.chroma?.let(::streamChromaPreferenceOf),
        audioChannels = dto.audioChannels?.let(::streamAudioChannelsPreferenceOf),
        displayStrategy = dto.displayStrategy?.let(::streamDisplayStrategyPreferenceOf),
        sessionMode = dto.sessionMode?.let(::streamSessionModePreferenceOf),
        soundStrategy = dto.soundStrategy?.let(::streamSoundStrategyPreferenceOf),
    )
}

internal fun encodeGlobalStreamSettings(s: StreamQuickSettings): String {
    val n = s.normalized()
    val dto =
        PersistedStreamOverrideDto(
            resolution = n.resolution.wire,
            refreshRateHz = n.refreshRateHz,
            hdr = n.hdr.wire,
            bitrateMbps = n.bitrateMbps,
            pacing = n.pacing.wire,
            codec = n.codec.wire,
            chroma = n.chroma.wire,
            audioChannels = n.audioChannels.wire,
            displayStrategy = n.displayStrategy.wire,
            sessionMode = n.sessionMode.wire,
            soundStrategy = n.soundStrategy.wire,
        )
    return streamSettingsJson.encodeToString(PersistedStreamOverrideDto.serializer(), dto)
}

internal fun decodeGlobalStreamSettings(raw: String?): StreamQuickSettings {
    if (raw.isNullOrBlank()) return StreamQuickSettings()
    val dto =
        runCatching { streamSettingsJson.decodeFromString(PersistedStreamOverrideDto.serializer(), raw) }
            .getOrNull() ?: return StreamQuickSettings()
    return StreamQuickSettings(
        resolution = streamResolutionPresetOf(dto.resolution),
        refreshRateHz = clampStreamRefreshHz(dto.refreshRateHz ?: 0),
        hdr = streamHdrPreferenceOf(dto.hdr),
        bitrateMbps = clampStreamBitrateMbps(dto.bitrateMbps ?: 0),
        pacing = streamFramePacingOf(dto.pacing),
        codec = streamCodecPreferenceOf(dto.codec),
        chroma = streamChromaPreferenceOf(dto.chroma),
        audioChannels = streamAudioChannelsPreferenceOf(dto.audioChannels),
        displayStrategy = streamDisplayStrategyPreferenceOf(dto.displayStrategy),
        sessionMode = streamSessionModePreferenceOf(dto.sessionMode),
        soundStrategy = streamSoundStrategyPreferenceOf(dto.soundStrategy),
    )
}

private fun loadGlobalStreamSettings(context: Context): StreamQuickSettings {
    val prefs = context.getSharedPreferences(GlobalStreamSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    return decodeGlobalStreamSettings(prefs.getString(GlobalStreamSettingsStore.PREF_DEFAULTS, null))
}
