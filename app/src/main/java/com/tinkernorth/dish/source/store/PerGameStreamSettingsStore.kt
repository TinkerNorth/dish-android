// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.repository.SafeJsonPrefKeyed
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLDecoder
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 3 Per-Game / Per-App sparse stream override persistence keyed by `(hostId, appId)` (D-103).
 * Unset fields inherit `Per-PC -> Global -> Auto display probe`.
 */
@Singleton
class PerGameStreamSettingsStore private constructor(
    private val prefs: SharedPreferences,
    private val storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
) : AbstractStateSource<Map<PerGameSettingsKey, StreamSettingsOverride>>(
        initialState = loadAllPerGameOverrides(prefs, storage),
    ) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    private constructor(
        prefs: SharedPreferences,
    ) : this(prefs, createPerGameStreamStorage(prefs))

    fun overrideFor(
        hostId: String,
        appId: String,
    ): StreamSettingsOverride = state.value[PerGameSettingsKey(hostId, appId)] ?: StreamSettingsOverride.EMPTY

    fun hasOverrides(
        hostId: String,
        appId: String,
    ): Boolean = !overrideFor(hostId, appId).isEmpty

    fun appIdsWithOverridesForHost(hostId: String): Set<String> =
        state.value.entries
            .filter { (key, override) -> key.hostId == hostId && !override.isEmpty }
            .mapTo(LinkedHashSet()) { it.key.appId }

    fun update(
        hostId: String,
        appId: String,
        override: StreamSettingsOverride,
    ) {
        val key = PerGameSettingsKey(hostId, appId)
        val rawKey = storageKeyOf(key)
        if (storage.isUnreadable(rawKey)) return
        val normalized = override.normalized()
        if (normalized.isEmpty) {
            reset(hostId, appId)
            return
        }
        if (storage.write(rawKey, normalized.toPersistedDto())) {
            setState(state.value + (key to normalized))
        }
    }

    fun reset(
        hostId: String,
        appId: String,
    ) {
        val key = PerGameSettingsKey(hostId, appId)
        storage.remove(storageKeyOf(key))
        setState(state.value - key)
    }

    fun clearHost(hostId: String) {
        val stateKeys = state.value.keys.filter { it.hostId == hostId }
        val diskRawKeys = prefs.all.keys.filter { parseStorageKey(it)?.hostId == hostId }
        val rawKeys = LinkedHashSet<String>(diskRawKeys.size + stateKeys.size)
        rawKeys.addAll(diskRawKeys)
        for (key in stateKeys) rawKeys.add(storageKeyOf(key))
        for (rawKey in rawKeys) storage.remove(rawKey)
        if (stateKeys.isNotEmpty()) {
            setState(state.value - stateKeys.toSet())
        }
    }

    companion object {
        const val PREFS_NAME = "dish_per_game_stream_settings"
        internal const val KEY_PREFIX = "game:"
        internal const val KEY_SEPARATOR = "|"
    }
}

internal fun storageKeyOf(key: PerGameSettingsKey): String =
    PerGameStreamSettingsStore.KEY_PREFIX +
        encodePart(key.hostId) +
        PerGameStreamSettingsStore.KEY_SEPARATOR +
        encodePart(key.appId)

internal fun parseStorageKey(raw: String): PerGameSettingsKey? {
    if (!raw.startsWith(PerGameStreamSettingsStore.KEY_PREFIX)) return null
    val body = raw.removePrefix(PerGameStreamSettingsStore.KEY_PREFIX)
    val sep = body.indexOf(PerGameStreamSettingsStore.KEY_SEPARATOR)
    val validSep = sep > 0 && sep < body.lastIndex
    val hostId = if (validSep) decodePart(body.substring(0, sep)) else null
    val appId = if (validSep) decodePart(body.substring(sep + 1)) else null
    return if (!hostId.isNullOrEmpty() && !appId.isNullOrEmpty()) PerGameSettingsKey(hostId, appId) else null
}

private fun encodePart(part: String): String = URLEncoder.encode(part, Charsets.UTF_8.name())

private fun decodePart(part: String): String? = runCatching { URLDecoder.decode(part, Charsets.UTF_8.name()) }.getOrNull()

private fun createPerGameStreamStorage(prefs: SharedPreferences): SafeJsonPrefKeyed<PersistedStreamOverrideDto> =
    SafeJsonPrefKeyed(
        prefsProvider = { prefs },
        json = streamSettingsJson,
        serializer = PersistedStreamOverrideDto.serializer(),
        logTag = "PerGameStreamSettings",
        failureMessageFor = { key, err ->
            "Failed to decode per-game stream override '$key'; preserving stored payload. " +
                "Cause: ${err.javaClass.simpleName}: ${err.message}"
        },
    )

private fun loadAllPerGameOverrides(
    prefs: SharedPreferences,
    storage: SafeJsonPrefKeyed<PersistedStreamOverrideDto>,
): Map<PerGameSettingsKey, StreamSettingsOverride> {
    val out = LinkedHashMap<PerGameSettingsKey, StreamSettingsOverride>()
    for (rawKey in prefs.all.keys) {
        val key = parseStorageKey(rawKey) ?: continue
        val parsed = storage.read(rawKey)?.toStreamSettingsOverride() ?: continue
        if (!parsed.isEmpty) out[key] = parsed
    }
    return out
}
