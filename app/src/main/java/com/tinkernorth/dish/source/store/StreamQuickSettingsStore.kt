// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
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
import com.tinkernorth.dish.repository.SafeJsonPrefKeyed
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 2 Per-PC sparse stream override persistence keyed by `hostId` (D-103, amending D-101).
 * Unset fields inherit Tier 1 ([GlobalStreamSettingsStore]). Retains full read compatibility
 * with legacy pipe-encoded entries while protecting unreadable JSON entries via [SafeJsonPrefKeyed].
 */
@Singleton
class StreamQuickSettingsStore private constructor(
    private val storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
    initialOverrides: Map<String, StreamSettingsOverride>,
) : AbstractStateSource<Map<String, StreamQuickSettings>>(
        initialState = initialOverrides.mapValues { (_, override) -> applyOverrideToDefaults(override) },
    ) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    private constructor(
        prefs: SharedPreferences,
    ) : this(prefs, createQuickSettingsStorage(prefs))

    private constructor(
        prefs: SharedPreferences,
        storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
    ) : this(storage, loadAllHostOverrides(prefs, storage))

    private val _overrides = MutableStateFlow(initialOverrides)
    val overrides: StateFlow<Map<String, StreamSettingsOverride>> = _overrides.asStateFlow()

    fun overrideForHost(hostId: String): StreamSettingsOverride = _overrides.value[hostId] ?: StreamSettingsOverride.EMPTY

    fun hasOverrides(hostId: String): Boolean = !overrideForHost(hostId).isEmpty

    fun updateOverride(
        hostId: String,
        override: StreamSettingsOverride,
    ) {
        val legacyKey = HOST_PREFIX + hostId
        val overrideKey = OVERRIDE_PREFIX + hostId
        if (storage.isUnreadable(legacyKey) || storage.isUnreadable(overrideKey)) return
        val normalized = override.normalized()
        if (normalized.isEmpty) {
            reset(hostId)
            return
        }
        if (!storage.write(overrideKey, normalized.toPersistedDto())) return
        storage.remove(legacyKey)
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
        storage.remove(HOST_PREFIX + hostId)
        storage.remove(OVERRIDE_PREFIX + hostId)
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

private fun isLegacyPipeQuickSettings(raw: String): Boolean = !raw.trimStart().startsWith("{") && raw.count { it == '|' } >= 5

private fun decodeLegacyPipeQuickSettings(raw: String): StreamQuickSettings {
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

private fun createQuickSettingsStorage(prefs: SharedPreferences): SafeJsonPrefKeyed<PersistedStreamOverrideDto> =
    SafeJsonPrefKeyed(
        prefsProvider = { prefs },
        json = streamSettingsJson,
        serializer = PersistedStreamOverrideDto.serializer(),
        logTag = "StreamQuickSettings",
        failureMessageFor = { key, err ->
            "Failed to decode per-PC stream override '$key'; preserving stored payload. " +
                "Cause: ${err.javaClass.simpleName}: ${err.message}"
        },
    )

private fun loadAllHostOverrides(
    prefs: SharedPreferences,
    storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
): Map<String, StreamSettingsOverride> {
    val result = LinkedHashMap<String, StreamSettingsOverride>()
    val allEntries = prefs.all
    loadOverrideEntries(allEntries.keys, storage, result)
    loadLegacyHostEntries(allEntries, storage, result)
    return result
}

private fun loadOverrideEntries(
    keys: Set<String>,
    storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
    result: MutableMap<String, StreamSettingsOverride>,
) {
    for (key in keys) {
        if (!key.startsWith(StreamQuickSettingsStore.OVERRIDE_PREFIX)) continue
        val hostId = key.removePrefix(StreamQuickSettingsStore.OVERRIDE_PREFIX)
        val parsed = storage.read(key)?.toStreamSettingsOverride() ?: continue
        if (!parsed.isEmpty) result[hostId] = parsed
    }
}

private fun loadLegacyHostEntries(
    allEntries: Map<String, *>,
    storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
    result: MutableMap<String, StreamSettingsOverride>,
) {
    for ((key, value) in allEntries) {
        if (!key.startsWith(StreamQuickSettingsStore.HOST_PREFIX)) continue
        val hostId = key.removePrefix(StreamQuickSettingsStore.HOST_PREFIX)
        val text = value as? String
        val quick =
            if (text != null && isLegacyPipeQuickSettings(text)) {
                decodeLegacyPipeQuickSettings(text)
            } else {
                storage.read(key)?.toStreamQuickSettings() ?: continue
            }
        if (hostId !in result) {
            val sparse = sparseOverrideFrom(quick)
            if (!sparse.isEmpty) result[hostId] = sparse
        }
    }
}
