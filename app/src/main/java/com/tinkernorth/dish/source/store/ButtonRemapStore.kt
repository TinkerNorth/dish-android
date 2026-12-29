// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.RemapButton
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-controller button remap overrides (D-70). Empty map means identity mapping.
 */
@Singleton
class ButtonRemapStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences?,
    ) : AbstractStateSource<Map<String, Map<RemapButton, RemapButton>>>(initialState = readAllRemaps(prefs)) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun mapFor(slotId: String): Map<RemapButton, RemapButton> = state.value[slotId].orEmpty()

        fun setMapping(
            slotId: String,
            source: RemapButton,
            target: RemapButton,
        ) {
            val updated = mapFor(slotId).toMutableMap()
            if (source == target) {
                updated.remove(source)
            } else {
                updated[source] = target
            }
            prefs?.edit {
                if (updated.isEmpty()) {
                    remove(PREFIX + slotId)
                } else {
                    putString(PREFIX + slotId, encodeRemap(updated))
                }
            }
            setState { current ->
                if (updated.isEmpty()) current - slotId else current + (slotId to updated.toMap())
            }
        }

        fun reset(slotId: String) {
            prefs?.edit { remove(PREFIX + slotId) }
            setState { it - slotId }
        }

        companion object {
            private const val PREFS_NAME = USER_PREFERENCES_NAME
            internal const val PREFIX = "button_remap:"
        }
    }

internal fun encodeRemap(map: Map<RemapButton, RemapButton>): String =
    map.entries
        .sortedBy { it.key.ordinal }
        .joinToString(",") { (src, dst) -> "${src.wireKey}=${dst.wireKey}" }

internal fun decodeRemap(raw: String?): Map<RemapButton, RemapButton> {
    if (raw.isNullOrBlank()) return emptyMap()
    val byKey = RemapButton.entries.associateBy { it.wireKey }
    return buildMap {
        for (entry in raw.split(",")) {
            val pair = parseRemapEntry(entry, byKey)
            if (pair != null) put(pair.first, pair.second)
        }
    }
}

private fun parseRemapEntry(
    entry: String,
    byKey: Map<String, RemapButton>,
): Pair<RemapButton, RemapButton>? {
    val parts = entry.split("=")
    if (parts.size != 2) return null
    val src = byKey[parts[0]]
    val dst = byKey[parts[1]]
    return if (src != null && dst != null && src != dst) src to dst else null
}

private fun readAllRemaps(prefs: SharedPreferences?): Map<String, Map<RemapButton, RemapButton>> {
    if (prefs == null) return emptyMap()
    return buildMap {
        for ((key, value) in prefs.all) {
            if (!key.startsWith(ButtonRemapStore.PREFIX)) continue
            val decoded = decodeRemap(value as? String)
            if (decoded.isNotEmpty()) put(key.removePrefix(ButtonRemapStore.PREFIX), decoded)
        }
    }
}
