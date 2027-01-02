// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.DEFAULT_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.DEFAULT_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.DEFAULT_QUICK_PILL_ANCHOR_X
import com.tinkernorth.dish.core.model.HybridMouseStyle
import com.tinkernorth.dish.core.model.HybridPreset
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.core.model.QuickPillVisibility
import com.tinkernorth.dish.core.model.StickBehavior
import com.tinkernorth.dish.core.model.parseHybridMouseStyle
import com.tinkernorth.dish.core.model.parseHybridPreset
import com.tinkernorth.dish.core.model.parsePlayControlMode
import com.tinkernorth.dish.core.model.parseQuickPillVisibility
import com.tinkernorth.dish.core.model.parseStickBehavior
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists global Play overlay control preferences and per-(connectionId, appId) [PlayControlMode]
 * selections (D-106). Uses canonical `0.40` default overlay opacity (`DishOpacity.TOUCH_OVERLAY_DEFAULT`).
 */
@Singleton
class PlayControlModeStore
    internal constructor(
        private val prefs: SharedPreferences?,
    ) : AbstractStateSource<PlayControlPreferences>(initialState = readControlPreferences(prefs)) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun modeFor(
            connectionId: String,
            appId: String?,
        ): PlayControlMode? {
            val raw = prefs?.getString(modeKey(connectionId, appId), null)
            return parsePlayControlMode(raw)
        }

        fun setModeFor(
            connectionId: String,
            appId: String?,
            mode: PlayControlMode,
        ) {
            prefs?.edit { putString(modeKey(connectionId, appId), mode.wireId) }
        }

        fun clearHost(connectionId: String) {
            val activePrefs = prefs ?: return
            val prefix = modeHostPrefix(connectionId)
            val keys = activePrefs.all.keys.filter { it.startsWith(prefix) }
            if (keys.isEmpty()) return
            activePrefs.edit {
                for (key in keys) remove(key)
            }
        }

        fun setPadOverlayOpacity(opacity: Float) {
            val clamped = opacity.coerceIn(MIN_PAD_OVERLAY_OPACITY, MAX_PAD_OVERLAY_OPACITY)
            prefs?.edit { putFloat(KEY_OPACITY, clamped) }
            setState { it.copy(padOverlayOpacity = clamped) }
        }

        fun setPadOverlayScale(scale: Float) {
            val clamped = scale.coerceIn(MIN_PAD_OVERLAY_SCALE, MAX_PAD_OVERLAY_SCALE)
            prefs?.edit { putFloat(KEY_SCALE, clamped) }
            setState { it.copy(padOverlayScale = clamped) }
        }

        fun setStickBehavior(behavior: StickBehavior) {
            prefs?.edit { putString(KEY_STICK_BEHAVIOR, behavior.wireId) }
            setState { it.copy(stickBehavior = behavior) }
        }

        fun setPadHapticsEnabled(enabled: Boolean) {
            prefs?.edit { putBoolean(KEY_HAPTICS, enabled) }
            setState { it.copy(padHapticsEnabled = enabled) }
        }

        fun setHybridPreset(preset: HybridPreset) {
            prefs?.edit { putString(KEY_HYBRID_PRESET, preset.wireId) }
            setState { it.copy(hybridPreset = preset) }
        }

        fun setHybridMouseStyle(style: HybridMouseStyle) {
            prefs?.edit { putString(KEY_HYBRID_MOUSE_STYLE, style.wireId) }
            setState { it.copy(hybridMouseStyle = style) }
        }

        fun setMouseDockVisible(visible: Boolean) {
            prefs?.edit { putBoolean(KEY_MOUSE_DOCK, visible) }
            setState { it.copy(mouseDockVisible = visible) }
        }

        fun setNativeMultiTouchEnabled(enabled: Boolean) {
            prefs?.edit { putBoolean(KEY_NATIVE_TOUCH, enabled) }
            setState { it.copy(nativeMultiTouchEnabled = enabled) }
        }

        fun setQuickPillVisibility(visibility: QuickPillVisibility) {
            prefs?.edit { putString(KEY_PILL_VISIBILITY, visibility.wireId) }
            setState { it.copy(quickPillVisibility = visibility) }
        }

        fun setQuickPillAnchorX(fraction: Float) {
            val clamped = fraction.coerceIn(MIN_ANCHOR_X, MAX_ANCHOR_X)
            prefs?.edit { putFloat(KEY_PILL_ANCHOR_X, clamped) }
            setState { it.copy(quickPillAnchorX = clamped) }
        }

        fun resetOverlayDefaults() {
            val defaults = PlayControlPreferences()
            prefs?.edit {
                putFloat(KEY_OPACITY, defaults.padOverlayOpacity)
                putFloat(KEY_SCALE, defaults.padOverlayScale)
                putString(KEY_STICK_BEHAVIOR, defaults.stickBehavior.wireId)
                putBoolean(KEY_HAPTICS, defaults.padHapticsEnabled)
                putString(KEY_HYBRID_PRESET, defaults.hybridPreset.wireId)
                putString(KEY_HYBRID_MOUSE_STYLE, defaults.hybridMouseStyle.wireId)
                putBoolean(KEY_MOUSE_DOCK, defaults.mouseDockVisible)
                putBoolean(KEY_NATIVE_TOUCH, defaults.nativeMultiTouchEnabled)
                putString(KEY_PILL_VISIBILITY, defaults.quickPillVisibility.wireId)
                putFloat(KEY_PILL_ANCHOR_X, defaults.quickPillAnchorX)
            }
            setState { defaults }
        }

        private companion object {
            const val PREFS_NAME = "dish_play_control_mode"
            const val KEY_OPACITY = "pad_overlay_opacity"
            const val KEY_SCALE = "pad_overlay_scale"
            const val KEY_STICK_BEHAVIOR = "stick_behavior"
            const val KEY_HAPTICS = "pad_haptics"
            const val KEY_HYBRID_PRESET = "hybrid_preset"
            const val KEY_HYBRID_MOUSE_STYLE = "hybrid_mouse_style"
            const val KEY_MOUSE_DOCK = "mouse_dock_visible"
            const val KEY_NATIVE_TOUCH = "native_multi_touch"
            const val KEY_PILL_VISIBILITY = "quick_pill_visibility"
            const val KEY_PILL_ANCHOR_X = "quick_pill_anchor_x"
            const val MIN_ANCHOR_X = 0.08f
            const val MAX_ANCHOR_X = 0.92f
        }
    }

