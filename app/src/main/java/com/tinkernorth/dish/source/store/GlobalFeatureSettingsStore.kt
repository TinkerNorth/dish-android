// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
enum class GlobalLightBarMode(
    val wireKey: String,
) {
    FOLLOW_GAME("follow_game"),
    OFF("off"),
}

@Immutable
data class GlobalFeatureSettings(
    val motionEnabled: Boolean = true,
    val rumbleEnabled: Boolean = true,
    val touchpadEnabled: Boolean = true,
    val lightBarMode: GlobalLightBarMode = GlobalLightBarMode.FOLLOW_GAME,
) {
    fun effectiveMotion(perController: Boolean): Boolean = motionEnabled && perController

    fun effectiveRumble(perController: Boolean): Boolean = rumbleEnabled && perController

    fun effectiveTouchpad(perController: Boolean): Boolean = touchpadEnabled && perController

    fun effectiveLightBar(perController: Boolean): Boolean = lightBarFollowsGame && perController

    val lightBarFollowsGame: Boolean get() = lightBarMode == GlobalLightBarMode.FOLLOW_GAME
}

/**
 * The four global forwarded-feature switches (D-4, D-72).
 *
 * Mic and Speaker deliberately have NO global switches: those remain strictly per-controller.
 * Hot threads ([RumbleRouter], [FeedbackRouter]) read volatile booleans directly with zero
 * allocations and zero SharedPreferences I/O.
 */
@Singleton
class GlobalFeatureSettingsStore
    internal constructor(
        private val prefs: SharedPreferences?,
    ) : AbstractStateSource<GlobalFeatureSettings>(initialState = readGlobalFeatures(prefs)) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        @Volatile var rumbleAllowed: Boolean = state.value.rumbleEnabled
            private set

        @Volatile var lightBarFollowsGame: Boolean = state.value.lightBarFollowsGame
            private set

        @Volatile var motionAllowed: Boolean = state.value.motionEnabled
            private set

        @Volatile var touchpadAllowed: Boolean = state.value.touchpadEnabled
            private set

        fun setMotionEnabled(enabled: Boolean) {
            motionAllowed = enabled
            prefs?.edit { putBoolean(KEY_MOTION, enabled) }
            setState { it.copy(motionEnabled = enabled) }
        }

        fun setRumbleEnabled(enabled: Boolean) {
            rumbleAllowed = enabled
            prefs?.edit { putBoolean(KEY_RUMBLE, enabled) }
            setState { it.copy(rumbleEnabled = enabled) }
        }

        fun setTouchpadEnabled(enabled: Boolean) {
            touchpadAllowed = enabled
            prefs?.edit { putBoolean(KEY_TOUCHPAD, enabled) }
            setState { it.copy(touchpadEnabled = enabled) }
        }

        fun setLightBarMode(mode: GlobalLightBarMode) {
            lightBarFollowsGame = mode == GlobalLightBarMode.FOLLOW_GAME
            prefs?.edit { putString(KEY_LIGHT_BAR, mode.wireKey) }
            setState { it.copy(lightBarMode = mode) }
        }

        companion object {
            private const val PREFS_NAME = "user_preferences"
            internal const val KEY_MOTION = "global_feature_motion"
            internal const val KEY_RUMBLE = "global_feature_rumble"
            internal const val KEY_TOUCHPAD = "global_feature_touchpad"
            internal const val KEY_LIGHT_BAR = "global_feature_light_bar"
        }
    }

internal fun readGlobalFeatures(prefs: SharedPreferences?): GlobalFeatureSettings {
    if (prefs == null) return GlobalFeatureSettings()
    val lightBarRaw = prefs.getString(GlobalFeatureSettingsStore.KEY_LIGHT_BAR, GlobalLightBarMode.FOLLOW_GAME.wireKey)
    val lightBarMode =
        GlobalLightBarMode.entries.firstOrNull { it.wireKey == lightBarRaw } ?: GlobalLightBarMode.FOLLOW_GAME
    return GlobalFeatureSettings(
        motionEnabled = prefs.getBoolean(GlobalFeatureSettingsStore.KEY_MOTION, true),
        rumbleEnabled = prefs.getBoolean(GlobalFeatureSettingsStore.KEY_RUMBLE, true),
        touchpadEnabled = prefs.getBoolean(GlobalFeatureSettingsStore.KEY_TOUCHPAD, true),
        lightBarMode = lightBarMode,
    )
}
