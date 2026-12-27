// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-device opt-in preference for the D-96 Live Telemetry HUD over the Play surface.
 * Defaults to Off (`false`) so the video player shows zero chrome at rest.
 */
@Singleton
class PlayTelemetryPreferenceStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<Boolean>(
            initialState = readInitialTelemetryEnabled(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(ThemePreferenceStore.PREFS_NAME, Context.MODE_PRIVATE)

        val isEnabled: Boolean get() = state.value

        fun setEnabled(enabled: Boolean) {
            prefs.edit { putBoolean(KEY_PLAY_TELEMETRY_HUD_ENABLED, enabled) }
            setState(enabled)
        }

        fun toggle(): Boolean {
            val next = !state.value
            setEnabled(next)
            return next
        }

        companion object {
            const val KEY_PLAY_TELEMETRY_HUD_ENABLED = "play_telemetry_hud_enabled"
        }
    }

private fun readInitialTelemetryEnabled(context: Context): Boolean {
    val prefs = context.getSharedPreferences(ThemePreferenceStore.PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getBoolean(PlayTelemetryPreferenceStore.KEY_PLAY_TELEMETRY_HUD_ENABLED, false)
}
