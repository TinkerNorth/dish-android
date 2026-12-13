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
 * Configurable OLED low-power dim inactivity timeout (D-72).
 * `NEVER` disables automatic dimming while preserving manual `Dim` from the session bar.
 */
enum class DimTimeout(
    val wireKey: String,
    val delayMs: Long?,
) {
    SEC_15("15s", 15_000L),
    SEC_30("30s", 30_000L),
    MIN_1("1m", 60_000L),
    MIN_2("2m", 120_000L),
    NEVER("never", null),
}

@Singleton
class DimTimeoutStore
    internal constructor(
        private val prefs: SharedPreferences?,
    ) : AbstractStateSource<DimTimeout>(initialState = readDimTimeout(prefs)) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setTimeout(timeout: DimTimeout) {
            prefs?.edit { putString(KEY_DIM_TIMEOUT, timeout.wireKey) }
            setState(timeout)
        }

        companion object {
            val DEFAULT: DimTimeout = DimTimeout.SEC_15
            private const val PREFS_NAME = "user_preferences"
            internal const val KEY_DIM_TIMEOUT = "oled_dim_timeout"
        }
    }

internal fun readDimTimeout(prefs: SharedPreferences?): DimTimeout {
    val raw = prefs?.getString(DimTimeoutStore.KEY_DIM_TIMEOUT, DimTimeoutStore.DEFAULT.wireKey)
    return DimTimeout.entries.firstOrNull { it.wireKey == raw } ?: DimTimeoutStore.DEFAULT
}
