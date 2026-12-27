// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * D-101 Live Telemetry HUD modes over the Play surface.
 * Defaults to [OFF] so the video player shows zero chrome at rest; cycles `Off -> Compact -> Full -> Off`.
 */
enum class PlayTelemetryHudMode(
    val wire: String,
) {
    OFF("off"),
    COMPACT("compact"),
    FULL("full"),
}

fun playTelemetryHudModeOf(wire: String?): PlayTelemetryHudMode =
    PlayTelemetryHudMode.entries.firstOrNull { it.wire == wire } ?: PlayTelemetryHudMode.OFF

fun nextPlayTelemetryHudMode(current: PlayTelemetryHudMode): PlayTelemetryHudMode =
    when (current) {
        PlayTelemetryHudMode.OFF -> PlayTelemetryHudMode.COMPACT
        PlayTelemetryHudMode.COMPACT -> PlayTelemetryHudMode.FULL
        PlayTelemetryHudMode.FULL -> PlayTelemetryHudMode.OFF
    }

/**
 * Per-device opt-in preference for the Live Telemetry HUD over the Play surface.
 * Preserves the legacy boolean [state] (`true` whenever [mode] != [PlayTelemetryHudMode.OFF])
 * while exposing the tri-state [hudMode] (`Off | Compact | Full`).
 */
@Singleton
class PlayTelemetryPreferenceStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<Boolean>(
            initialState = readInitialTelemetryMode(context) != PlayTelemetryHudMode.OFF,
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(ThemePreferenceStore.PREFS_NAME, Context.MODE_PRIVATE)

        private val mutableMode = MutableStateFlow(readInitialTelemetryMode(context))
        val hudMode: StateFlow<PlayTelemetryHudMode> = mutableMode.asStateFlow()

        val mode: PlayTelemetryHudMode get() = mutableMode.value
        val isEnabled: Boolean get() = state.value

        fun setMode(next: PlayTelemetryHudMode) {
            prefs.edit {
                putString(KEY_PLAY_TELEMETRY_HUD_MODE, next.wire)
                putBoolean(KEY_PLAY_TELEMETRY_HUD_ENABLED, next != PlayTelemetryHudMode.OFF)
            }
            mutableMode.value = next
            setState(next != PlayTelemetryHudMode.OFF)
        }

        fun cycleMode(): PlayTelemetryHudMode {
            val next = nextPlayTelemetryHudMode(mutableMode.value)
            setMode(next)
            return next
        }

        fun setEnabled(enabled: Boolean) {
            setMode(if (enabled) PlayTelemetryHudMode.FULL else PlayTelemetryHudMode.OFF)
        }

        fun toggle(): Boolean {
            val next = cycleMode()
            return next != PlayTelemetryHudMode.OFF
        }

        companion object {
            const val KEY_PLAY_TELEMETRY_HUD_ENABLED = "play_telemetry_hud_enabled"
            const val KEY_PLAY_TELEMETRY_HUD_MODE = "play_telemetry_hud_mode"
        }
    }

private fun readInitialTelemetryMode(context: Context): PlayTelemetryHudMode {
    val prefs = context.getSharedPreferences(ThemePreferenceStore.PREFS_NAME, Context.MODE_PRIVATE)
    val saved = prefs.getString(PlayTelemetryPreferenceStore.KEY_PLAY_TELEMETRY_HUD_MODE, null)
    if (saved != null) return playTelemetryHudModeOf(saved)
    return if (prefs.getBoolean(PlayTelemetryPreferenceStore.KEY_PLAY_TELEMETRY_HUD_ENABLED, false)) {
        PlayTelemetryHudMode.FULL
    } else {
        PlayTelemetryHudMode.OFF
    }
}
