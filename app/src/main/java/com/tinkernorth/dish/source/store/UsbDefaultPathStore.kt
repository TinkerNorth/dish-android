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
enum class UsbDefaultPath(
    val wireKey: String,
) {
    DIRECT("direct"),
    STANDARD("standard"),
}

@Immutable
data class UsbInputPreferences(
    val defaultPath: UsbDefaultPath = UsbDefaultPath.DIRECT,
    val autoClaim: Boolean = true,
)

/**
 * Default USB input path and auto-claim preference for Settings › Platform and input (D-72).
 */
@Singleton
class UsbDefaultPathStore
    internal constructor(
        private val prefs: SharedPreferences?,
    ) : AbstractStateSource<UsbInputPreferences>(initialState = readUsbPrefs(prefs)) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setDefaultPath(path: UsbDefaultPath) {
            prefs?.edit { putString(KEY_DEFAULT_PATH, path.wireKey) }
            setState { it.copy(defaultPath = path) }
        }

        fun setAutoClaim(autoClaim: Boolean) {
            prefs?.edit { putBoolean(KEY_AUTO_CLAIM, autoClaim) }
            setState { it.copy(autoClaim = autoClaim) }
        }

        companion object {
            private const val PREFS_NAME = "user_preferences"
            internal const val KEY_DEFAULT_PATH = "usb_default_input_path"
            internal const val KEY_AUTO_CLAIM = "usb_auto_claim_known"
        }
    }

private fun readUsbPrefs(prefs: SharedPreferences?): UsbInputPreferences {
    if (prefs == null) return UsbInputPreferences()
    val raw = prefs.getString(UsbDefaultPathStore.KEY_DEFAULT_PATH, UsbDefaultPath.DIRECT.wireKey)
    val path = UsbDefaultPath.entries.firstOrNull { it.wireKey == raw } ?: UsbDefaultPath.DIRECT
    return UsbInputPreferences(
        defaultPath = path,
        autoClaim = prefs.getBoolean(UsbDefaultPathStore.KEY_AUTO_CLAIM, true),
    )
}
