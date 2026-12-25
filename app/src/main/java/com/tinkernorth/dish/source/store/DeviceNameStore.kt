// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import com.tinkernorth.dish.R
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.source.system.isTelevision
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Editable name this phone presents to satellites during pairing and sessions (D-68, D-72).
 * Empty or blank custom values fall back to the hardware model name.
 */
@Singleton
class DeviceNameStore
    internal constructor(
        private val prefs: SharedPreferences?,
        private val fallbackModel: String,
    ) : AbstractStateSource<String>(
            initialState = resolveDeviceName(prefs?.getString(KEY_DEVICE_NAME, null), fallbackModel),
        ) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(
            prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            fallbackModel =
                if (context.isTelevision()) {
                    context.getString(R.string.dish_this_tv)
                } else {
                    Build.MODEL ?: DEFAULT_FALLBACK
                },
        )

        val defaultName: String get() = sanitizeDeviceName(fallbackModel).ifEmpty { DEFAULT_FALLBACK }

        fun currentName(): String = state.value

        fun setName(raw: String) {
            val cleaned = sanitizeDeviceName(raw)
            val resolved = cleaned.ifEmpty { defaultName }
            prefs?.edit {
                if (cleaned.isEmpty()) remove(KEY_DEVICE_NAME) else putString(KEY_DEVICE_NAME, cleaned)
            }
            setState(resolved)
        }

        fun resetToDefault() {
            prefs?.edit { remove(KEY_DEVICE_NAME) }
            setState(defaultName)
        }

        companion object {
            const val MAX_NAME_LENGTH = 64
            const val DEFAULT_FALLBACK = "Android"
            private const val PREFS_NAME = "user_preferences"
            private const val KEY_DEVICE_NAME = "device_display_name"
        }
    }

internal fun sanitizeDeviceName(raw: String?): String =
    raw
        .orEmpty()
        .replace(CONTROL_CHARS, " ")
        .trim()
        .take(DeviceNameStore.MAX_NAME_LENGTH)

internal fun resolveDeviceName(
    stored: String?,
    fallbackModel: String?,
): String {
    val custom = sanitizeDeviceName(stored)
    if (custom.isNotEmpty()) return custom
    val model = sanitizeDeviceName(fallbackModel)
    return model.ifEmpty { DeviceNameStore.DEFAULT_FALLBACK }
}

private val CONTROL_CHARS = Regex("[\\r\\n\\t]+")
