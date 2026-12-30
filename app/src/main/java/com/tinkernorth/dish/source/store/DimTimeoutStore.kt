// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.DimTimeout
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DimTimeoutStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences?,
    ) : AbstractStateSource<DimTimeout>(initialState = readDimTimeout(prefs)) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setTimeout(timeout: DimTimeout) {
            prefs?.edit { putString(KEY_DIM_TIMEOUT, timeout.wireKey) }
            setState(timeout)
        }

        companion object {
            val DEFAULT: DimTimeout = DimTimeout.SEC_15
            private const val PREFS_NAME = USER_PREFERENCES_NAME
            internal const val KEY_DIM_TIMEOUT = "oled_dim_timeout"
        }
    }

internal fun readDimTimeout(prefs: SharedPreferences?): DimTimeout {
    val raw = prefs?.getString(DimTimeoutStore.KEY_DIM_TIMEOUT, DimTimeoutStore.DEFAULT.wireKey)
    return DimTimeout.entries.firstOrNull { it.wireKey == raw } ?: DimTimeoutStore.DEFAULT
}
