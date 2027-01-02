// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.repository.SafeJsonPref
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 1 Global device-wide stream defaults (D-103): every knob defaults to Auto (or Balanced
 * frame pacing / 4:2:0 color) and is inherited by every PC and game unless overridden.
 */
@Singleton
class GlobalStreamSettingsStore private constructor(
    private val storage: SafeJsonPref<PersistedStreamOverrideDto>,
) : AbstractStateSource<StreamQuickSettings>(
        initialState = storage.read().toStreamQuickSettings(),
    ) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(createGlobalStreamStorage(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)))

    fun update(settings: StreamQuickSettings) {
        val normalized = settings.normalized()
        if (storage.write(normalized.toPersistedDto())) {
            setState(normalized)
        }
    }

    fun reset() {
        storage.clear()
        setState(StreamQuickSettings())
    }

    companion object {
        const val PREFS_NAME = "dish_global_stream_settings"
        const val PREF_DEFAULTS = "stream_defaults"
    }
}

private fun createGlobalStreamStorage(prefs: SharedPreferences): SafeJsonPref<PersistedStreamOverrideDto> =
    SafeJsonPref(
        prefsProvider = { prefs },
        key = GlobalStreamSettingsStore.PREF_DEFAULTS,
        json = streamSettingsJson,
        serializer = PersistedStreamOverrideDto.serializer(),
        empty = PersistedStreamOverrideDto(),
        logTag = "GlobalStreamSettings",
        decodeFailureMessage = "Failed to decode global stream defaults; treating as defaults.",
    )