private fun modeHostPrefix(connectionId: String): String = "mode:$connectionId:"

private fun modeKey(
    connectionId: String,
    appId: String?,
): String = "${modeHostPrefix(connectionId)}${appId.orEmpty()}"

private fun readControlPreferences(prefs: SharedPreferences?): PlayControlPreferences {
    if (prefs == null) return PlayControlPreferences()
    return PlayControlPreferences(
        padOverlayOpacity =
            prefs
                .getFloat("pad_overlay_opacity", DEFAULT_PAD_OVERLAY_OPACITY)
                .coerceIn(MIN_PAD_OVERLAY_OPACITY, MAX_PAD_OVERLAY_OPACITY),
        padOverlayScale =
            prefs
                .getFloat("pad_overlay_scale", DEFAULT_PAD_OVERLAY_SCALE)
                .coerceIn(MIN_PAD_OVERLAY_SCALE, MAX_PAD_OVERLAY_SCALE),
        stickBehavior = parseStickBehavior(prefs.getString("stick_behavior", null)),
        padHapticsEnabled = prefs.getBoolean("pad_haptics", true),
        hybridPreset = parseHybridPreset(prefs.getString("hybrid_preset", null)),
        hybridMouseStyle = parseHybridMouseStyle(prefs.getString("hybrid_mouse_style", null)),
        mouseDockVisible = prefs.getBoolean("mouse_dock_visible", false),
        nativeMultiTouchEnabled = prefs.getBoolean("native_multi_touch", false),
        quickPillVisibility = parseQuickPillVisibility(prefs.getString("quick_pill_visibility", null)),
        quickPillAnchorX = prefs.getFloat("quick_pill_anchor_x", DEFAULT_QUICK_PILL_ANCHOR_X).coerceIn(0.08f, 0.92f),
    )
}
